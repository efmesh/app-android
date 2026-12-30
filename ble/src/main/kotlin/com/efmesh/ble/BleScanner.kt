// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** A radio seen in a scan. [rssi] in dBm; bigger is closer. */
data class FoundRadio(val name: String, val address: String, val rssi: Int, val device: BluetoothDevice?)

enum class BluetoothStatus { ON, OFF, MISSING }

@SuppressLint("MissingPermission") // the app asks for BLUETOOTH_SCAN / location first
class BleScanner(private val context: Context) {
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    fun status(): BluetoothStatus = when { adapter == null -> BluetoothStatus.MISSING; adapter!!.isEnabled -> BluetoothStatus.ON; else -> BluetoothStatus.OFF }

    /** Meshtastic radios nearby, the running list, strongest signal first. Cancel collection to stop scanning. */
    fun scan(): Flow<List<FoundRadio>> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner ?: run { close(IllegalStateException("Bluetooth is off")); return@callbackFlow }
        val seen = linkedMapOf<String, FoundRadio>()
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                val name = r.scanRecord?.deviceName ?: r.device.name ?: "Radio ${r.device.address.takeLast(5)}"
                seen[r.device.address] = FoundRadio(name, r.device.address, r.rssi, r.device)
                trySend(seen.values.sortedByDescending { it.rssi })
            }
            override fun onScanFailed(errorCode: Int) { close(IllegalStateException("scan failed ($errorCode)")) }
        }
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(MeshtasticBle.SERVICE)).build())
        scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        trySend(emptyList())
        awaitClose { try { scanner.stopScan(cb) } catch (_: Exception) {} }
    }

    fun device(address: String): BluetoothDevice? = adapter?.getRemoteDevice(address)
}
