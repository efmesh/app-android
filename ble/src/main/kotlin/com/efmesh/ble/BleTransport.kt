// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.efmesh.core.radio.LinkProblems
import com.efmesh.core.radio.RadioTransport
import com.efmesh.core.radio.TransportClosedException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * Meshtastic over Bluetooth LE. One GATT operation at a time (Android drops overlapping ones).
 * Receive side: on every FromNum notify (and once after connecting) read FromRadio until it comes back
 * empty ("drain"); each non-empty read is one FromRadio protobuf.
 * Pairing: the radio may ask for a PIN; Android shows its own dialog when we touch an encrypted
 * characteristic. The app explains the PIN before connecting (PRODUCT flow 1).
 */
@SuppressLint("MissingPermission") // the app checks BLUETOOTH_CONNECT before creating this
class BleTransport(private val context: Context, private val device: BluetoothDevice, private val opTimeoutMs: Long = 15_000,
                   /**
                    * FromRadio reads: during the config download an ESP32 holds a read until it has data, for up to about 20 s
                    * (spec/PROTOCOL.md section 3; the SDK allows 30 s). 15 s would drop the link mid-download (PARITY-REVIEW B13).
                    * A radio that really went quiet is still caught by the session's 60 s dead-link check.
                    */
                   private val readTimeoutMs: Long = READ_TIMEOUT_MS) : RadioTransport {
    companion object { const val READ_TIMEOUT_MS = 30_000L }
    override val label: String = "ble ${device.address.takeLast(5)}"

    private var gatt: BluetoothGatt? = null
    private val ops = Mutex()
    /** What kind of GATT operation is waiting, and on which characteristic (null = any / not one). */
    private enum class Op { MTU, DISCOVER, DESCRIPTOR_WRITE, WRITE, READ }
    private class Pending(val kind: Op, val uuid: java.util.UUID?, val result: CompletableDeferred<Any?>)
    /** Set on the coroutine side, completed from Binder callbacks: volatile (CODE-REVIEW-ANDROID M7). */
    @Volatile private var pending: Pending? = null

    /** Complete the waiting op only from its own callback: an unsolicited MTU exchange or Service Changed must not finish a read. */
    private fun answer(kind: Op, uuid: java.util.UUID?, value: Any?) {
        val p = pending ?: return
        if (p.kind != kind || (p.uuid != null && uuid != null && p.uuid != uuid)) return
        p.result.complete(value)
    }
    private val inbox = Channel<ByteArray>(Channel.UNLIMITED)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var closedReason: String? = null
    private val connected = CompletableDeferred<Unit>()
    var mtu: Int = 23; private set

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) connected.complete(Unit)
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) fail(if (isAuthFailure(status)) "${LinkProblems.PAIRING} (status $status)" else "radio disconnected (status $status)")
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { answer(Op.DISCOVER, null, status) }
        override fun onMtuChanged(g: BluetoothGatt, m: Int, status: Int) { if (status == BluetoothGatt.GATT_SUCCESS) mtu = m; answer(Op.MTU, null, m) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { answer(Op.DESCRIPTOR_WRITE, d.characteristic?.uuid, status) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { answer(Op.WRITE, c.uuid, status) }
        @Deprecated("API < 33 path")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION") answer(Op.READ, c.uuid, if (status == BluetoothGatt.GATT_SUCCESS) (c.value ?: ByteArray(0)) else status)
        }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            answer(Op.READ, c.uuid, if (status == BluetoothGatt.GATT_SUCCESS) value else status)
        }
        @Deprecated("API < 33 path")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) { if (c.uuid == MeshtasticBle.FROM_NUM) wake.trySend(Unit) }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) { if (c.uuid == MeshtasticBle.FROM_NUM) wake.trySend(Unit) }
    }

    private fun fail(reason: String) {
        if (closedReason == null) closedReason = reason
        pending?.result?.complete(TransportClosedException(reason))
        connected.completeExceptionally(TransportClosedException(reason))
        inbox.close(TransportClosedException(reason)); wake.close()
    }

    /** Run one GATT operation and wait for its callback. */
    private suspend fun <T> op(what: String, kind: Op, uuid: java.util.UUID?, timeoutMs: Long = opTimeoutMs, start: (BluetoothGatt) -> Boolean): T = ops.withLock {
        closedReason?.let { throw TransportClosedException(it) }
        val g = gatt ?: throw TransportClosedException("not connected")
        val d = CompletableDeferred<Any?>(); pending = Pending(kind, uuid, d)
        if (!start(g)) { pending = null; throw TransportClosedException("$what was refused") }
        val r = try { withTimeout(timeoutMs) { d.await() } } catch (e: Exception) { throw TransportClosedException("$what timed out", e) }
        finally { pending = null }
        if (r is Throwable) throw r
        @Suppress("UNCHECKED_CAST") r as T
    }

    private fun ch(uuid: java.util.UUID): BluetoothGattCharacteristic =
        gatt?.getService(MeshtasticBle.SERVICE)?.getCharacteristic(uuid) ?: throw TransportClosedException("this radio doesn't look like a Meshtastic radio")

    override suspend fun open() {
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        try { withTimeout(opTimeoutMs) { connected.await() } } catch (e: Exception) {
            close()
            if (LinkProblems.isPairing(e.message)) throw TransportClosedException(e.message!!, e)
            throw TransportClosedException("couldn't connect to the radio", e)
        }
        op<Int>("MTU request", Op.MTU, null) { it.requestMtu(MeshtasticBle.WANTED_MTU) }
        val st = op<Int>("service discovery", Op.DISCOVER, null) { it.discoverServices() }
        if (st != BluetoothGatt.GATT_SUCCESS) throw TransportClosedException("service discovery failed ($st)")
        val fromNum = ch(MeshtasticBle.FROM_NUM)
        gatt!!.setCharacteristicNotification(fromNum, true)
        val cccd = fromNum.getDescriptor(MeshtasticBle.CCCD) ?: throw TransportClosedException("radio has no notify descriptor")
        op<Int>("notify subscribe", Op.DESCRIPTOR_WRITE, MeshtasticBle.FROM_NUM) { g ->
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
            else { @Suppress("DEPRECATION") run { cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(cccd) } }
        }
        wake.trySend(Unit) // first drain
    }

    override suspend fun send(toRadio: ByteArray) {
        val c = ch(MeshtasticBle.TO_RADIO)
        val st = op<Int>("write", Op.WRITE, MeshtasticBle.TO_RADIO) { g ->
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, toRadio, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
            else { @Suppress("DEPRECATION") run { c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; c.value = toRadio; g.writeCharacteristic(c) } }
        }
        if (st != BluetoothGatt.GATT_SUCCESS) throw TransportClosedException(if (isAuthFailure(st)) "${LinkProblems.PAIRING} (write status $st)" else "write failed ($st)")
        wake.trySend(Unit) // answers (want_config) arrive without a notify on some firmware: drain after every write
    }

    /** Read FromRadio until empty. */
    private suspend fun drain() {
        val c = ch(MeshtasticBle.FROM_RADIO)
        while (true) {
            val r = op<Any>("read", Op.READ, MeshtasticBle.FROM_RADIO, readTimeoutMs) { it.readCharacteristic(c) }
            if (r !is ByteArray) throw TransportClosedException(if (r is Int && isAuthFailure(r)) "${LinkProblems.PAIRING} (read status $r)" else "read failed ($r)")
            if (r.isEmpty()) return
            inbox.send(r)
        }
    }

    override suspend fun receive(): ByteArray {
        while (true) {
            inbox.tryReceive().getOrNull()?.let { return it }
            try { wake.receive() } catch (e: Exception) { throw TransportClosedException(closedReason ?: "closed", e) }
            drain()
        }
    }

    /**
     * The GATT answers of a stale pairing: the phone still holds a bond the radio forgot after a reset or reflash
     * (insufficient authentication 5, insufficient encryption 15, GATT_AUTH_FAIL 137).
     */
    private fun isAuthFailure(status: Int) = status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION || status == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION || status == 137

    override fun close() {
        fail("closed")
        gatt?.let { try { it.disconnect(); it.close() } catch (_: Exception) {} }
        gatt = null
    }
}
