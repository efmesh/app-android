// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.mqtt.MiniMqttConnector
import com.efmesh.core.mqtt.Mqtt
import com.efmesh.core.mqtt.MqttEndpoint
import com.efmesh.core.mqtt.MqttIncoming
import com.efmesh.core.mqtt.MqttRefused
import com.efmesh.core.mqtt.OffReason
import com.efmesh.core.mqtt.PhoneUplink
import com.efmesh.core.mqtt.UplinkPlan
import com.efmesh.core.mqtt.UplinkStatus
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.TcpTransport
import com.efmesh.core.rules.EfMqtt
import com.efmesh.core.rules.Snapshot
import com.efmesh.core.rules.SquadRules
import com.google.protobuf.ByteString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.meshtastic.proto.ConfigProtos.Config
import org.meshtastic.proto.MQTTProtos.ServiceEnvelope
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig

/** The phone uplink (MQTT client proxy) against [FakeRadio] and [FakeBroker], both on loopback. No internet broker. */
class PhoneUplinkTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closers = java.util.concurrent.CopyOnWriteArrayList<AutoCloseable>()
    @After fun tearDown() { scope.cancel(); closers.forEach { runCatching { it.close() } } }
    private fun <T : AutoCloseable> keep(t: T) = t.also { closers += it }

    private val squadKey = bytes(32, 7)
    private val efMqtt = ModuleConfig.MQTTConfig.newBuilder().setEnabled(true).setProxyToClientEnabled(true).setAddress(EfMqtt.ADDRESS)
        .setUsername(EfMqtt.USERNAME).setPassword(EfMqtt.TEST_PLACEHOLDER).setRoot(EfMqtt.ROOT).setTlsEnabled(true).setEncryptionEnabled(true).build()

    /** EF layout: primary blank (uplink), squad slot 1 (never uplink), forest-chat slot 2 (uplink). */
    private fun efNode(mqtt: ModuleConfig.MQTTConfig = efMqtt, squadUplink: Boolean = false, downlink: Boolean = false, wifi: Boolean = false): Snapshot {
        val s = freshNode(listOf(ch(0, 1, "", byteArrayOf(1), 0, uplink = true, downlink = downlink), ch(1, 2, "Owls", squadKey, 32, uplink = squadUplink),
            ch(2, 2, "forest-chat", b64(SquadRules.FOREST_CHAT_KEY_B64), 19, uplink = true)), hasWifi = wifi, mqtt = mqtt)
        val lora = s.lora.toBuilder().setModemPreset(Config.LoRaConfig.ModemPreset.MEDIUM_FAST).build()
        return if (wifi) s.copy(lora = lora, network = Config.NetworkConfig.newBuilder().setWifiEnabled(true).setWifiSsid("camp").build()) else s.copy(lora = lora)
    }

    /** Keys of efNode's channels by topic name, for the channel hash an encrypted envelope carries. */
    private val keys = mapOf("MediumFast" to byteArrayOf(1), "forest-chat" to b64(SquadRules.FOREST_CHAT_KEY_B64), "Owls" to squadKey, "Weather" to b64("Ww=="))

    /** What the firmware publishes on `<root>/2/e/<channel>/<gw>`: a ServiceEnvelope with the encrypted packet. */
    private fun env(topic: String, id: Int = 1, channelId: String? = null, hash: Int? = null, pki: Boolean = false, decoded: Boolean = false): ByteArray {
        val (chan, gw) = topic.substringAfter("/2/e/").split('/')
        val pkt = MeshProtos.MeshPacket.newBuilder().setFrom(0x1234abcd).setTo(-1).setId(id).setPkiEncrypted(pki)
            .setChannel(hash ?: keys[chan]?.let { PhoneUplink.channelHash(chan, it) } ?: 0)
        if (decoded) pkt.setDecoded(MeshProtos.Data.newBuilder().setPortnum(org.meshtastic.proto.Portnums.PortNum.TEXT_MESSAGE_APP).setPayload(ByteString.copyFromUtf8("hi")))
        else pkt.setEncrypted(ByteString.copyFrom(byteArrayOf(9, 9, 9, id.toByte())))
        return ServiceEnvelope.newBuilder().setChannelId(channelId ?: chan).setGatewayId(gw).setPacket(pkt).build().toByteArray()
    }

    private fun proxy(topic: String, data: ByteArray? = null, text: String? = null, retained: Boolean = false, id: Int = 1) =
        MeshProtos.MqttClientProxyMessage.newBuilder().setTopic(topic).setRetained(retained).also {
            if (text != null) it.text = text else it.data = ByteString.copyFrom(data ?: if ("/2/e/" in topic) env(topic, id) else byteArrayOf(1, 2, 3))
        }.build()

    private class Rig(val radio: FakeRadio, val broker: FakeBroker, val session: RadioSession, val uplink: PhoneUplink, val allowed: MutableStateFlow<Boolean>)

    private suspend fun rig(node: Snapshot = efNode(), allowedAtStart: Boolean = true, broker: FakeBroker = keep(FakeBroker()),
                            maxQueue: Int = 32, maxAgeMs: Long = 60_000, clock: () -> Long = System::currentTimeMillis): Rig {
        val r = keep(FakeRadio(node))
        val s = RadioSession({ TcpTransport("127.0.0.1", r.port) }, scope, configTimeoutMs = 5000, maxBackoffMs = 300)
        s.start(); assertNotNull(s.awaitReady(5000))
        val allowed = MutableStateFlow(allowedAtStart)
        // Every test endpoint is loopback: the EF address in the radio's settings maps to the fake broker here.
        val u = PhoneUplink(s, scope, allowed, MiniMqttConnector(keepAliveSec = 5),
            endpointFor = { c -> PhoneUplink.efEndpoint(c)?.let { MqttEndpoint("127.0.0.1", broker.port, tls = false) } },
            login = { "efgw" to "test-login" }, clock = clock, maxQueue = maxQueue, maxAgeMs = maxAgeMs, minBackoffMs = 100, maxBackoffMs = 400, stableMs = 60_000)
        u.start()
        return Rig(r, broker, s, u, allowed)
    }

    private suspend fun until(ms: Long = 5000, cond: () -> Boolean): Boolean = withTimeoutOrNull(ms) { while (!cond()) delay(20); true } ?: false

    // ---------------------------------------------------------------- the decision (pure)

    @Test fun decideFollowsTheRadioAndTheSetting() {
        val ef = efNode()
        assertEquals(UplinkPlan.Off(OffReason.SETTING_OFF), PhoneUplink.decide(false, true, ef))
        assertEquals(UplinkPlan.Off(OffReason.NO_RADIO), PhoneUplink.decide(true, false, ef))
        assertEquals(UplinkPlan.Off(OffReason.RADIO_ON_WIFI), PhoneUplink.decide(true, true, efNode(wifi = true)))
        // Wi-Fi turned on but no network name: not "set up on Wi-Fi" (efmesh-setup wifiSet), so the phone still carries it.
        val noSsid = ef.copy(network = Config.NetworkConfig.newBuilder().setWifiEnabled(true).build())
        assertTrue(PhoneUplink.decide(true, true, noSsid) is UplinkPlan.Run)
        assertEquals(UplinkPlan.Off(OffReason.RADIO_PROXY_OFF), PhoneUplink.decide(true, true, efNode(efMqtt.toBuilder().setProxyToClientEnabled(false).build())))
        assertEquals(UplinkPlan.Off(OffReason.RADIO_PROXY_OFF), PhoneUplink.decide(true, true, efNode(efMqtt.toBuilder().setEnabled(false).build())))
        assertEquals(UplinkPlan.Off(OffReason.NOT_EF_BROKER), PhoneUplink.decide(true, true, efNode(efMqtt.toBuilder().setAddress("mqtt.meshtastic.org").build())))
        assertEquals(UplinkPlan.Off(OffReason.NOT_EF_BROKER), PhoneUplink.decide(true, true, efNode(efMqtt.toBuilder().setRoot("msh/US").build())))
        val run = PhoneUplink.decide(true, true, ef) as UplinkPlan.Run
        assertEquals(MqttEndpoint(EfMqtt.ADDRESS, 8883, true), run.endpoint)
        assertEquals(setOf("MediumFast", "forest-chat"), run.uplinkChannels) // blank primary = the preset's name, like the firmware
        assertEquals("EF profile: downlink off everywhere, so nothing to subscribe", emptyList<String>(), run.subscriptions)
    }

    @Test fun squadIsNeverAnUplinkChannelEvenIfFlagged() {
        val run = PhoneUplink.decide(true, true, efNode(squadUplink = true)) as UplinkPlan.Run
        assertFalse("Owls" in run.uplinkChannels)
        assertFalse(PhoneUplink.mayPublish("msh/EF/2/e/Owls/!1234abcd", run))
    }

    @Test fun downlinkSubscribesPerChannelPlusPki() {
        val run = PhoneUplink.decide(true, true, efNode(downlink = true)) as UplinkPlan.Run
        assertEquals(listOf("msh/EF/2/e/MediumFast/+"), run.subscriptions)
    }

    @Test fun onlyOwnUplinkTopicsArePublished() {
        val run = PhoneUplink.decide(true, true, efNode()) as UplinkPlan.Run
        assertTrue(PhoneUplink.mayPublish("msh/EF/2/e/forest-chat/!1234abcd", run))
        assertTrue(PhoneUplink.mayPublish("msh/EF/2/e/MediumFast/!1234abcd", run))
        for (t in listOf("msh/EF/2/e/PKI/!1234abcd", "msh/EF/2/e/Weather/!1234abcd", "msh/EF/2/map/", "msh/EF/2/json/forest-chat/!1234abcd",
                         "msh/US/2/e/forest-chat/!1234abcd", "msh/EF/2/e/forest-chat/+", "msh/EF/2/e/forest-chat/#", "msh/EF/2/e/forest-chat/a/b", "msh/EF/2/e/forest-chat/"))
            assertFalse(t, PhoneUplink.mayPublish(t, run))
        val map = PhoneUplink.decide(true, true, efNode(efMqtt.toBuilder().setMapReportingEnabled(true).build())) as UplinkPlan.Run
        assertTrue(PhoneUplink.mayPublish("msh/EF/2/map/", map))
    }

    @Test fun addressPortAndEndpoint() {
        assertEquals("mqtt.efmesh.com" to 8883, PhoneUplink.hostPort("mqtt.efmesh.com", true))
        assertEquals("mqtt.efmesh.com" to 1883, PhoneUplink.hostPort("mqtt.efmesh.com", false))
        assertEquals("mqtt.efmesh.com" to 8443, PhoneUplink.hostPort("mqtt.efmesh.com:8443", true))
        assertEquals(MqttEndpoint(EfMqtt.ADDRESS, 8443, true), PhoneUplink.efEndpoint(efMqtt.toBuilder().setAddress("MQTT.efmesh.com:8443").setTlsEnabled(false).build()))
        assertEquals(null, PhoneUplink.efEndpoint(efMqtt.toBuilder().setAddress("mqtt.efmesh.com.example.net").build()))
    }

    @Test fun downlinkMessageForRadioHasHopLimitZero() {
        val env = ServiceEnvelope.newBuilder().setChannelId("MediumFast").setGatewayId("!0badbeef")
            .setPacket(MeshProtos.MeshPacket.newBuilder().setFrom(0x0badbeef).setHopLimit(3).setHopStart(3).setId(42)).build()
        val m = PhoneUplink.forRadio(MqttIncoming("msh/EF/2/e/MediumFast/!0badbeef", env.toByteArray(), false))!!
        val back = ServiceEnvelope.parseFrom(m.data)
        assertEquals(0, back.packet.hopLimit); assertEquals(3, back.packet.hopStart); assertEquals(42, back.packet.id)
        assertEquals(null, PhoneUplink.forRadio(MqttIncoming("msh/EF/2/e/MediumFast/!0badbeef", ByteArray(0), false)))
        assertEquals(null, PhoneUplink.forRadio(MqttIncoming("msh/EF/2/e/MediumFast/!0badbeef", "not an envelope".toByteArray(), false)))
    }

    // ---------------------------------------------------------------- the wire (fake broker)

    @Test fun miniClientSpeaksMqtt311() = runBlocking {
        val b = keep(FakeBroker())
        val link = MiniMqttConnector().connect(MqttEndpoint("127.0.0.1", b.port, false), "efmesh-test", "efgw", "pw")
        link.publish("msh/EF/2/e/forest-chat/!1", byteArrayOf(9, 8, 7), retained = true)
        link.subscribe(listOf("a/+", "b/#"))
        assertTrue(until { b.published.size == 1 && b.subscriptions.size == 2 })
        assertEquals("efgw", b.logins.single().username); assertEquals("pw", b.logins.single().password)
        val p = b.published.single()
        assertEquals("msh/EF/2/e/forest-chat/!1", p.topic); assertArrayEquals(byteArrayOf(9, 8, 7), p.payload); assertTrue(p.retained)
        b.push("a/x", ByteArray(300) { it.toByte() }) // > 127 bytes: two-byte remaining length
        val got = withTimeoutOrNull(3000) { link.incoming.receive() }!!
        assertEquals("a/x", got.topic); assertEquals(300, got.payload.size); assertEquals(299.toByte(), got.payload[299])
        link.close()
        assertTrue(until { link.closed.isCompleted })
    }

    @Test fun refusedLoginIsReported() = runBlocking {
        val b = keep(FakeBroker()).also { it.connackCode = 5 }
        try { MiniMqttConnector().connect(MqttEndpoint("127.0.0.1", b.port, false), "x", "efgw", "wrong"); fail("should refuse") }
        catch (e: MqttRefused) { assertEquals(5, e.code) }
    }

    @Test fun publishesWhatTheRadioHandsOverAsGiven() = runBlocking {
        val g = rig()
        assertTrue(until { g.uplink.status.value == UplinkStatus.Connected })
        val fc = env("msh/EF/2/e/forest-chat/!1234abcd", 5); val mf = env("msh/EF/2/e/MediumFast/!1234abcd", 6)
        g.radio.pushProxy(proxy("msh/EF/2/e/forest-chat/!1234abcd", fc))
        g.radio.pushProxy(proxy("msh/EF/2/e/MediumFast/!1234abcd", mf, retained = true))
        g.radio.pushProxy(proxy("msh/EF/2/e/Owls/!1234abcd"))      // squad: never
        g.radio.pushProxy(proxy("msh/EF/2/e/PKI/!1234abcd"))       // a DM: never
        assertTrue(until { g.broker.published.size == 2 && g.uplink.stats.value.refused == 2 })
        delay(200)
        val (a, b) = g.broker.published.toList()
        assertEquals("msh/EF/2/e/forest-chat/!1234abcd", a.topic); assertArrayEquals(fc, a.payload); assertFalse(a.retained)
        assertEquals("msh/EF/2/e/MediumFast/!1234abcd", b.topic); assertArrayEquals(mf, b.payload); assertTrue(b.retained)
        assertEquals(2, g.broker.published.size)
        assertEquals("efgw", g.broker.logins.single().username)
        assertTrue(g.broker.logins.single().clientId.matches(Regex("efmesh-[0-9a-f]{12}"))) // nothing naming the person or radio
        assertTrue("EF profile: no SUBSCRIBE at all", g.broker.subscriptions.isEmpty())
    }

    @Test fun settingOffMeansNoConnectionAndNothingSent() = runBlocking {
        val g = rig(allowedAtStart = false)
        delay(400)
        g.radio.pushProxy(proxy("msh/EF/2/e/forest-chat/!1234abcd"))
        delay(400)
        assertEquals(0, g.broker.connections); assertEquals(UplinkStatus.Off(OffReason.SETTING_OFF), g.uplink.status.value)
        g.allowed.value = true
        assertTrue(until { g.uplink.status.value == UplinkStatus.Connected })
        g.radio.pushProxy(proxy("msh/EF/2/e/forest-chat/!1234abcd"))
        assertTrue(until { g.broker.published.size == 1 })
        g.allowed.value = false // turning it off closes the connection
        assertTrue(until { g.uplink.status.value == UplinkStatus.Off(OffReason.SETTING_OFF) })
        g.radio.pushProxy(proxy("msh/EF/2/e/forest-chat/!1234abcd"))
        delay(400)
        assertEquals(1, g.broker.published.size)
    }

    @Test fun radioOnWifiMeansNoConnection() = runBlocking {
        val g = rig(efNode(wifi = true))
        delay(600)
        assertEquals(UplinkStatus.Off(OffReason.RADIO_ON_WIFI), g.uplink.status.value)
        assertEquals(0, g.broker.connections)
    }

    @Test fun otherBrokerNeverContacted() = runBlocking {
        val b = keep(FakeBroker())
        val r = keep(FakeRadio(efNode(efMqtt.toBuilder().setAddress("mqtt.meshtastic.org").build())))
        val s = RadioSession({ TcpTransport("127.0.0.1", r.port) }, scope, configTimeoutMs = 5000).also { it.start() }
        assertNotNull(s.awaitReady(5000))
        var asked = 0
        val u = PhoneUplink(s, scope, MutableStateFlow(true), { _, _, _, _ -> asked++; throw IllegalStateException("must not connect") })
        u.start(); delay(500)
        assertEquals(UplinkStatus.Off(OffReason.NOT_EF_BROKER), u.status.value); assertEquals(0, asked); assertEquals(0, b.connections)
    }

    @Test fun downlinkGoesToTheRadioWithHopLimitZero() = runBlocking {
        val g = rig(efNode(downlink = true))
        assertTrue(until { g.broker.subscriptions.size == 1 })
        assertEquals(listOf("msh/EF/2/e/MediumFast/+"), g.broker.subscriptions.toList())
        val env = ServiceEnvelope.newBuilder().setChannelId("MediumFast").setGatewayId("!0badbeef")
            .setPacket(MeshProtos.MeshPacket.newBuilder().setFrom(0x0badbeef).setHopLimit(3).setId(7)).build()
        g.broker.push("msh/EF/2/e/MediumFast/!0badbeef", env.toByteArray())
        g.broker.push("msh/EF/2/e/MediumFast/!0badbeef", ByteArray(0)) // empty: dropped
        assertTrue(until { g.radio.proxyIn.isNotEmpty() })
        delay(300)
        val m = g.radio.proxyIn.single()
        assertEquals("msh/EF/2/e/MediumFast/!0badbeef", m.topic)
        assertEquals(0, ServiceEnvelope.parseFrom(m.data).packet.hopLimit)
        assertEquals(1, g.uplink.stats.value.droppedDownlink)
    }

    @Test fun reconnectsWithBackoffAfterTheBrokerDrops() = runBlocking {
        val g = rig()
        assertTrue(until { g.uplink.status.value == UplinkStatus.Connected })
        g.broker.dropAll()
        assertTrue(until { g.uplink.status.value is UplinkStatus.Waiting })
        assertTrue(until { g.broker.connections == 2 && g.uplink.status.value == UplinkStatus.Connected })
        g.radio.pushProxy(proxy("msh/EF/2/e/forest-chat/!1234abcd"))
        assertTrue(until { g.broker.published.size == 1 })
        assertEquals(2, g.uplink.stats.value.connects)
    }

    @Test fun offlineQueueIsCappedAndAged() = runBlocking {
        // No broker listening: the uplink keeps trying (backoff) and keeps at most maxQueue messages.
        val dead = FakeBroker().also { it.close() }
        var now = 1_000_000L
        val g = rig(broker = dead, maxQueue = 5, maxAgeMs = 10_000, clock = { now })
        assertTrue(until { g.uplink.status.value is UplinkStatus.Waiting })
        repeat(12) { g.radio.pushProxy(proxy("msh/EF/2/e/forest-chat/!1234abcd", id = it)) }
        assertTrue(until { g.uplink.stats.value.fromRadio == 12 })
        assertEquals("12 in, 5 kept: 7 dropped", 7, g.uplink.stats.value.droppedOffline)
        now += 11_000 // the 5 kept are now too old: the next message pushes them out
        g.radio.pushProxy(proxy("msh/EF/2/e/forest-chat/!1234abcd", id = 99))
        assertTrue(until { g.uplink.stats.value.droppedOffline == 12 })
    }

    @Test fun queuedMessagesGoOutOnceConnected() = runBlocking {
        // Start against a closed port, then a broker appears on another port the endpoint now points at.
        val port = FakeBroker().let { val p = it.port; it.close(); p }
        val r = keep(FakeRadio(efNode()))
        val s = RadioSession({ TcpTransport("127.0.0.1", r.port) }, scope, configTimeoutMs = 5000).also { it.start() }
        assertNotNull(s.awaitReady(5000))
        val u = PhoneUplink(s, scope, MutableStateFlow(true), MiniMqttConnector(), endpointFor = { MqttEndpoint("127.0.0.1", port, false) },
            login = { "efgw" to "x" }, minBackoffMs = 100, maxBackoffMs = 200)
        u.start()
        assertTrue(until { u.status.value is UplinkStatus.Waiting })
        repeat(3) { r.pushProxy(proxy("msh/EF/2/e/forest-chat/!1234abcd", id = it)) }
        assertTrue(until { u.stats.value.fromRadio == 3 })
        val later = keep(FakeBroker(port)) // the broker comes back
        assertTrue(until { later.published.size == 3 })
        assertEquals(listOf(0, 1, 2), later.published.map { ServiceEnvelope.parseFrom(it.payload).packet.id })
    }

    // ---------------------------------------------------------------- M4/M5/L8: what may go out, decided from the radio's channels

    @Test fun privatePrimaryIsNeverUplinked() {
        val s = efNode().let { it.copy(channels = listOf(ch(0, 1, "Family", bytes(32, 9), 0, uplink = true)) + it.channels.drop(1)) }
        val run = PhoneUplink.decide(true, true, s) as UplinkPlan.Run
        assertFalse("Family" in run.uplinkChannels)
        assertFalse(PhoneUplink.mayPublish("msh/EF/2/e/Family/!1234abcd", run))
    }

    @Test fun onlyEfPublicChannelsByNameAndKey() {
        // A public-looking key under another name, the EF name with another key, and a channel named PKI: none goes out.
        val s = efNode().let { it.copy(channels = it.channels.take(3) + listOf(ch(3, 2, "Weather", b64("Ww=="), 0, uplink = true),
            ch(4, 2, "PKI", byteArrayOf(1), 0, uplink = true), ch(5, 2, "camp", byteArrayOf(1), 0, uplink = true))) }
        val run = PhoneUplink.decide(true, true, s) as UplinkPlan.Run
        assertEquals(setOf("MediumFast", "forest-chat", "Weather"), run.uplinkChannels)
        assertFalse(PhoneUplink.mayPublish("msh/EF/2/e/PKI/!1234abcd", env("msh/EF/2/e/PKI/!1234abcd", hash = PhoneUplink.channelHash("PKI", byteArrayOf(1))), run))
        val fake = efNode().let { it.copy(channels = it.channels.take(2) + ch(2, 2, "forest-chat", bytes(32, 3), 19, uplink = true)) }
        assertFalse("forest-chat by name only", "forest-chat" in (PhoneUplink.decide(true, true, fake) as UplinkPlan.Run).uplinkChannels)
        // A public channel sharing its topic name with a private one is ambiguous: not carried.
        val clash = efNode().let { it.copy(channels = it.channels + ch(3, 2, "forest-chat", bytes(32, 4), 0)) }
        assertFalse("forest-chat" in (PhoneUplink.decide(true, true, clash) as UplinkPlan.Run).uplinkChannels)
    }

    @Test fun channelHashMatchesFirmware() {
        assertEquals(8, PhoneUplink.channelHash("LongFast", byteArrayOf(1)))
        assertEquals(31, PhoneUplink.channelHash("MediumFast", byteArrayOf(1)))
    }

    @Test fun envelopeMustMatchTheTopic() {
        val run = PhoneUplink.decide(true, true, efNode()) as UplinkPlan.Run
        val t = "msh/EF/2/e/forest-chat/!1234abcd"
        assertTrue(PhoneUplink.mayPublish(t, env(t), run))
        assertFalse("channel_id differs", PhoneUplink.mayPublish(t, env(t, channelId = "Owls"), run))
        assertFalse("squad's hash under forest-chat's topic", PhoneUplink.mayPublish(t, env(t, hash = PhoneUplink.channelHash("Owls", squadKey)), run))
        assertFalse("a PKI DM", PhoneUplink.mayPublish(t, env(t, pki = true), run))
        assertFalse("decoded (readable) packet", PhoneUplink.mayPublish(t, env(t, decoded = true), run))
        assertFalse("not an envelope", PhoneUplink.mayPublish(t, byteArrayOf(1, 2, 3), run))
        assertFalse("gateway differs", PhoneUplink.mayPublish(t, env("msh/EF/2/e/forest-chat/!99999999"), run))
    }

    @Test fun encryptionOffMeansNothingCarried() {
        assertEquals(UplinkPlan.Off(OffReason.RADIO_NOT_ENCRYPTED), PhoneUplink.decide(true, true, efNode(efMqtt.toBuilder().setEncryptionEnabled(false).build())))
    }

    @Test fun mapReportTextVariantIsPublishedAsGiven() = runBlocking {
        val g = rig(efNode(efMqtt.toBuilder().setMapReportingEnabled(true).build()))
        assertTrue(until { g.uplink.status.value == UplinkStatus.Connected })
        g.radio.pushProxy(proxy("msh/EF/2/map/", text = "{\"json\":1}", retained = true)) // the text variant (IOS once missed it)
        assertTrue(until { g.broker.published.size == 1 })
        val p = g.broker.published.single()
        assertEquals("{\"json\":1}", String(p.payload)); assertTrue(p.retained)
    }

    @Test fun downlinkOnlyForSubscribedTopics() = runBlocking {
        val g = rig() // EF profile: no subscriptions, so nothing from the broker may reach the radio
        assertTrue(until { g.uplink.status.value == UplinkStatus.Connected })
        val e = ServiceEnvelope.newBuilder().setChannelId("MediumFast").setGatewayId("!0badbeef")
            .setPacket(MeshProtos.MeshPacket.newBuilder().setFrom(0x0badbeef).setId(7)).build()
        g.broker.push("msh/EF/2/e/MediumFast/!0badbeef", e.toByteArray())
        assertTrue(until { g.uplink.stats.value.droppedDownlink == 1 })
        delay(200)
        assertTrue(g.radio.proxyIn.isEmpty())
    }

    @Test fun stalledBrokerIsLeftAndReconnected() = runBlocking {
        // A broker that CONNACKs and then never reads or answers: the link's watchdog ends it, the uplink tries again.
        val server = java.net.ServerSocket().apply { receiveBufferSize = 4096; bind(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0)) }
        keep(server)
        val accepted = java.util.concurrent.atomic.AtomicInteger()
        kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) {
                val c = try { server.accept() } catch (_: Exception) { break }
                accepted.incrementAndGet(); closers += c
                kotlin.concurrent.thread(isDaemon = true) { try { Mqtt.readPacket(c.getInputStream()); c.getOutputStream().write(Mqtt.packet(Mqtt.CONNACK shl 4, byteArrayOf(0, 0))) } catch (_: Exception) {} }
            }
        }
        val r = keep(FakeRadio(efNode()))
        val s = RadioSession({ TcpTransport("127.0.0.1", r.port) }, scope, configTimeoutMs = 5000).also { it.start() }
        assertNotNull(s.awaitReady(5000))
        val u = PhoneUplink(s, scope, MutableStateFlow(true), MiniMqttConnector(keepAliveSec = 1, writeTimeoutMs = 1000),
            endpointFor = { MqttEndpoint("127.0.0.1", server.localPort, false) }, login = { "efgw" to "x" }, minBackoffMs = 100, maxBackoffMs = 200)
        u.start()
        assertTrue(until { u.status.value == UplinkStatus.Connected })
        assertTrue("left the stalled broker and connected again", until(6000) { accepted.get() >= 2 })
    }

    @Test fun clientIdsAreRandom() {
        val a = Mqtt.randomClientId(); val b = Mqtt.randomClientId()
        assertTrue(a != b && a.length == 19)
    }
}
