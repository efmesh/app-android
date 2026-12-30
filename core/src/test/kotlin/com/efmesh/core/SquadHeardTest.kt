// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.radio.NodeEntry
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.TcpTransport
import com.efmesh.core.radio.heard
import com.google.protobuf.ByteString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.Portnums.PortNum

/**
 * Which channels a radio was heard on, and the last position per channel (TROUBLESHOOT-AUDIT G3): packet
 * sequences from the fake radio, with a clock the test moves.
 */
class SquadHeardTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fake = FakeRadio()
    @Volatile private var now = 1_000_000L
    @After fun tearDown() { scope.cancel(); fake.close() }

    private val friend = 0x0badbeef
    private val squad = 2
    private val forest = 1

    private suspend fun session(): RadioSession {
        val s = RadioSession({ TcpTransport("127.0.0.1", fake.port) }, scope, clock = { now }, configTimeoutMs = 5000, maxBackoffMs = 300)
        s.start(); assertNotNull(s.awaitReady(5000)); return s
    }

    private fun pos(latI: Int, lonI: Int, bits: Int = 32) = MeshProtos.Position.newBuilder().setLatitudeI(latI).setLongitudeI(lonI).setPrecisionBits(bits).build()
    private fun packet(port: PortNum, payload: ByteString, channel: Int, to: Int = RadioSession.BROADCAST, pki: Boolean = false) =
        MeshProtos.MeshPacket.newBuilder().setFrom(friend).setTo(to).setId((now and 0x7fffffff).toInt()).setChannel(channel).setPkiEncrypted(pki)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(port).setPayload(payload)).build()

    /** Push, then wait until the session saw this packet (lastHeardMs moves to [now]). */
    private suspend fun push(s: RadioSession, p: MeshProtos.MeshPacket) {
        fake.pushPacket(p)
        withTimeout(3000) { s.state.first { it.nodes[friend]?.lastHeardMs == now } }
    }
    private fun node(s: RadioSession): NodeEntry = s.state.value.nodes.getValue(friend)

    @Test fun forestChatCopyDoesNotReplaceTheSquadPosition() = runBlocking {
        val s = session()
        val exact = pos(435224000, -863622000)
        now = 2_000_000; push(s, packet(PortNum.POSITION_APP, exact.toByteString(), squad))
        // Later: the name broadcast on the default chat, then the rough copy (19 bits) on forest-chat.
        now = 2_060_000; push(s, packet(PortNum.NODEINFO_APP, MeshProtos.User.newBuilder().setLongName("Alex").build().toByteString(), 0))
        now = 2_120_000; push(s, packet(PortNum.POSITION_APP, pos(435200000, -863600000, 19).toByteString(), forest))
        // lastHeard and the position are two state updates: wait for the second too (raced under load).
        withTimeout(3000) { s.state.first { it.nodes[friend]?.positionChannel == forest } }
        val n = node(s)
        assertEquals(2_000_000L, n.heardOnChannelMs[squad])
        assertEquals(2_060_000L, n.heardOnChannelMs[0])
        assertEquals(2_120_000L, n.heardOnChannelMs[forest])
        assertEquals(exact, n.positionsByChannel.getValue(squad).position)
        assertEquals(2_000_000L, n.positionsByChannel.getValue(squad).timeMs)
        assertEquals(forest, n.positionChannel) // the latest position (any chat) is still the rough one
        assertEquals(19, n.position!!.precisionBits)
    }

    @Test fun squadTextAndTelemetryCountAsHeardOnTheSquad() = runBlocking {
        val s = session()
        now = 3_000_000; push(s, packet(PortNum.TEXT_MESSAGE_APP, ByteString.copyFromUtf8("hi"), squad))
        now = 3_500_000; push(s, packet(PortNum.TELEMETRY_APP, ByteString.EMPTY, 0))
        assertEquals(3_000_000L, node(s).heardOnChannelMs[squad])
        assertEquals(3_500_000L, node(s).heardOnChannelMs[0])
    }

    @Test fun directMessagesAndUnreadablePacketsSayNothingAboutChats() = runBlocking {
        val s = session()
        now = 4_000_000; push(s, packet(PortNum.TEXT_MESSAGE_APP, ByteString.copyFromUtf8("dm"), 0, to = NODE, pki = true))
        // A packet for a chat we don't have: no decoded part, only the channel hash.
        now = 4_100_000; push(s, MeshProtos.MeshPacket.newBuilder().setFrom(friend).setTo(-1).setId(77).setChannel(0x5c).setEncrypted(ByteString.copyFrom(bytes(16, 3))).build())
        val n = node(s)
        assertEquals(emptyMap<Int, Long>(), n.heardOnChannelMs)
        assertEquals(4_100_000L, n.lastHeardMs) // still heard: the radio is alive and near
    }

    @Test fun nodeListSeedsTheChannelItLastHeardThemOn() = runBlocking {
        fake.extraNodes = listOf(MeshProtos.NodeInfo.newBuilder().setNum(0x0c0ffee0).setChannel(squad).setLastHeard(1_700_000_000)
            .setUser(MeshProtos.User.newBuilder().setLongName("Robin")).build(),
            MeshProtos.NodeInfo.newBuilder().setNum(0x0c0ffee1).setLastHeard(1_700_000_000).build())
        val s = session()
        assertEquals(1_700_000_000_000L, s.state.value.nodes.getValue(0x0c0ffee0).heardOnChannelMs[squad])
        assertNull(s.state.value.nodes.getValue(0x0c0ffee1).heardOnChannelMs[0]) // channel 0 / unknown: nothing recorded
    }

    @Test fun olderTimeNeverOverwritesNewer() {
        val m = mapOf(squad to 5_000L)
        assertEquals(5_000L, m.heard(squad, 4_000L)[squad])
        assertEquals(6_000L, m.heard(squad, 6_000L)[squad])
    }
}
