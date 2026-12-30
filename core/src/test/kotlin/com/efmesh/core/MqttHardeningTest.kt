// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.mqtt.MiniMqttConnector
import com.efmesh.core.mqtt.Mqtt
import com.efmesh.core.mqtt.MqttEndpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

/**
 * MiniMqtt under a hostile or broken network (CODE-REVIEW-ANDROID M3, L9) and a real TLS handshake that proves the
 * host name check (L10). The TLS fixtures in test resources are throwaway P-256 certificates (OpenSSL 3, named curve)
 * from a test CA that nothing trusts; the CA's own signing secret was deleted after signing. Store password: test-only.
 */
class MqttHardeningTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closers = CopyOnWriteArrayList<AutoCloseable>()
    @After fun tearDown() { scope.cancel(); closers.forEach { runCatching { it.close() } } }

    private suspend fun until(ms: Long = 5000, cond: () -> Boolean): Boolean = withTimeoutOrNull(ms) { while (!cond()) delay(20); true } ?: false

    /** Accepts, answers the CONNECT with a CONNACK, then never reads again. [pingEveryMs] > 0: keeps sending PINGRESPs anyway. */
    private fun stallingBroker(pingEveryMs: Long = 0): ServerSocket {
        val server = ServerSocket().apply { receiveBufferSize = 4096; bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)) }
        closers += server
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: Exception) { break }
                closers += s
                thread(isDaemon = true) {
                    try {
                        Mqtt.readPacket(s.getInputStream())
                        val out = s.getOutputStream()
                        out.write(Mqtt.packet(Mqtt.CONNACK shl 4, byteArrayOf(0, 0))); out.flush()
                        while (pingEveryMs > 0 && !s.isClosed) { Thread.sleep(pingEveryMs); out.write(byteArrayOf(0xD0.toByte(), 0)); out.flush() }
                    } catch (_: Exception) {}
                }
            }
        }
        return server
    }

    private fun publishForever(link: com.efmesh.core.mqtt.MqttLink) = scope.launch(Dispatchers.IO) {
        val big = ByteArray(64 * 1024)
        try { while (true) link.publish("msh/EF/2/e/forest-chat/!1", big, false) } catch (_: IOException) {}
    }

    @Test fun silentBrokerThatStopsReadingIsClosed() = runBlocking {
        val b = stallingBroker()
        val link = MiniMqttConnector(keepAliveSec = 1, writeTimeoutMs = 1000).connect(MqttEndpoint("127.0.0.1", b.localPort, false), "t", null, null)
        val pub = publishForever(link)
        assertTrue("watchdog closed the stalled link", until(3000) { link.closed.isCompleted })
        assertTrue("the stuck publish was released", until(2000) { pub.isCompleted })
    }

    @Test fun brokerThatAnswersButStopsReadingIsClosed() = runBlocking {
        // PINGRESPs keep arriving (so the read side looks alive); only the write timeout can catch this one.
        val b = stallingBroker(pingEveryMs = 200)
        val link = MiniMqttConnector(keepAliveSec = 1, writeTimeoutMs = 1000).connect(MqttEndpoint("127.0.0.1", b.localPort, false), "t", null, null)
        val pub = publishForever(link)
        assertTrue(until(4000) { link.closed.isCompleted })
        assertTrue(until(2000) { pub.isCompleted })
    }

    @Test fun oversizedAndQos2PacketsAreRefused() {
        val big = Mqtt.publish("a", ByteArray(Mqtt.MAX_PACKET + 1), false)
        try { Mqtt.readPacket(big.inputStream()); fail("too big") } catch (e: IOException) { assertTrue(e.message!!.contains("too big")) }
        val qos2 = Mqtt.publish("a", byteArrayOf(1), false).also { it[0] = (it[0].toInt() or 0x04).toByte() } // QoS 2 flag
        val (type, fb) = Mqtt.readPacket(qos2.inputStream())
        assertEquals(Mqtt.PUBLISH, type)
        assertEquals(null, Mqtt.parsePublish(fb.first, fb.second))
    }

    // ---------------------------------------------------------------- TLS host name verification

    private fun store(name: String): KeyStore = KeyStore.getInstance("PKCS12").apply {
        MqttHardeningTest::class.java.getResourceAsStream("/tls/$name.p12")!!.use { load(it, "test-only".toCharArray()) }
    }

    /** A TLS MQTT "broker" on loopback presenting the certificate for [certName]. */
    private fun tlsBroker(certName: String): Pair<SSLServerSocket, CopyOnWriteArrayList<String>> {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store(certName), "test-only".toCharArray()) }
        val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        val server = ctx.serverSocketFactory.createServerSocket(0, 8, InetAddress.getLoopbackAddress()) as SSLServerSocket
        closers += server
        val logins = CopyOnWriteArrayList<String>()
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s: Socket = try { server.accept() } catch (_: Exception) { break }
                closers += s
                thread(isDaemon = true) {
                    try {
                        Mqtt.readPacket(s.getInputStream()); logins += "connect"
                        s.getOutputStream().apply { write(Mqtt.packet(Mqtt.CONNACK shl 4, byteArrayOf(0, 0))); flush() }
                        while (true) Mqtt.readPacket(s.getInputStream())
                    } catch (_: Exception) {} finally { s.close() }
                }
            }
        }
        return server to logins
    }

    /** Trusts only the test CA: injected in tests; the app always uses the system trust store. */
    private fun testTrust(): () -> SSLSocketFactory = {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store("ca")) }
        SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }.socketFactory
    }

    @Test fun tlsRightNameAndTrustedCaIsAccepted() = runBlocking {
        val (server, logins) = tlsBroker("localhost")
        val link = MiniMqttConnector(tlsFactory = testTrust()).connect(MqttEndpoint("localhost", server.localPort, tls = true), "t", null, null)
        link.publish("msh/EF/2/e/forest-chat/!1", byteArrayOf(1), false)
        assertEquals(listOf("connect"), logins.toList())
        link.close()
    }

    @Test fun tlsCertificateForAnotherNameIsRefused() = runBlocking {
        val (server, logins) = tlsBroker("wrong.invalid") // signed by the trusted test CA, but for another name
        try {
            MiniMqttConnector(tlsFactory = testTrust()).connect(MqttEndpoint("localhost", server.localPort, tls = true), "t", null, null)
            fail("a certificate for wrong.invalid must not be accepted for localhost")
        } catch (e: SSLException) { /* refused in the handshake */ }
        assertTrue("never got as far as the MQTT login", logins.isEmpty())
    }

    @Test fun tlsRightCertButIpAddressNameIsRefused() = runBlocking {
        val (server, _) = tlsBroker("localhost")
        try {
            MiniMqttConnector(tlsFactory = testTrust()).connect(MqttEndpoint("127.0.0.1", server.localPort, tls = true), "t", null, null)
            fail("the certificate names localhost, not 127.0.0.1")
        } catch (e: SSLException) {}
    }

    @Test fun tlsTestCaIsNotTrustedByDefault() = runBlocking {
        val (server, _) = tlsBroker("localhost")
        try {
            MiniMqttConnector().connect(MqttEndpoint("localhost", server.localPort, tls = true), "t", null, null)
            fail("the system trust store must refuse the test CA")
        } catch (e: SSLException) {}
    }
}
