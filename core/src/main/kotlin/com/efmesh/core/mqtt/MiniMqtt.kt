// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.mqtt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import javax.net.SocketFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Where the phone uplink connects. [tls] uses the platform's normal certificate checks (system trust store +
 * host name verification); there is no pinning on the phone (the firmware's ISRG Root X1 pin is a firmware thing).
 */
data class MqttEndpoint(val host: String, val port: Int, val tls: Boolean = true) {
    override fun toString() = "$host:$port${if (tls) " (TLS)" else ""}"
}

/** One message the broker sent us. */
class MqttIncoming(val topic: String, val payload: ByteArray, val retained: Boolean)

/** The broker said no to the login (CONNACK return code 1-5). */
class MqttRefused(val code: Int) : IOException("the broker refused the connection (code $code)")

/** One live broker connection. QoS 0 only: the uplink is best-effort, like the radio's own. */
interface MqttLink {
    suspend fun publish(topic: String, payload: ByteArray, retained: Boolean)
    suspend fun subscribe(filters: List<String>)
    /** Messages for our subscriptions. Closed when the connection ends. */
    val incoming: ReceiveChannel<MqttIncoming>
    /** Completes (with the reason) when the connection is gone. */
    val closed: CompletableDeferred<Throwable?>
    fun close()
}

fun interface MqttConnector {
    suspend fun connect(endpoint: MqttEndpoint, clientId: String, username: String?, password: String?): MqttLink
}

/**
 * A minimal MQTT 3.1.1 client: CONNECT (clean session, login), PUBLISH QoS 0, SUBSCRIBE, PINGREQ, DISCONNECT.
 * That is all the client proxy needs, so no library (Paho's last release is from 2020; HiveMQ's client pulls in
 * Netty and RxJava, several MB). Plain sockets on Dispatchers.IO.
 *
 * [tlsFactory] defaults to the platform's (system trust store); tests pass one that trusts a test certificate.
 * Host name verification is switched on explicitly: a bare SSLSocket does NOT check the name by itself.
 */
class MiniMqttConnector(
    private val tlsFactory: () -> SSLSocketFactory = { SSLSocketFactory.getDefault() as SSLSocketFactory },
    private val connectTimeoutMs: Int = 10_000,
    private val keepAliveSec: Int = 60,
    /** A single write (one MQTT packet) stuck longer than this ends the connection: Java sockets have no write timeout. */
    private val writeTimeoutMs: Long = 15_000,
) : MqttConnector {
    override suspend fun connect(endpoint: MqttEndpoint, clientId: String, username: String?, password: String?): MqttLink =
        withContext(Dispatchers.IO) {
            val plain = SocketFactory.getDefault().createSocket() as Socket
            var tls: SSLSocket? = null
            try {
                plain.tcpNoDelay = true
                plain.connect(InetSocketAddress(endpoint.host, endpoint.port), connectTimeoutMs)
                plain.soTimeout = connectTimeoutMs
                val sock = if (!endpoint.tls) plain else {
                    val s = tlsFactory().createSocket(plain, endpoint.host, endpoint.port, true) as SSLSocket
                    tls = s
                    val p = s.sslParameters
                    p.endpointIdentificationAlgorithm = "HTTPS"
                    if (!endpoint.host.isIpLiteral()) p.serverNames = listOf(SNIHostName(endpoint.host))
                    s.sslParameters = p
                    s.startHandshake()
                    s
                }
                val out = sock.getOutputStream(); val inp = sock.getInputStream()
                out.write(Mqtt.connect(clientId, username, password, keepAliveSec)); out.flush()
                val (type, fb) = Mqtt.readPacket(inp)
                val body = fb.second
                if (type != Mqtt.CONNACK || body.size < 2) throw IOException("the broker didn't answer the login")
                if (body[1].toInt() != 0) throw MqttRefused(body[1].toInt())
                // The broker answers every PINGREQ, so silence past 1.5 x keep-alive means it is gone: the reader times out too.
                sock.soTimeout = keepAliveSec * 1500
                MiniMqttLink(sock, inp, out, keepAliveSec, writeTimeoutMs)
            } catch (e: Exception) {
                try { tls?.close() } catch (_: IOException) {}
                try { plain.close() } catch (_: IOException) {}
                throw e
            }
        }
}

private fun String.isIpLiteral() = matches(Regex("""^\d{1,3}(\.\d{1,3}){3}$""")) || contains(':')

/**
 * One connection. Writes take [lock] (one packet at a time); the watchdog never does, so a broker that stops reading
 * (full send buffer, a NAT black hole) can't stall it: it closes the socket, which unblocks the stuck writer
 * (CODE-REVIEW-ANDROID M3). PINGREQ is skipped while another write holds the lock.
 */
private class MiniMqttLink(private val sock: Socket, private val inp: InputStream, private val out: OutputStream, keepAliveSec: Int,
                           private val writeTimeoutMs: Long) : MqttLink {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override val incoming = Channel<MqttIncoming>(16, BufferOverflow.DROP_OLDEST)
    override val closed = CompletableDeferred<Throwable?>()
    private var packetId = 0
    @Volatile private var lastRx = System.nanoTime()
    private val lock = java.util.concurrent.locks.ReentrantLock()
    /** When the write in progress started (nanoTime), or 0 when none is. */
    @Volatile private var writeStarted = 0L

    init {
        scope.launch {
            try {
                while (true) {
                    val (type, body) = Mqtt.readPacket(inp)
                    lastRx = System.nanoTime()
                    when (type) {
                        Mqtt.PUBLISH -> Mqtt.parsePublish(body.first, body.second)?.let { (msg, ackId) ->
                            if (ackId != null) write(Mqtt.puback(ackId))
                            incoming.trySend(msg)
                        }
                        else -> Unit // SUBACK, PINGRESP, PUBACK
                    }
                }
            } catch (e: Exception) { finish(e) }
        }
        // Watchdog: reads only volatile fields, never the write lock.
        scope.launch {
            val tick = (keepAliveSec * 250L).coerceIn(50L, 1000L)
            while (true) {
                delay(tick)
                val now = System.nanoTime()
                if ((now - lastRx) / 1_000_000 > keepAliveSec * 1500L) { finish(IOException("the broker stopped answering")); break }
                val w = writeStarted
                if (w != 0L && (now - w) / 1_000_000 > writeTimeoutMs) { finish(IOException("the broker stopped reading")); break }
            }
        }
        // Keep-alive ping: skipped when a write is in progress (that write is traffic too, and the watchdog covers it).
        scope.launch {
            val every = keepAliveSec * 750L
            while (true) {
                delay(every)
                try { write(Mqtt.PINGREQ_BYTES, skipIfBusy = true) } catch (e: IOException) { finish(e); break }
            }
        }
    }

    private suspend fun write(b: ByteArray, skipIfBusy: Boolean = false) = withContext(Dispatchers.IO) {
        if (skipIfBusy) { if (!lock.tryLock()) return@withContext } else lock.lock()
        try {
            writeStarted = System.nanoTime()
            out.write(b); out.flush()
        } catch (e: IOException) { finish(e); throw e }
        finally { writeStarted = 0L; lock.unlock() }
    }

    override suspend fun publish(topic: String, payload: ByteArray, retained: Boolean) {
        if (closed.isCompleted) throw IOException("not connected")
        write(Mqtt.publish(topic, payload, retained))
    }

    override suspend fun subscribe(filters: List<String>) {
        if (filters.isEmpty()) return
        packetId = packetId % 0xffff + 1
        write(Mqtt.subscribe(packetId, filters))
    }

    private fun finish(e: Throwable?) {
        if (!closed.complete(e)) return
        try { sock.close() } catch (_: IOException) {}
        incoming.close()
        scope.cancel()
    }

    override fun close() {
        if (closed.isCompleted) return
        // Best effort, and never wait behind a stuck write.
        if (lock.tryLock()) try { out.write(Mqtt.DISCONNECT_BYTES); out.flush() } catch (_: IOException) {} finally { lock.unlock() }
        finish(null)
    }
}

/** MQTT 3.1.1 wire format (OASIS mqtt-v3.1.1, section 2-3), just the packets the proxy uses. Shared with the test broker. */
object Mqtt {
    const val CONNECT = 1; const val CONNACK = 2; const val PUBLISH = 3; const val PUBACK = 4
    const val SUBSCRIBE = 8; const val SUBACK = 9; const val PINGREQ = 12; const val PINGRESP = 13; const val DISCONNECT = 14
    val PINGREQ_BYTES = byteArrayOf(0xC0.toByte(), 0)
    val DISCONNECT_BYTES = byteArrayOf(0xE0.toByte(), 0)
    /** Largest packet we accept from the broker. It allows 1 KiB (efmesh-broker max_packet_size); a ServiceEnvelope is well under that. */
    const val MAX_PACKET = 4 * 1024

    private fun str(o: ByteArrayOutputStream, s: String) = bin(o, s.toByteArray(Charsets.UTF_8))
    private fun bin(o: ByteArrayOutputStream, b: ByteArray) { require(b.size <= 0xffff); o.write(b.size shr 8); o.write(b.size and 0xff); o.write(b) }

    fun packet(first: Int, body: ByteArray): ByteArray {
        val o = ByteArrayOutputStream(body.size + 5)
        o.write(first)
        var n = body.size
        do { var d = n % 128; n /= 128; if (n > 0) d = d or 0x80; o.write(d) } while (n > 0)
        o.write(body)
        return o.toByteArray()
    }

    fun connect(clientId: String, username: String?, password: String?, keepAliveSec: Int): ByteArray {
        val o = ByteArrayOutputStream()
        str(o, "MQTT"); o.write(4)
        var flags = 0x02 // clean session
        if (username != null) flags = flags or 0x80
        if (username != null && password != null) flags = flags or 0x40
        o.write(flags); o.write(keepAliveSec shr 8); o.write(keepAliveSec and 0xff)
        str(o, clientId)
        if (username != null) str(o, username)
        if (username != null && password != null) bin(o, password.toByteArray(Charsets.UTF_8))
        return packet(CONNECT shl 4, o.toByteArray())
    }

    fun publish(topic: String, payload: ByteArray, retained: Boolean): ByteArray {
        val o = ByteArrayOutputStream(payload.size + topic.length + 2)
        str(o, topic); o.write(payload)
        return packet((PUBLISH shl 4) or (if (retained) 1 else 0), o.toByteArray())
    }

    fun subscribe(id: Int, filters: List<String>): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(id shr 8); o.write(id and 0xff)
        for (f in filters) { str(o, f); o.write(0) } // QoS 0
        return packet((SUBSCRIBE shl 4) or 0x02, o.toByteArray())
    }

    fun puback(id: Int) = packet(PUBACK shl 4, byteArrayOf((id shr 8).toByte(), (id and 0xff).toByte()))

    /** One packet: (type, (first byte, body)). Throws EOFException when the stream ends. */
    fun readPacket(inp: InputStream): Pair<Int, Pair<Int, ByteArray>> {
        val first = inp.read(); if (first < 0) throw EOFException("the broker closed the connection")
        var mult = 1; var len = 0; var i = 0
        while (true) {
            val d = inp.read(); if (d < 0) throw EOFException("cut off")
            len += (d and 0x7f) * mult; mult *= 128
            if (d and 0x80 == 0) break
            if (++i >= 4) throw IOException("bad packet length")
        }
        if (len > MAX_PACKET) throw IOException("packet too big ($len bytes)")
        val body = ByteArray(len); var got = 0
        while (got < len) { val n = inp.read(body, got, len - got); if (n < 0) throw EOFException("cut off"); got += n }
        return (first shr 4) to (first to body)
    }

    /** A PUBLISH body: the message, and the packet id to PUBACK (QoS 1) or null. QoS 2 (we never subscribe at it) is dropped. */
    fun parsePublish(first: Int, body: ByteArray): Pair<MqttIncoming, Int?>? {
        if ((first shr 1) and 3 >= 2) return null
        if (body.size < 2) return null
        val tl = ((body[0].toInt() and 0xff) shl 8) or (body[1].toInt() and 0xff)
        if (2 + tl > body.size) return null
        val topic = String(body, 2, tl, Charsets.UTF_8)
        val qos = (first shr 1) and 3
        var p = 2 + tl
        var id: Int? = null
        if (qos > 0) { if (p + 2 > body.size) return null; id = ((body[p].toInt() and 0xff) shl 8) or (body[p + 1].toInt() and 0xff); p += 2 }
        return MqttIncoming(topic, body.copyOfRange(p, body.size), first and 1 == 1) to id
    }

    /** A fresh client id per connection: nothing that names the person or the radio. */
    fun randomClientId(rng: SecureRandom = SecureRandom()): String = "efmesh-" + ByteArray(6).also { rng.nextBytes(it) }.joinToString("") { "%02x".format(it) }
}
