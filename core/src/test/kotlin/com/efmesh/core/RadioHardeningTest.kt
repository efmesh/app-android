// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.radio.Delivery
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.TcpTransport
import com.efmesh.core.radio.withChannel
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
import org.meshtastic.proto.AdminProtos.AdminMessage
import org.meshtastic.proto.ChannelProtos.Channel
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.Portnums.PortNum

/**
 * The fixes from CODE-REVIEW-ANDROID (H1, M1, M2, L1) and the iOS review's Android notes (out-of-range indexes,
 * heartbeat per spec section 5), each as the reviewer's probe turned into a test.
 */
class RadioHardeningTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val radios = mutableListOf<FakeRadio>()
    @After fun tearDown() { scope.cancel(); radios.forEach { it.close() } }

    private val stranger = 0x0c0ffee0

    private fun radio(r: FakeRadio = FakeRadio()) = r.also { radios += it }
    private suspend fun session(r: FakeRadio, configTimeoutMs: Long = 5000, heartbeatMs: Long = 30_000, deadLinkMs: Long = 60_000,
                                maxNodes: Int = 3000, maxPerConversation: Int = 500, maxMessages: Int = 5000): RadioSession {
        val s = RadioSession({ TcpTransport("127.0.0.1", r.port) }, scope, configTimeoutMs = configTimeoutMs, heartbeatMs = heartbeatMs, deadLinkMs = deadLinkMs,
            maxBackoffMs = 300, adminAckTimeoutMs = 3000, textGapMs = 30, positionGapMs = 30,
            maxNodes = maxNodes, maxPerConversation = maxPerConversation, maxMessages = maxMessages)
        s.start()
        assertNotNull("ready", s.awaitReady(5000))
        return s
    }
    private suspend fun until(ms: Long = 5000, cond: () -> Boolean): Boolean = withTimeoutOrNull(ms) { while (!cond()) delay(20); true } ?: false

    private fun adminPacket(a: AdminMessage, from: Int = stranger, to: Int = RadioSession.BROADCAST, requestId: Int = 0) =
        MeshProtos.MeshPacket.newBuilder().setFrom(from).setTo(to).setId(0x4242).setChannel(0)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(PortNum.ADMIN_APP).setPayload(a.toByteString()).setRequestId(requestId)).build()

    // ---------------------------------------------------------------- H1: admin messages only from our own radio

    @Test fun strangersPasskeyIsIgnored() = runBlocking {
        val r = radio(); val s = session(r)
        val junk = AdminMessage.newBuilder().setGetOwnerRequest(true).setSessionPasskey(ByteString.copyFrom(bytes(8, 0x13))).build()
        r.pushPacket(adminPacket(junk))                      // broadcast on a shared channel
        r.pushPacket(adminPacket(junk, to = NODE))           // or a DM to us
        r.pushPacket(adminPacket(junk, from = 0, requestId = 0x1111)) // "local" sender, but an answer to nothing we asked
        assertTrue(until { s.droppedForeign >= 3 })
        s.setOwner("Sunny Owl", "SOWL")
        assertEquals(0, r.rejectedForPasskey)
        assertEquals("Sunny Owl", r.owner.longName)
    }

    @Test fun strangersOwnerResponseIsIgnoredAndNeverSentBack() = runBlocking {
        val r = radio(); val s = session(r)
        val fake = MeshProtos.User.newBuilder().setLongName("Mallory").setShortName("MAL").setIsLicensed(true).build()
        r.pushPacket(adminPacket(AdminMessage.newBuilder().setGetOwnerResponse(fake).build()))
        assertTrue(until { s.droppedForeign >= 1 })
        assertEquals("Test Node", s.state.value.owner?.longName)
        assertFalse(s.state.value.owner!!.isLicensed)
        s.setOwner("Sunny Owl", "SOWL")
        assertEquals("Sunny Owl", r.owner.longName)
        assertFalse("a stranger's is_licensed must never reach our radio", r.owner.isLicensed)
    }

    @Test fun strangersChannelResponseLeavesTheChannelTable() = runBlocking {
        val r = radio(); val s = session(r)
        val before = s.state.value.snapshot.channel(1)
        val owls = ch(1, 2, "Owls", bytes(32, 9), 32)
        r.pushPacket(adminPacket(AdminMessage.newBuilder().setGetChannelResponse(owls).build()))
        r.pushPacket(adminPacket(AdminMessage.newBuilder().setGetChannelResponse(owls).build(), to = NODE, requestId = 12345))
        assertTrue(until { s.droppedForeign >= 2 })
        assertEquals(before, s.state.value.snapshot.channel(1))
        assertTrue(s.state.value.snapshot.liveChannels.none { it.settings.name == "Owls" })
    }

    @Test fun renameSendsOnlyTheTwoNames() = runBlocking {
        // Our own radio reports a licensed owner with an id and hardware: the rename carries the names and the radio's own
        // licence flags (PARITY-REVIEW B19), never the id, hardware or anything else.
        val r = radio().also { it.owner = it.owner.toBuilder().setIsLicensed(true).setHwModelValue(43).build() }
        val s = session(r)
        assertTrue(s.state.value.owner!!.isLicensed)
        s.setOwner("Sunny Owl", "SOWL")
        val sent = r.received.filter { it.hasPacket() && it.packet.decoded.portnum == PortNum.ADMIN_APP }
            .map { AdminMessage.parseFrom(it.packet.decoded.payload) }.single { it.hasSetOwner() }.setOwner
        assertEquals(MeshProtos.User.newBuilder().setLongName("Sunny Owl").setShortName("SOWL").setIsLicensed(true).build(), sent)
    }

    @Test fun ownRadiosAnswersStillCount() = runBlocking {
        // The normal path: our radio's get_owner_response (answering our request) brings the passkey; writes go through.
        val r = radio(); val s = session(r)
        assertTrue(s.ensurePasskey())
        s.setOwner("Kai", "KAI")
        assertEquals(0, r.rejectedForPasskey); assertEquals(0, s.droppedForeign)
    }

    // ---------------------------------------------------------------- out-of-range fields (iOS review, Android check)

    @Test fun outOfRangeChannelIndexesNeitherCrashNorChangeState() = runBlocking {
        val r = radio(); val s = session(r)
        val before = s.state.value.snapshot.channels
        for (i in listOf(-1, 8, 99, Int.MAX_VALUE, Int.MIN_VALUE)) {
            r.pushFrame(MeshProtos.FromRadio.newBuilder().setChannel(ch(0, 1, "evil", bytes(32, 1)).toBuilder().setIndex(i)))
            assertEquals(before, s.state.value.snapshot.withChannel(ch(0, 1, "evil", bytes(32, 1)).toBuilder().setIndex(i).build()).channels)
        }
        for (c in listOf(-1, 8, 200)) r.pushPacket(MeshProtos.MeshPacket.newBuilder().setFrom(0x0badbeef).setTo(-1).setId(700 + (c and 0xff)).setChannel(c)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(PortNum.TEXT_MESSAGE_APP).setPayload(ByteString.copyFromUtf8("junk $c"))).build())
        r.pushPacket(MeshProtos.MeshPacket.newBuilder().setFrom(0x0badbeef).setTo(-1).setId(800).setChannel(0)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(PortNum.TEXT_MESSAGE_APP).setPayload(ByteString.copyFromUtf8("fine"))).build())
        assertTrue(until { s.messages.value.any { it.text == "fine" } })
        assertEquals(before, s.state.value.snapshot.channels)
        assertTrue(s.messages.value.none { it.text.startsWith("junk") })
        assertTrue(s.state.value.nodes[0x0badbeef]!!.heardOnChannelMs.keys.all { it in 0..7 })
        assertEquals(Link.Ready, s.link.value)
        assertEquals(null, s.state.value.snapshot.channel(-1))
    }

    // ---------------------------------------------------------------- M1 + heartbeat: no download or link hangs for good

    @Test fun lostReDownloadDoesNotHangInDownloading() = runBlocking {
        val r = radio().also { it.answerWantConfigs = 2 } // the re-read's first stage goes unanswered
        val s = session(r, configTimeoutMs = 1500)
        s.reread()
        assertTrue(until(3000) { s.link.value == Link.Downloading })
        r.answerWantConfigs = Int.MAX_VALUE
        assertTrue("the stalled download ends the link, which reconnects", until(1500 + 3000) { r.connections >= 3 })
        assertTrue(until(5000) { s.link.value == Link.Ready })
    }

    @Test fun silentRadioIsADeadLink() = runBlocking {
        val r = radio(); val s = session(r, heartbeatMs = 200, deadLinkMs = 1200)
        delay(800)
        assertEquals("answered heartbeats keep the link up", Link.Ready, s.link.value)
        r.silent = true
        assertTrue(until(3000) { s.link.value is Link.Lost || s.link.value is Link.Connecting })
        r.silent = false
        assertTrue(until(5000) { s.link.value == Link.Ready && r.connections >= 2 })
    }

    @Test fun heartbeatsFollowTheSpec() = runBlocking {
        val r = radio(); val s = session(r, heartbeatMs = 150)
        delay(700)
        s.reread()
        assertTrue(until { s.link.value == Link.Ready })
        val seq = r.received.toList()
        val firstWant = seq.indexOfFirst { it.hasWantConfigId() }
        assertTrue("a heartbeat before the first want_config", seq.take(firstWant).any { it.hasHeartbeat() })
        val wants = seq.withIndex().filter { it.value.hasWantConfigId() }.map { it.index }
        for (w in wants) assertTrue("a heartbeat right before each want_config", seq[w - 1].hasHeartbeat())
        val nonces = r.heartbeats.toList()
        assertTrue("periodic heartbeats too", nonces.size >= 4)
        assertTrue("never nonce 0 or 1 (1 transmits)", nonces.all { it >= 2 })
        assertEquals("never the same write twice", nonces.size, nonces.toSet().size)
    }

    // ---------------------------------------------------------------- M2: bounded node table and messages

    @Test fun floodIsBounded() = runBlocking {
        val squadKey = bytes(32, 7)
        val r = radio(FakeRadio(freshNode(listOf(ch(0, 1, "", byteArrayOf(1)), ch(1, 2, "Owls", squadKey, 32)))))
        val s = session(r, maxNodes = 200, maxPerConversation = 50, maxMessages = 120)
        val friend = 0x05ad05ad
        fun text(from: Int, id: Int, channel: Int, words: String, to: Int = -1) = MeshProtos.MeshPacket.newBuilder().setFrom(from).setTo(to).setId(id).setChannel(channel)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(PortNum.TEXT_MESSAGE_APP).setPayload(ByteString.copyFromUtf8(words))).build()
        r.pushPacket(text(friend, 1, 1, "hi squad"))
        assertTrue(until { s.messages.value.any { it.text == "hi squad" } })
        val rng = java.util.Random(5)
        val t0 = System.nanoTime()
        repeat(3000) { i -> r.pushPacket(text(0x10000000 + rng.nextInt(1 shl 24), 10_000 + i, 0, "spam $i")) }
        repeat(100) { i -> r.pushPacket(text(0x20000000 + i, 50_000 + i, 0, "dm $i", to = NODE)) }
        r.pushPacket(text(0x0badbeef, 99_999, 0, "last"))
        assertTrue(until(20_000) { s.messages.value.any { it.text == "last" } })
        val ms = (System.nanoTime() - t0) / 1_000_000
        val st = s.state.value
        assertTrue("nodes ${st.nodes.size}", st.nodes.size <= 200)
        assertTrue("us and the squad friend are never forgotten", NODE in st.nodes && friend in st.nodes)
        val msgs = s.messages.value
        assertTrue("total ${msgs.size}", msgs.size <= 120)
        assertTrue("forest chat ${msgs.count { !it.isDirect && it.channel == 0 }}", msgs.count { !it.isDirect && it.channel == 0 } <= 50)
        assertTrue("the squad's message survives the flood", msgs.any { it.text == "hi squad" })
        assertTrue("bounded time ($ms ms)", ms < 15_000)
    }

    // ---------------------------------------------------------------- L1: acks only from our radio or the addressee

    @Test fun strangersCannotMarkDelivery() = runBlocking {
        val r = radio().also { it.ackWith = null }
        val s = session(r)
        val m = s.sendText("hello", 0, 0x0badbeef)
        fun ack(from: Int, e: MeshProtos.Routing.Error = MeshProtos.Routing.Error.NONE) = MeshProtos.MeshPacket.newBuilder().setFrom(from).setTo(NODE).setId(9)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(PortNum.ROUTING_APP).setRequestId(m.packetId)
                .setPayload(MeshProtos.Routing.newBuilder().setErrorReason(e).build().toByteString())).build()
        r.pushPacket(ack(stranger))
        r.pushPacket(ack(stranger, MeshProtos.Routing.Error.MAX_RETRANSMIT))
        assertTrue(until { s.droppedForeign >= 2 })
        assertTrue("taken by our radio, strangers changed nothing", until { s.messages.value.single { it.packetId == m.packetId }.delivery == Delivery.SENT })
        r.pushPacket(ack(0x0badbeef))
        assertTrue(until { s.messages.value.single { it.packetId == m.packetId }.delivery == Delivery.DELIVERED })
    }
}
