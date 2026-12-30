// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.mqtt.MiniMqttConnector
import com.efmesh.core.mqtt.MqttConnector
import com.efmesh.core.mqtt.MqttEndpoint
import com.efmesh.core.mqtt.MqttIncoming
import com.efmesh.core.mqtt.PhoneUplink
import com.efmesh.core.mqtt.UplinkPlan
import com.efmesh.core.mqtt.UplinkStatus
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.TcpTransport
import com.efmesh.core.rules.B64
import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.EfMqtt
import com.efmesh.core.rules.SquadRules
import com.google.protobuf.ByteString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.meshtastic.proto.ChannelProtos.ChannelSettings
import org.meshtastic.proto.ChannelProtos.ModuleSettings
import org.meshtastic.proto.MQTTProtos.ServiceEnvelope
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.Portnums.PortNum
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

/**
 * The phone uplink end to end, all on this machine: the two EF firmware sim nodes (efmesh-app sim/ef, proxy_to_client
 * on by default) through sim/ef/airproxy.py (A 127.0.0.1:4423, B :4424), and efmesh-broker's mosquitto with its real
 * config and test certificate on a LOCAL port. The radio's MQTT says mqtt.efmesh.com; this test maps that, and only
 * that, to the local broker and refuses any other host, so nothing can reach an internet broker.
 *
 * Runs only with -Pefmesh.uplinkSim=true (it writes a squad to both radios and sends texts on the sim air).
 * Needs -Pefmesh.uplinkSim.port, .ca (the test certificate), .efgw and .observer (files holding the test logins).
 */
class UplinkSimIntegrationTest {
    private fun prop(k: String) = System.getProperty("efmesh.uplinkSim.$k")
    private val forestKey = B64.decode(SquadRules.FOREST_CHAT_KEY_B64)
    /** Meshtastic's default channel key (psk AQ== = index 1 = this key), used by the blank primary. */
    private val defaultKey = byteArrayOf(0xd4.toByte(), 0xf1.toByte(), 0xbb.toByte(), 0x3a, 0x20, 0x29, 0x07, 0x59, 0xf0.toByte(), 0xbc.toByte(), 0xff.toByte(), 0xab.toByte(), 0xcf.toByte(), 0x4e, 0x69, 0x01)
    private val squadName = "UpOwls"
    private val squadKey = ByteArray(32).also { SecureRandom().nextBytes(it) }

    /** Trust exactly the test certificate (tests only; the app uses the phone's own trust store). */
    private fun testTls(): SSLSocketFactory {
        val cert = File(prop("ca")).inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null); setCertificateEntry("test", cert) }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        return SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }.socketFactory
    }

    /** Wraps a connector so it can only ever reach loopback. */
    private fun localOnly(c: MqttConnector) = MqttConnector { ep, id, u, p ->
        check(ep.host == "localhost" || ep.host == "127.0.0.1") { "refusing non-local broker ${ep.host}" }
        c.connect(ep, id, u, p)
    }

    private fun xorHash(b: ByteArray) = b.fold(0) { h, x -> h xor (x.toInt() and 0xff) }
    private fun chanHash(name: String, key: ByteArray) = xorHash(name.toByteArray()) xor xorHash(key)

    /** The firmware's AES-CTR (CryptoEngine): nonce = packet id (u64 LE) + from (u32 LE) + 4 zero bytes. */
    private fun decrypt(p: MeshProtos.MeshPacket, key: ByteArray): MeshProtos.Data? = try {
        val nonce = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(p.id.toLong() and 0xffffffffL).putInt(p.from).putInt(0).array()
        val c = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(nonce)) }
        MeshProtos.Data.parseFrom(c.doFinal(p.encrypted.toByteArray())).takeIf { it.portnumValue != 0 }
    } catch (_: Exception) { null }

    @Test fun phoneUplinkToLocalBroker() = runBlocking {
        assumeTrue("set -Pefmesh.uplinkSim=true", System.getProperty("efmesh.uplinkSim") == "true")
        val port = prop("port").toInt()
        val efgw = File(prop("efgw")).readText().trim(); val observer = File(prop("observer")).readText().trim()
        val tls = testTls()
        val out = JSONObject(); val t0 = System.nanoTime()
        fun sec() = Math.round((System.nanoTime() - t0) / 1e7) / 100.0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // 0. The phone's normal trust store must refuse the self-signed test certificate (proves validation is on).
            val sys = runCatching { MiniMqttConnector().connect(MqttEndpoint("localhost", port, true), "efmesh-check", "efgw", efgw) }
            out.put("systemTrustRefusesTestCert", sys.isFailure); out.put("systemTrustError", sys.exceptionOrNull()?.javaClass?.simpleName)
            assertTrue("system trust store accepted a self-signed cert", sys.isFailure)

            // 1. Observer on the broker (test-only login that reads msh/#): sees what the broker accepted.
            val seen = CopyOnWriteArrayList<Pair<Double, MqttIncoming>>()
            val obs = localOnly(MiniMqttConnector(tlsFactory = { tls })).connect(MqttEndpoint("localhost", port, true), "efmesh-observer", "observer", observer)
            obs.subscribe(listOf("msh/#"))
            scope.launch { for (m in obs.incoming) seen += sec() to m }

            // 2. The app's radio sessions (AppModel.connectTcp defaults) on both nodes via the air proxy.
            val a = RadioSession({ TcpTransport("127.0.0.1", 4423) }, scope); a.start()
            val b = RadioSession({ TcpTransport("127.0.0.1", 4424) }, scope); b.start()
            assertNotNull("A ready", a.awaitReady(30_000)); assertNotNull("B ready", b.awaitReady(30_000))
            val snapA = a.state.value.snapshot
            out.put("radioMqtt", JSONObject().put("enabled", snapA.mqtt.enabled).put("proxyToClient", snapA.mqtt.proxyToClientEnabled)
                .put("address", snapA.mqtt.address).put("root", snapA.mqtt.root).put("tls", snapA.mqtt.tlsEnabled).put("encryption", snapA.mqtt.encryptionEnabled))
            out.put("radioChannels", JSONArray(snapA.liveChannels.map { "${it.index}:${it.settings.name.ifEmpty { "(blank)" }} prec=${it.settings.moduleSettings.positionPrecision} up=${it.settings.uplinkEnabled} down=${it.settings.downlinkEnabled} ${Checker.classify(it)}" }))
            val myA = a.state.value.myNodeNum!!; val myB = b.state.value.myNodeNum!!

            // 3. A real squad in slot 1 on both radios (replaces the sample), exact position, uplink off (EF profile).
            val sq = snapA.channel(1)!!.toBuilder().setRoleValue(2).setSettings(ChannelSettings.newBuilder().setName(squadName)
                .setPsk(ByteString.copyFrom(squadKey)).setModuleSettings(ModuleSettings.newBuilder().setPositionPrecision(32))).build()
            a.setChannel(sq); b.setChannel(sq)
            delay(3000)
            val forest = a.state.value.snapshot.liveChannels.first { Checker.classify(it) == "forest-chat" }.index

            // 4. The uplink on A, exactly as the app builds it except: EF's address -> the local broker, test trust, test login.
            val fromRadio = CopyOnWriteArrayList<String>()
            scope.launch { a.proxyFromRadio.collect { fromRadio += it.topic } }
            val logLines = CopyOnWriteArrayList<String>()
            val up = PhoneUplink(a, scope, MutableStateFlow(true), localOnly(MiniMqttConnector(tlsFactory = { tls })),
                endpointFor = { c -> PhoneUplink.efEndpoint(c)?.let { MqttEndpoint("localhost", port, tls = true) } },
                login = { EfMqtt.USERNAME to efgw }, log = { logLines += it })
            up.start()
            val connected = withTimeoutOrNull(20_000) { while (up.status.value != UplinkStatus.Connected) delay(50); true } ?: false
            out.put("connectedAfterS", sec()); assertTrue("uplink connected: ${up.status.value}", connected)
            val plan = PhoneUplink.decide(true, true, a.state.value.snapshot) as UplinkPlan.Run
            out.put("plan", JSONObject().put("uplinkChannels", JSONArray(plan.uplinkChannels.sorted())).put("subscriptions", JSONArray(plan.subscriptions)))
            val tStart = sec()

            // 5. Traffic: texts on forest-chat and the squad from both, then the phones' positions (A and B have no GPS).
            a.sendText("uplink test forest A", forest); a.sendText("squad secret A", 1)
            b.sendText("uplink test forest B", forest); b.sendText("squad secret B", 1)
            a.sendPhonePosition(43.5245678, -86.3661234); b.sendPhonePosition(43.5249, -86.3655)
            delay(45_000)
            out.put("windowS", sec() - tStart)

            // 6. Judge from what the broker accepted (observer), not from the app's own counters.
            val squadHash = chanHash(squadName, squadKey); val forestHash = chanHash("forest-chat", forestKey)
            val rows = JSONArray(); var positions = 0; var leaks = 0; var badTopic = 0; var finePos = 0; var forestTextA = false
            for ((t, m) in seen) {
                val r = JSONObject().put("t", t).put("topic", m.topic.replace(Regex("!([0-9a-f]{8})$")) { if (it.groupValues[1] == "%08x".format(myA)) "!<A>" else "!<other>" })
                val okTopic = Regex("^msh/EF/2/e/(MediumFast|forest-chat|Weather)/!%08x$".format(myA)).matches(m.topic)
                if (!okTopic) badTopic++
                if (squadName in m.topic) leaks++
                val env = runCatching { ServiceEnvelope.parseFrom(m.payload) }.getOrNull()
                if (env == null) { r.put("envelope", false); rows.put(r); continue }
                val p = env.packet
                r.put("channelId", env.channelId).put("from", when (p.from) { myA -> "A"; myB -> "B"; else -> "other" }).put("chanHash", p.channel)
                if (env.channelId == squadName || p.channel == squadHash) leaks++
                val data = if (p.hasDecoded()) p.decoded.also { r.put("wire", "plain (sim relay)") } else decrypt(p, if (p.channel == forestHash) forestKey else defaultKey).also { r.put("wire", "encrypted") }
                if (data != null) {
                    r.put("port", data.portnum.name)
                    if (data.portnum == PortNum.POSITION_APP) {
                        positions++
                        val pos = MeshProtos.Position.parseFrom(data.payload)
                        r.put("precisionBits", pos.precisionBits).put("lat", pos.latitudeI).put("lon", pos.longitudeI)
                        if (env.channelId != "forest-chat" || pos.precisionBits == 0 || pos.precisionBits > 19) finePos++
                    }
                    if (data.portnum == PortNum.TEXT_MESSAGE_APP) {
                        val txt = data.payload.toStringUtf8(); r.put("text", txt)
                        if ("squad" in txt) leaks++
                        if (txt == "uplink test forest A") forestTextA = true
                    }
                } else r.put("port", "undecodable")
                rows.put(r)
            }
            val st = up.stats.value
            out.put("observed", rows).put("observedCount", seen.size).put("positions", positions).put("leaks", leaks).put("badTopics", badTopic)
                .put("positionsFinerThan19OrOffForest", finePos).put("forestTextAUplinked", forestTextA)
                .put("radioHandedOver", JSONArray(fromRadio.map { it.replace(Regex("!([0-9a-f]{8})$"), "!<id>") }))
                .put("stats", JSONObject().put("fromRadio", st.fromRadio).put("published", st.published).put("refused", st.refused)
                    .put("droppedOffline", st.droppedOffline).put("toRadio", st.toRadio).put("connects", st.connects))
                .put("uplinkLog", JSONArray(logLines))
            prop("out")?.let { File(it).writeText(out.toString(2)) }
            println("UPLINK-SIM " + out.toString())
            assertEquals("squad on MQTT", 0, leaks)
            assertEquals("topic outside the broker's gateway ACL", 0, badTopic)
            assertEquals("position finer than 19 bits or off forest-chat", 0, finePos)
            assertTrue("A's forest-chat text reached the broker", forestTextA)
            assertTrue("a forest-chat position reached the broker", positions >= 1)
            assertEquals("the broker got everything the uplink published", st.published, seen.size)
            up.stop(); obs.close(); a.close(); b.close()
        } finally { scope.cancel() }
    }
}
