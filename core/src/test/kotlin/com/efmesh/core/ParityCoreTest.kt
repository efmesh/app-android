// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.mqtt.PhoneUplink
import com.efmesh.core.mqtt.UplinkPlan
import com.efmesh.core.radio.Delivery
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.TcpTransport
import com.efmesh.core.radio.applying
import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.EfMqtt
import com.efmesh.core.rules.Profile
import com.efmesh.core.rules.Squad
import com.efmesh.core.rules.SquadRules
import com.efmesh.core.rules.TextLimits
import com.google.protobuf.ByteString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig
import org.meshtastic.proto.Portnums.PortNum

/** The Android items of docs/PARITY-REVIEW.md section 5 that live in :core (B3, B5, B11, B13, B14, B19, B23, B34, B35). */
class ParityCoreTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val radios = mutableListOf<FakeRadio>()
    @After fun tearDown() { scope.cancel(); radios.forEach { it.close() } }

    private fun radio(r: FakeRadio = FakeRadio()) = r.also { radios += it }
    private suspend fun session(r: FakeRadio, configTimeoutMs: Long = 5000): RadioSession {
        val s = RadioSession({ TcpTransport("127.0.0.1", r.port) }, scope, configTimeoutMs = configTimeoutMs, maxBackoffMs = 300, minBackoffMs = 100,
            adminAckTimeoutMs = 3000, textGapMs = 30, positionGapMs = 30, textFallbackMs = 300, positionFallbackMs = 300, textRetryMs = 60, positionRetryMs = 60)
        s.start()
        assertNotNull("ready", s.awaitReady(10_000))
        return s
    }
    private suspend fun until(ms: Long = 5000, cond: () -> Boolean) = withTimeoutOrNull(ms) { while (!cond()) delay(20); true } ?: false

    // ---------------------------------------------------------------- B11: two-stage download

    @Test fun downloadRunsInTwoStagesWithAHeartbeatBeforeEach() = runBlocking {
        val r = radio(); val s = session(r)
        assertEquals(listOf(1 to 69420, 1 to 69421), r.wantConfigLog.toList())
        val seq = r.received.toList()
        for (n in listOf(69420, 69421)) {
            val i = seq.indexOfFirst { it.hasWantConfigId() && it.wantConfigId == n }
            assertTrue("heartbeat right before $n", i > 0 && seq[i - 1].hasHeartbeat())
        }
        assertTrue("stage 2 brought the other nodes", "Friend" in s.state.value.nodes.values.map { it.name })
        assertEquals("stage 1 brought the settings", "2.8.3.65961e2", s.state.value.snapshot.firmwareVersion)
        assertEquals("Test Node", s.state.value.owner?.longName)
        s.close()
    }

    // ---------------------------------------------------------------- B5: never a second want_config on one link

    @Test fun rebootedReconnectsInsteadOfAskingAgain() = runBlocking {
        val r = radio(); val s = session(r)
        r.pushFrame(MeshProtos.FromRadio.newBuilder().setRebooted(true))
        assertTrue(until(8000) { r.connections >= 2 && s.link.value == Link.Ready })
        val byConnection = r.wantConfigLog.groupBy({ it.first }, { it.second })
        assertEquals(mapOf(1 to listOf(69420, 69421), 2 to listOf(69420, 69421)), byConnection)
        s.close()
    }

    @Test fun writesNeverAskForTheConfigAgainOnTheSameLink() = runBlocking {
        val r = radio(); val s = session(r)
        s.setChannel(ch(3, 2, "Weather", b64("Ww=="), 0)) // lone channel write: no restart
        assertEquals("the local copy follows the write", "Weather", s.state.value.snapshot.channel(3)?.settings?.name)
        s.applyWrites(Profile.planEfSetup(s.state.value.snapshot, null, true).writes) // a transaction (this fake doesn't restart)
        delay(2500)
        assertEquals(listOf(69420, 69421), r.wantConfigLog.filter { it.first == 1 }.map { it.second })
        assertEquals("the local copy follows the transaction", listOf("", "forest-chat", "Weather"), s.state.value.snapshot.liveChannels.map { it.settings.name })
        s.close()
    }

    @Test fun commitRestartReconnectsAndReadsTheNewSettings() = runBlocking {
        val r = radio().also { it.rebootOnCommit = true }; val s = session(r)
        s.applyWrites(Profile.planEfSetup(s.state.value.snapshot, Squad("Owls", SquadRules.generateKey()), true).writes)
        assertTrue(until(8000) { r.connections >= 2 && s.link.value == Link.Ready })
        assertEquals(listOf("", "Owls", "forest-chat", "Weather"), s.state.value.snapshot.liveChannels.map { it.settings.name })
        assertTrue(r.wantConfigLog.groupBy({ it.first }, { it.second }).values.all { it == listOf(69420, 69421) })
        s.close()
    }

    @Test fun rereadIsAFreshConnection() = runBlocking {
        val r = radio(); val s = session(r)
        s.reread()
        assertTrue(until(8000) { s.link.value == Link.Ready && r.connections == 2 })
        assertEquals(4, r.wantConfigLog.size)
        s.close()
    }

    // ---------------------------------------------------------------- Lead decision: reconnect backoff 2 s to 5 min with jitter

    @Test fun backoffDoublesFromTwoSecondsToFiveMinutesWithJitter() {
        for (attempt in 1..20) {
            val base = minOf(300_000.0, 2_000.0 * Math.pow(2.0, (attempt - 1).coerceAtMost(20).toDouble()))
            repeat(50) {
                val w = RadioSession.backoffMs(attempt, 2_000, 300_000)
                assertTrue("attempt $attempt: $w", w >= (base * 0.8).toLong() && w <= minOf(300_000L, (base * 1.2).toLong()))
            }
        }
        val seen = (1..200).map { RadioSession.backoffMs(3, 2_000, 300_000) }.toSet()
        assertTrue("jittered, not fixed", seen.size > 10)
    }

    // ---------------------------------------------------------------- B34: our own echoed texts are dropped

    @Test fun ownEchoIsNotAReceivedText() = runBlocking {
        val r = radio(); val s = session(r)
        r.pushPacket(MeshProtos.MeshPacket.newBuilder().setFrom(NODE).setTo(-1).setId(4242).setChannel(1)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(PortNum.TEXT_MESSAGE_APP).setPayload(ByteString.copyFromUtf8("echo"))).build())
        r.pushPacket(MeshProtos.MeshPacket.newBuilder().setFrom(0x0badbeef).setTo(-1).setId(4243).setChannel(1)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(PortNum.TEXT_MESSAGE_APP).setPayload(ByteString.copyFromUtf8("friend"))).build())
        assertTrue(until { s.messages.value.any { it.text == "friend" } })
        assertTrue(s.messages.value.none { it.text == "echo" })
        s.close()
    }

    // ---------------------------------------------------------------- B35: the radio's reason in plain words

    @Test fun notDeliveredCarriesPlainWords() = runBlocking {
        val r = radio().also { it.ackWith = MeshProtos.Routing.Error.NO_ROUTE }; val s = session(r)
        val m = s.sendText("hi", 0, 0x0badbeef)
        assertTrue(until { s.messages.value.first { it.packetId == m.packetId || it.text == "hi" }.delivery == Delivery.NOT_DELIVERED })
        assertEquals("no way to reach them right now", s.messages.value.first { it.text == "hi" }.failReason)
        assertEquals("your radios haven't swapped codes yet. Wait a minute and send again, or use your squad chat",
            RadioSession.failWords(MeshProtos.Routing.Error.PKI_UNKNOWN_PUBKEY))
        assertEquals("the radio has used its sending time; try again in a bit", RadioSession.failWords(MeshProtos.Routing.Error.DUTY_CYCLE_LIMIT))
        assertEquals("the radio couldn't send it", RadioSession.failWords(MeshProtos.Routing.Error.BAD_REQUEST))
        s.close()
    }

    // ---------------------------------------------------------------- B3 / B19: names

    @Test fun renameKeepsLicenceFlagsAndCutsNamesToTheFirmwareLimits() = runBlocking {
        val r = radio()
        r.owner = r.owner.toBuilder().setIsLicensed(true).setIsUnmessagable(true).build()
        val s = session(r)
        s.setOwner("Alexandria Wolfgang Longname", "Renée")
        val w = r.received.last { it.hasPacket() && it.packet.decoded.portnum == PortNum.ADMIN_APP &&
            org.meshtastic.proto.AdminProtos.AdminMessage.parseFrom(it.packet.decoded.payload).hasSetOwner() }
        val u = org.meshtastic.proto.AdminProtos.AdminMessage.parseFrom(w.packet.decoded.payload).setOwner
        assertTrue("licence flag kept", u.isLicensed); assertTrue(u.isUnmessagable)
        assertTrue(u.longName.toByteArray().size <= 24); assertEquals("Alexandria Wolfgang Long", u.longName)
        assertTrue(u.shortName.toByteArray().size <= 4); assertEquals("Ren", u.shortName)
        assertEquals("", u.id) // nothing else from a stored User
        s.close()
    }

    @Test fun textLimitsClipToBytes() {
        assertEquals("Ren", TextLimits.clip("Renée", 4))
        assertEquals("Renée", TextLimits.clip("Renée", 6))
        assertEquals("SO", TextLimits.autoShortName("Sunny Owl"))
        assertEquals("Alex", TextLimits.autoShortName("Alex"))
        assertEquals("MJ", TextLimits.autoShortName("Mary-Jane"))
        assertEquals("ms", TextLimits.autoShortName("moss_sprite"))
        assertEquals("Ren", TextLimits.autoShortName("Renée"))
    }

    // ---------------------------------------------------------------- B23: phone position fields

    @Test fun phonePositionCarriesPrecisionAltitudeOnlyWhenKnownAndTheFixTime() = runBlocking {
        val r = radio(); val s = session(r)
        assertTrue(s.sendPhonePosition(43.5, -86.36, altitudeM = null, timeSec = 1_700_000_000))
        assertTrue(until { r.positions.size == 1 })
        val p = r.positions[0].second
        assertEquals(32, p.precisionBits); assertFalse(p.hasAltitude()); assertEquals(1_700_000_000, p.time)
        delay(100)
        assertTrue(s.sendPhonePosition(43.5, -86.36, altitudeM = 190, timeSec = 1_700_000_100))
        assertTrue(until { r.positions.size == 2 })
        assertEquals(190, r.positions[1].second.altitude)
        s.close()
    }
}
