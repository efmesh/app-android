// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.radio.Delivery
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.TcpTransport
import com.efmesh.core.radio.WriteRefused
import com.efmesh.core.radio.sectionName
import com.efmesh.core.rules.EfMqtt
import com.efmesh.core.radio.truncate
import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.Profile
import com.efmesh.core.rules.Squad
import com.efmesh.core.rules.SquadRules
import com.efmesh.core.rules.Writes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.meshtastic.proto.AdminProtos.AdminMessage
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig

/** RadioSession over real TCP + framing against [FakeRadio]; plus profile.test.js's fake-node flows. */
class RadioSessionTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val radios = mutableListOf<FakeRadio>()
    @After fun tearDown() { scope.cancel(); radios.forEach { it.close() } }

    private fun radio(r: FakeRadio = FakeRadio()) = r.also { radios += it }
    private suspend fun session(r: FakeRadio, ackTimeoutMs: Long = 120_000, renameRetryMs: Long = 65_000, adminAckTimeoutMs: Long = 3_000,
                                textGapMs: Long = 30, positionGapMs: Long = 30, textFallbackMs: Long = 300, positionFallbackMs: Long = 300,
                                textRetryMs: Long = 60, positionRetryMs: Long = 60): RadioSession {
        val s = RadioSession({ TcpTransport("127.0.0.1", r.port) }, scope, configTimeoutMs = 5000, ackTimeoutMs = ackTimeoutMs, maxBackoffMs = 300, renameRetryMs = renameRetryMs,
            adminAckTimeoutMs = adminAckTimeoutMs, textGapMs = textGapMs, positionGapMs = positionGapMs, textFallbackMs = textFallbackMs,
            positionFallbackMs = positionFallbackMs, textRetryMs = textRetryMs, positionRetryMs = positionRetryMs)
        s.start()
        assertNotNull("ready", s.awaitReady(5000))
        return s
    }
    private val problems = { s: RadioSession -> Checker.check(s.state.value.snapshot).filter { it.sev.js != "info" }.map { it.id } }
    private suspend fun reread(s: RadioSession) { s.reread(); withTimeout(8000) { s.link.first { it == Link.Ready } } } // a fresh link (PARITY-REVIEW B5)

    @Test fun handshakeBuildsSnapshot() = runBlocking {
        val r = radio(); val s = session(r)
        val st = s.state.value
        assertEquals(NODE, st.myNodeNum); assertEquals("2.8.3.65961e2", st.snapshot.firmwareVersion)
        assertEquals("Test Node", st.owner?.longName); assertEquals(8, st.snapshot.channels.size)
        assertTrue("Friend" in st.nodes.values.map { it.name })
        assertTrue(problems(s).containsAll(listOf("preset", "telemetry")))
        s.close()
    }

    @Test fun oneClickEfSetupThenCleanCheck() = runBlocking {
        val r = radio(); val s = session(r)
        val key = SquadRules.generateKey()
        val plan = Profile.planEfSetup(s.state.value.snapshot, Squad("Owls", key), sharing = true)
        s.applyWrites(plan.writes)
        withTimeout(3000) { while (r.commits < 1) delay(20) }
        assertEquals(0, r.rejectedForPasskey)
        reread(s)
        assertEquals(listOf("fw-behind"), problems(s))
        val after = s.state.value.snapshot
        assertEquals(listOf("", "Owls", "forest-chat", "Weather"), after.liveChannels.map { it.settings.name })
        assertArrayEquals(key, after.channel(1)!!.settings.psk.toByteArray())
        assertEquals(32, after.channel(1)!!.settings.moduleSettings.positionPrecision)
        assertEquals(19, after.channel(2)!!.settings.moduleSettings.positionPrecision)
        assertFalse(after.channel(1)!!.settings.uplinkEnabled)
        assertTrue(after.lora.configOkToMqtt); assertTrue(after.telemetry.deviceTelemetryEnabled); assertTrue(after.neighborInfo.enabled)
        assertFalse(after.externalNotification.enabled); assertEquals(1, after.display.unitsValue); assertEquals(3, after.lora.hopLimit)
        s.close()
    }

    @Test fun sampleSquadReplacedOtherKept() = runBlocking {
        val r = radio(FakeRadio(freshNode(listOf(ch(0, 1, "", byteArrayOf(1), 32), ch(1, 2, "chgme-squad", b64(SquadRules.PLACEHOLDER_KEY_B64), 32),
            ch(2, 2, "forest-chat", b64(SquadRules.FOREST_CHAT_KEY_B64), 32), ch(3, 2, "Weather", b64("Ww=="), 32), ch(4, 2, "Family", bytes(32, 7), 32, uplink = true)))))
        val s = session(r)
        val plan = Profile.planEfSetup(s.state.value.snapshot, Squad("Owls", SquadRules.generateKey()))
        assertEquals(listOf("Family"), plan.kept); assertTrue(plan.dropped.any { it.startsWith("chgme-squad") })
        s.applyWrites(plan.writes); withTimeout(3000) { while (r.commits < 1) delay(20) }; reread(s)
        val after = s.state.value.snapshot
        assertEquals(listOf("", "Owls", "forest-chat", "Weather", "Family"), after.liveChannels.map { it.settings.name })
        assertEquals(listOf(0, 32, 19, 0, 32), after.liveChannels.map { it.settings.moduleSettings.positionPrecision })
        assertEquals(emptyList<String>(), Checker.check(after).filter { it.sev.js == "red" }.map { it.id })
        s.close()
    }

    @Test fun mqttProxyHintFixOnNrf52() = runBlocking {
        val r = radio(FakeRadio(freshNode(hwModel = 128, hasWifi = false, mqtt = ModuleConfig.MQTTConfig.newBuilder().setEnabled(true).setAddress("mqtt.efmesh.com").build())))
        val s = session(r)
        val hint = Checker.check(s.state.value.snapshot).first { it.id == "mqtt-proxy" }
        s.applyWrites(Writes.planWrites(s.state.value.snapshot, listOf(hint.fix))); withTimeout(3000) { while (r.commits < 1) delay(20) }; reread(s)
        assertTrue(s.state.value.snapshot.mqtt.proxyToClientEnabled); assertEquals("mqtt.efmesh.com", s.state.value.snapshot.mqtt.address)
        s.close()
    }

    @Test fun textDeliveryStates() = runBlocking {
        val r = radio(); val s = session(r, ackTimeoutMs = 400)
        val m = s.sendText("hi squad", channel = 1)
        // "sending…" until the radio takes it (its QueueStatus can already have come by the time sendText returns).
        assertTrue("${m.delivery}", m.delivery == Delivery.SENDING || m.delivery == Delivery.SENT)
        withTimeout(3000) { s.messages.first { l -> l.any { it.packetId == m.packetId && it.delivery == Delivery.HEARD } } }
        assertEquals(Triple(-1, 1, "hi squad"), r.texts.single())
        r.ackWith = MeshProtos.Routing.Error.MAX_RETRANSMIT
        val m2 = s.sendText("anyone?")
        withTimeout(3000) { s.messages.first { l -> l.any { it.packetId == m2.packetId && it.delivery == Delivery.NOT_REPEATED } } }
        r.ackWith = null
        val m3 = s.sendText("quiet")
        withTimeout(3000) { s.messages.first { l -> l.any { it.packetId == m3.packetId && it.delivery == Delivery.NOT_REPEATED && it.failReason == null } } }
        s.close()
    }

    @Test fun setOwnerUsesPasskey() = runBlocking {
        val r = radio(); val s = session(r)
        s.setOwner("Sunny Owl", "SOWL")
        withTimeout(3000) { while (r.owner.longName != "Sunny Owl") delay(20) }
        assertEquals("SOWL", r.owner.shortName); assertEquals(0, r.rejectedForPasskey); assertEquals("Sunny Owl", s.state.value.owner?.longName)
        s.close()
    }

    @Test fun positionsRespectChannelPrecision() = runBlocking {
        val r = radio(FakeRadio(freshNode(listOf(ch(0, 1, "", byteArrayOf(1)), ch(1, 2, "Owls", bytes(32, 3), 32), ch(2, 2, "forest-chat", b64(SquadRules.FOREST_CHAT_KEY_B64), 19)))))
        val s = session(r)
        assertFalse("position off on channel 0", s.sharePosition(0, 42.5, -86.3))
        assertTrue(s.sharePosition(1, 42.5123456, -86.3123456)); assertTrue(s.sharePosition(2, 42.5123456, -86.3123456))
        s.sendPhonePosition(42.5123456, -86.3123456)
        withTimeout(3000) { while (r.positions.size < 3) delay(20) }
        val (p1, pos1) = r.positions[0]; val (_, pos2) = r.positions[1]; val (p3, pos3) = r.positions[2]
        assertEquals(-1, p1.to); assertEquals(425123456, pos1.latitudeI)
        assertEquals(truncate(425123456, 19), pos2.latitudeI); assertTrue(pos2.latitudeI != 425123456); assertEquals(19, pos2.precisionBits)
        assertEquals(NODE, p3.to); assertEquals(425123456, pos3.latitudeI)
        s.close()
    }

    @Test fun reconnectsAfterDrop() = runBlocking {
        val r = radio(); val s = session(r)
        r.dropClient()
        // The link can pass Lost -> Connecting -> Ready faster than a StateFlow collector sees it: wait on the server side.
        withTimeout(8000) { while (r.connections < 2) delay(20) }
        withTimeout(8000) { s.link.first { it == Link.Ready } }
        assertTrue(r.connections >= 2)
        s.close()
        assertEquals(Link.Closed, s.link.value)
    }

    @Test fun truncateMatchesFirmware() {
        assertEquals(425123456, truncate(425123456, 32))
        val t = truncate(425123456, 19); val cell = 1 shl 13
        assertEquals(0, (t - (1 shl 12)) % cell); assertTrue(kotlin.math.abs(t - 425123456) <= cell)
        assertEquals(truncate(-863123456, 19) and (-1 shl 13), (-863123456) and (-1 shl 13))
    }

    /** PROTOCOL addendum 1: every MeshPacket we send carries hop_limit 3 (texts, DMs, positions, admin). */
    @Test fun everyPacketHasHopLimit3() = runBlocking {
        val r = radio(); val s = session(r)
        s.sendText("hi", channel = 0); s.sendText("dm", to = 0x22)
        s.sendPhonePosition(42.5, -86.3)
        s.setOwner("Sunny Owl", "SO")
        withTimeout(5000) { while (r.received.count { it.hasPacket() } < 5) delay(20) }
        val pkts = r.received.filter { it.hasPacket() }.map { it.packet }
        assertTrue(pkts.size >= 5)
        pkts.forEach { assertEquals("hop_limit on port ${it.decoded.portnum}", RadioSession.HOP_LIMIT, it.hopLimit) }
    }

    /** PROTOCOL addendum 2: after a rename and a reconnect, exactly ONE heartbeat with nonce 1; none otherwise. */
    @Test fun renameSendsOneNodeInfoNudgeAfterReconnect() = runBlocking {
        val r = radio(); val s = session(r)
        fun nudges() = r.received.count { it.hasHeartbeat() && it.heartbeat.nonce == 1 }
        s.sendText("no rename yet"); reread(s)
        assertEquals("no nudge without a rename", 0, nudges())
        s.setOwner("Sunny Owl", "SO")
        delay(300)
        assertEquals("not before the reconnect", 0, nudges())
        r.dropClient() // the radio restarts after set_owner
        withTimeout(10_000) { while (nudges() == 0) delay(20) }
        reread(s); r.dropClient(); withTimeout(10_000) { s.link.first { it == Link.Ready } }; delay(300)
        assertEquals("exactly one nudge", 1, nudges())
    }

    /** The firmware drops a nonce-1 within 60 s of its last NodeInfo: ONE retry after renameRetryMs, then never again. */
    @Test fun renameAnnounceRetriesExactlyOnce() = runBlocking {
        val r = radio(); val s = session(r, renameRetryMs = 600)
        fun nudges() = r.received.count { it.hasHeartbeat() && it.heartbeat.nonce == 1 }
        s.setOwner("Sunny Owl", "SO"); delay(200)
        r.dropClient()
        withTimeout(10_000) { while (nudges() == 0) delay(20) }
        assertEquals("first announce", 1, nudges())
        withTimeout(5_000) { while (nudges() < 2) delay(20) }
        delay(2_000)
        assertEquals("exactly one retry, none after", 2, nudges())
        reread(s); delay(1_000)
        assertEquals("a re-read sends nothing", 2, nudges())
        s.close()
    }

    /** A newer rename cancels the pending retry of the older one. */
    @Test fun newerRenameCancelsPendingRetry() = runBlocking {
        val r = radio(); val s = session(r, renameRetryMs = 800)
        fun nudges() = r.received.count { it.hasHeartbeat() && it.heartbeat.nonce == 1 }
        s.setOwner("Sunny Owl", "SO"); delay(200)
        r.dropClient()
        withTimeout(10_000) { while (nudges() == 0) delay(20) }
        withTimeout(5_000) { s.link.first { it == Link.Ready } }
        s.setOwner("Misty Fox", "MF") // before the retry is due, and no reconnect yet
        delay(1_500)
        assertEquals("the old retry was cancelled; the new name waits for its restart", 1, nudges())
        s.close()
    }

    /** First run: EF settings + squad + name in one begin/commit, so the radio restarts once. */
    @Test fun setupWithNameRestartsOnce() = runBlocking {
        val r = radio(); val s = session(r)
        val plan = Profile.planEfSetup(s.state.value.snapshot, Squad("Owls", SquadRules.generateKey()), sharing = true)
        s.applySetup(plan.writes, "Sunny Owl", "SOWL")
        withTimeout(3000) { while (r.commits < 1) delay(20) }
        delay(200)
        assertEquals("one restart", 1, r.restarts); assertEquals(1, r.commits); assertEquals(0, r.rejectedForPasskey)
        assertEquals("Sunny Owl", r.owner.longName); assertEquals("SOWL", r.owner.shortName)
        val admins = r.received.filter { it.hasPacket() && it.packet.decoded.portnum == org.meshtastic.proto.Portnums.PortNum.ADMIN_APP }
            .map { org.meshtastic.proto.AdminProtos.AdminMessage.parseFrom(it.packet.decoded.payload) }.filter { !it.hasGetOwnerRequest() }
        assertTrue("begin first", admins.first().hasBeginEditSettings()); assertTrue("commit last", admins.last().hasCommitEditSettings())
        assertEquals("set_owner inside the transaction", 1, admins.count { it.hasSetOwner() })
        assertTrue(admins.indexOfFirst { it.hasSetOwner() } < admins.size - 1)
        assertEquals("Sunny Owl", s.state.value.owner?.longName)
        reread(s); assertEquals(listOf("fw-behind"), problems(s))
        s.close()
    }

    @Test fun setupWithoutNameOrWithoutWrites() = runBlocking {
        val r = radio(); val s = session(r)
        s.applySetup(emptyList(), "Sunny Owl", "SO")
        withTimeout(3000) { while (r.owner.longName != "Sunny Owl") delay(20) }
        assertEquals(0, r.commits); assertEquals(1, r.restarts)
        s.applySetup(Profile.planEfSetup(s.state.value.snapshot, null, sharing = true).writes, null, null)
        withTimeout(3000) { while (r.commits < 1) delay(20) }
        assertEquals(2, r.restarts)
        s.close()
    }

    // ---------------------------------------------------------------- admin answers (APPS-RESULTS bug 3)

    private suspend fun refusal(block: suspend () -> Unit): WriteRefused {
        try { block() } catch (e: WriteRefused) { return e }
        fail("expected the write to be reported as not saved"); throw AssertionError()
    }

    private fun mqttWrite(password: String): AdminMessage = AdminMessage.newBuilder().setSetModuleConfig(ModuleConfig.newBuilder().setMqtt(
        ModuleConfig.MQTTConfig.newBuilder().setEnabled(true).setAddress(EfMqtt.ADDRESS).setUsername(EfMqtt.USERNAME).setPassword(password).setRoot(EfMqtt.ROOT))).build()

    /** The bug-1 write: a 38-byte MQTT password. The radio refuses the whole write; the app must say so, not "saved". */
    @Test fun refusedMqttWriteIsReportedNotSaved() = runBlocking {
        val r = radio(); val s = session(r)
        val before = s.state.value.snapshot.mqtt
        val e = refusal { s.applyWrites(listOf(mqttWrite("EF-TEST-PLACEHOLDER-NOT-THE-REAL-LOGIN"))) }
        assertEquals(listOf("the Forest gateway (MQTT) settings"), e.sections)
        assertTrue(e.message!!, e.message!!.startsWith("Your radio didn't take the Forest gateway (MQTT) settings, so that wasn't saved."))
        assertFalse("no protobuf words in the sentence", Regex("ROUTING|NO_RESPONSE|Exception|null").containsMatchIn(e.message!!))
        assertEquals(1, r.refusedWrites.size); assertEquals(1, r.commits) // the transaction is still closed
        assertEquals("local copy keeps what the radio has", before, s.state.value.snapshot.mqtt)
        // The 16-byte placeholder is taken.
        s.applyWrites(listOf(mqttWrite(EfMqtt.TEST_PLACEHOLDER)))
        assertEquals(EfMqtt.TEST_PLACEHOLDER, s.state.value.snapshot.mqtt.password)
        s.close()
    }

    /** First run with one section refused: the rest and the name are saved in the one commit; the save is reported failed, naming it. */
    @Test fun setupWithOneRefusedSectionFailsButKeepsTheRest() = runBlocking {
        val r = radio(); val s = session(r)
        r.refuse = { if (it.hasSetModuleConfig() && it.setModuleConfig.hasMqtt()) MeshProtos.Routing.Error.BAD_REQUEST else null }
        val plan = Profile.planEfSetup(s.state.value.snapshot, Squad("Owls", SquadRules.generateKey()), sharing = true)
        val e = refusal { s.applySetup(plan.writes, "Sunny Owl", "SOWL") }
        assertEquals(listOf("the Forest gateway (MQTT) settings"), e.sections)
        assertTrue(e.message!!, e.message!!.contains("Everything else was."))
        withTimeout(3000) { while (r.commits < 1) delay(20) }
        assertEquals(1, r.restarts); assertEquals("Sunny Owl", r.owner.longName)
        assertEquals("the name was saved, so it is announced", "Sunny Owl", s.state.value.owner?.longName)
        reread(s)
        assertFalse("MQTT not on the radio", s.state.value.snapshot.mqtt.address == EfMqtt.ADDRESS)
        assertEquals("the rest is", 32, s.state.value.snapshot.channel(1)!!.settings.moduleSettings.positionPrecision)
        s.close()
    }

    @Test fun everyWriteIsAnsweredBeforeTheCommit() = runBlocking {
        val r = radio(); val s = session(r)
        val plan = Profile.planEfSetup(s.state.value.snapshot, Squad("Owls", SquadRules.generateKey()), sharing = true)
        s.applySetup(plan.writes, "Sunny Owl", "SOWL") // no throw: every write acked NONE
        val pkts = r.received.filter { it.hasPacket() && it.packet.decoded.portnum == org.meshtastic.proto.Portnums.PortNum.ADMIN_APP }.map { it.packet }
        assertTrue("every admin packet asks for an ack", pkts.all { it.wantAck })
        assertEquals(0, r.refusedWrites.size)
        s.close()
    }

    @Test fun silentRadioIsNotSaved() = runBlocking {
        val r = radio(); val s = session(r, adminAckTimeoutMs = 400)
        r.ackAdmin = false
        val c = s.state.value.snapshot.channel(0)!!
        val e = refusal { s.setChannel(c.toBuilder().setSettings(c.settings.toBuilder().setModuleSettings(c.settings.moduleSettings.toBuilder().setPositionPrecision(19))).build()) }
        assertEquals("Your radio didn't confirm the save. Check it's still connected and try again.", e.message)
        s.close()
    }

    @Test fun refusedLoneChannelAndNameFail() = runBlocking {
        val r = radio(); val s = session(r)
        r.refuse = { if (it.hasGetOwnerRequest()) null else MeshProtos.Routing.Error.NOT_AUTHORIZED }
        val c = ch(1, 2, "Owls", bytes(32, 3), 32)
        assertEquals(listOf("the Owls chat"), refusal { s.setChannel(c) }.sections)
        assertEquals("Your radio didn't take the new name. Try again.", refusal { s.setOwner("Misty Fox", "MF") }.message)
        assertEquals("Test Node", s.state.value.owner?.longName)
        s.close()
    }

    @Test fun sectionNamesArePlainWords() {
        assertEquals("the Forest gateway (MQTT) settings", sectionName(mqttWrite("x")))
        assertEquals("the default chat", sectionName(AdminMessage.newBuilder().setSetChannel(ch(0, 1, "", byteArrayOf(1))).build()))
        assertEquals("your name", sectionName(AdminMessage.newBuilder().setSetOwner(MeshProtos.User.getDefaultInstance()).build()))
    }

    @Test fun mqttStringsFitTheRadio() {
        assertEquals("EF-TEST-NOT-REAL", EfMqtt.TEST_PLACEHOLDER)
        assertTrue(EfMqtt.utf8Bytes(EfMqtt.TEST_PLACEHOLDER) <= EfMqtt.MAX_PASSWORD_BYTES)
        assertTrue(EfMqtt.utf8Bytes(EfMqtt.ADDRESS) <= EfMqtt.MAX_ADDRESS_BYTES && EfMqtt.utf8Bytes(EfMqtt.USERNAME) <= EfMqtt.MAX_USERNAME_BYTES)
        assertTrue(EfMqtt.utf8Bytes(EfMqtt.ROOT) <= EfMqtt.MAX_ROOT_BYTES)
        assertTrue("efmesh-logins new_password(): 5 groups of 4", EfMqtt.fitsRadio("abcd-efgh-jkmn-pqrs-tuvw"))
        assertFalse(EfMqtt.fitsRadio("x".repeat(32))); assertFalse(EfMqtt.fitsRadio("é".repeat(16)))
        try { EfMqtt.releasePassword = "x".repeat(32); fail("a 32-byte release password is refused") } catch (_: IllegalArgumentException) {}
        assertTrue(EfMqtt.isTestBuild)
        EfMqtt.releasePassword = "abcd-efgh-jkmn-pqrs-tuvw"; assertEquals("abcd-efgh-jkmn-pqrs-tuvw", EfMqtt.password)
        EfMqtt.releasePassword = null; assertTrue(EfMqtt.isTestBuild)
    }

    // ---------------------------------------------------------------- the radio's phone limits (APPS-RESULTS notes)

    /** Two quick Sends: both go out, spaced for the radio, none refused (without pacing the second is RATE_LIMIT_EXCEEDED). */
    @Test fun quickTextsAreSpacedNotRefused() = runBlocking {
        val r = radio(); r.textLimitMs = 250
        val s = session(r, textGapMs = 300)
        val ms = listOf("one", "two", "three").map { t -> scope.async { s.sendText(t, channel = 0) }.also { delay(20) } }.map { it.await() }
        withTimeout(5000) { s.messages.first { l -> ms.all { m -> l.any { it.packetId == m.packetId && it.delivery == Delivery.HEARD } } } }
        assertEquals(listOf("one", "two", "three"), r.texts.map { it.third })
        assertEquals(0, r.rateLimited)
        r.textTimes.zipWithNext { a, b -> assertTrue("gap ${b - a} ms", b - a >= 250) }
        s.close()
    }

    private fun textPackets(r: FakeRadio, text: String) =
        r.received.filter { it.hasPacket() && it.packet.decoded.portnum == org.meshtastic.proto.Portnums.PortNum.TEXT_MESSAGE_APP && it.packet.decoded.payload.toStringUtf8() == text }.map { it.packet }

    /**
     * Bug 4: the radio counts its limit from when it PROCESSES a text, up to ~0.4 s after the hand-over. The first text
     * is processed 300 ms late here; spacing from the hand-over (450 ms) would put the second 150 ms after it at the radio
     * (refused). Spaced from the radio's own answer (its QueueStatus for that packet) it lands >= 450 ms after.
     */
    @Test fun textsArePacedFromTheRadiosAnswerNotTheHandover() = runBlocking {
        val r = radio(); r.textLimitMs = 400; r.textDelays += 300L
        val s = session(r, textGapMs = 450, textFallbackMs = 3000, textRetryMs = 5000)
        val ms = listOf("one", "two").map { t -> scope.async { s.sendText(t, channel = 0) }.also { delay(20) } }.map { it.await() }
        withTimeout(5000) { s.messages.first { l -> ms.all { m -> l.any { it.text == m.text && it.delivery == Delivery.HEARD } } } }
        assertEquals(0, r.rateLimited)
        assertEquals(listOf("one", "two"), r.texts.map { it.third })
        r.textTimes.zipWithNext { a, b -> assertTrue("radio-side gap ${b - a} ms", b - a >= 400) }
        s.close()
    }

    /** A radio that never answers (no QueueStatus, no ack): the next text goes [textFallbackMs] after the hand-over. */
    @Test fun withNoAnswerTheNextTextWaitsTheFallback() = runBlocking {
        val r = radio(); r.sendQueueStatus = false; r.ackWith = null
        val s = session(r, textGapMs = 30, textFallbackMs = 600)
        val ms = listOf("one", "two").map { t -> scope.async { s.sendText(t, channel = 0) }.also { delay(10) } }.map { it.await() }
        assertEquals(2, ms.size)
        withTimeout(3000) { while (r.textTimes.size < 2) delay(10) }
        val gap = r.textTimes[1] - r.textTimes[0]
        assertTrue("gap $gap ms", gap in 550..1500)
        s.close()
    }

    /** Refused with RATE_LIMIT_EXCEEDED (nothing went on air): sent once more after [textRetryMs], same text, new packet id. */
    @Test fun aRefusedTextIsResentOnceWithANewId() = runBlocking {
        val r = radio(); r.textLimitMs = 1000
        val s = session(r, textGapMs = 30, textFallbackMs = 100, textRetryMs = 1200)
        s.sendText("one", channel = 0); val m2 = s.sendText("two", channel = 0)
        withTimeout(5000) { s.messages.first { l -> l.any { it.text == "two" && it.delivery == Delivery.HEARD } } }
        assertEquals(1, r.rateLimited)
        assertEquals(listOf("one", "two"), r.texts.map { it.third })
        val sent = textPackets(r, "two")
        assertEquals(2, sent.size)
        assertEquals(m2.packetId, sent[0].id); assertTrue(sent[1].id != m2.packetId)
        assertEquals(sent[0].to, sent[1].to); assertEquals(sent[0].channel, sent[1].channel); assertEquals(sent[0].decoded, sent[1].decoded)
        val shown = s.messages.value.filter { it.mine && it.text == "two" }
        assertEquals("one bubble, not two", 1, shown.size); assertEquals(sent[1].id, shown[0].packetId)
        s.close()
    }

    /** Refused again: "not sent" (RATE_LIMIT_EXCEEDED; a broadcast), and no third try. */
    @Test fun aTextRefusedTwiceIsNotDeliveredAndNeverLoops() = runBlocking {
        val r = radio(); r.textLimitMs = 5000
        val s = session(r, textGapMs = 30, textFallbackMs = 100, textRetryMs = 300)
        s.sendText("one", channel = 0); s.sendText("two", channel = 0)
        withTimeout(5000) { s.messages.first { l -> l.any { it.text == "two" && it.delivery == Delivery.NOT_SENT && it.failReason == "the radio was busy; send it again" } } }
        delay(1200)
        assertEquals(2, r.rateLimited); assertEquals(2, textPackets(r, "two").size)
        assertEquals(listOf("one"), r.texts.map { it.third })
        assertEquals(1, s.messages.value.count { it.mine && it.text == "two" })
        s.close()
    }

    @Test fun positionsAreSpacedAndPhoneFixesCoalesce() = runBlocking {
        val r = radio(FakeRadio(freshNode(listOf(ch(0, 1, "", byteArrayOf(1)), ch(1, 2, "Owls", bytes(32, 3), 32), ch(2, 2, "forest-chat", b64(SquadRules.FOREST_CHAT_KEY_B64), 19)))))
        r.positionLimitMs = 350
        val s = session(r, positionGapMs = 400)
        assertTrue(s.sharePosition(1, 42.5, -86.3)); assertTrue(s.sharePosition(2, 42.5, -86.3))
        // Three phone fixes while the slot is taken: only the newest is handed over.
        val fixes = (1..3).map { i -> scope.async { s.sendPhonePosition(42.5 + i / 1000.0, -86.3) }.also { delay(30) } }.map { it.await() }
        assertEquals(listOf(false, false, true), fixes)
        withTimeout(3000) { while (r.positions.size < 3) delay(20) }
        assertEquals(3, r.positions.size); assertEquals(0, r.rateLimited)
        assertEquals(Math.round((42.5 + 3 / 1000.0) * 1e7).toInt(), r.positions[2].second.latitudeI)
        r.positionTimes.zipWithNext { a, b -> assertTrue("gap ${b - a} ms", b - a >= 350) }
        s.close()
    }
    private fun positionPackets(r: FakeRadio) =
        r.received.filter { it.hasPacket() && it.packet.decoded.portnum == org.meshtastic.proto.Portnums.PortNum.POSITION_APP }.map { it.packet }
    private fun squadRadio() = radio(FakeRadio(freshNode(listOf(ch(0, 1, "", byteArrayOf(1)), ch(1, 2, "Owls", bytes(32, 3), 32), ch(2, 2, "forest-chat", b64(SquadRules.FOREST_CHAT_KEY_B64), 19)))))

    /** Bug 4 for positions: paced from the radio's answer for the previous one, not the hand-over. */
    @Test fun positionsArePacedFromTheRadiosAnswer() = runBlocking {
        val r = squadRadio(); r.positionLimitMs = 400; r.positionDelays += 300L
        val s = session(r, positionGapMs = 450, positionFallbackMs = 3000, positionRetryMs = 5000)
        assertTrue(s.sharePosition(1, 42.5, -86.3)); assertTrue(s.sharePosition(2, 42.5, -86.3))
        withTimeout(3000) { while (r.positions.size < 2) delay(10) }
        assertEquals(0, r.rateLimited)
        r.positionTimes.zipWithNext { a, b -> assertTrue("radio-side gap ${b - a} ms", b - a >= 400) }
        s.close()
    }

    @Test fun aRefusedPositionIsResentOnceThenDropped() = runBlocking {
        val r = squadRadio(); r.positionLimitMs = 1000
        val s = session(r, positionGapMs = 30, positionFallbackMs = 100, positionRetryMs = 1200)
        assertTrue(s.sharePosition(1, 42.5, -86.3)); assertTrue(s.sharePosition(2, 42.5, -86.3))
        withTimeout(5000) { while (r.positions.size < 2) delay(10) }
        assertEquals(1, r.rateLimited)
        val sent = positionPackets(r)
        assertEquals(3, sent.size); assertEquals(sent[1].decoded, sent[2].decoded); assertEquals(2, sent[2].channel); assertTrue(sent[1].id != sent[2].id)
        // Refused twice: dropped, no third try.
        val r2 = squadRadio(); r2.positionLimitMs = 5000
        val s2 = session(r2, positionGapMs = 30, positionFallbackMs = 100, positionRetryMs = 300)
        assertTrue(s2.sharePosition(1, 42.5, -86.3)); assertTrue(s2.sharePosition(2, 42.5, -86.3))
        delay(1500)
        assertEquals(2, r2.rateLimited); assertEquals(3, positionPackets(r2).size); assertEquals(1, r2.positions.size)
        s.close(); s2.close()
    }
}
