// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.mqtt.Mqtt
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A tiny MQTT 3.1.1 broker on a loopback port for unit tests: takes CONNECT (answers [connackCode]), records
 * PUBLISH and SUBSCRIBE, answers PINGREQ, and can push a PUBLISH to its clients. Plain TCP, no TLS, no routing.
 */
class FakeBroker(port: Int = 0) : AutoCloseable {
    class Published(val topic: String, val payload: ByteArray, val retained: Boolean, val clientId: String)
    class Login(val clientId: String, val username: String?, val password: String?)

    private val server = ServerSocket().apply { reuseAddress = true; bind(java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port), 8) }
    val port: Int get() = server.localPort
    val published = CopyOnWriteArrayList<Published>()
    val subscriptions = CopyOnWriteArrayList<String>()
    val logins = CopyOnWriteArrayList<Login>()
    private val clients = CopyOnWriteArrayList<Pair<Socket, OutputStream>>()
    @Volatile var connackCode = 0
    @Volatile var connections = 0

    init {
        thread(isDaemon = true, name = "fake-broker") {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: Exception) { break }
                connections++
                thread(isDaemon = true) { serve(s) }
            }
        }
    }

    private fun serve(s: Socket) {
        val out = s.getOutputStream(); var id = "?"
        try {
            val inp = s.getInputStream()
            while (true) {
                val (type, fb) = Mqtt.readPacket(inp)
                val body = fb.second
                when (type) {
                    Mqtt.CONNECT -> {
                        val d = DataInputStream(ByteArrayInputStream(body))
                        fun str(): String { val n = d.readUnsignedShort(); val b = ByteArray(n); d.readFully(b); return String(b) }
                        str(); d.readByte(); val flags = d.readUnsignedByte(); d.readUnsignedShort()
                        id = str()
                        val user = if (flags and 0x80 != 0) str() else null
                        val pass = if (flags and 0x40 != 0) str() else null
                        logins += Login(id, user, pass)
                        synchronized(out) { out.write(Mqtt.packet(Mqtt.CONNACK shl 4, byteArrayOf(0, connackCode.toByte()))); out.flush() }
                        if (connackCode != 0) { s.close(); return }
                        clients += s to out
                    }
                    Mqtt.PUBLISH -> Mqtt.parsePublish(fb.first, body)?.let { (m, _) -> published += Published(m.topic, m.payload, m.retained, id) }
                    Mqtt.SUBSCRIBE -> {
                        var p = 2
                        while (p < body.size) { val n = ((body[p].toInt() and 0xff) shl 8) or (body[p + 1].toInt() and 0xff); subscriptions += String(body, p + 2, n); p += 3 + n }
                        synchronized(out) { out.write(Mqtt.packet(Mqtt.SUBACK shl 4, byteArrayOf(body[0], body[1], 0))); out.flush() }
                    }
                    Mqtt.PINGREQ -> synchronized(out) { out.write(byteArrayOf(0xD0.toByte(), 0)); out.flush() }
                    Mqtt.DISCONNECT -> break
                }
            }
        } catch (_: Exception) {} finally { clients.removeIf { it.first == s }; s.close() }
    }

    /** Send a message to every connected client (as if someone published on a topic they subscribed to). */
    fun push(topic: String, payload: ByteArray, retained: Boolean = false) {
        val b = Mqtt.publish(topic, payload, retained)
        for ((_, o) in clients) synchronized(o) { o.write(b); o.flush() }
    }

    /** Cut every client off (a broker restart or a network drop). */
    fun dropAll() { for ((s, _) in clients) s.close() }

    override fun close() { server.close(); dropAll() }
}
