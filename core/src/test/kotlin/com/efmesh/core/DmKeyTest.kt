// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.radio.Delivery
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.TcpTransport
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.MeshProtos.Routing.Error
import org.meshtastic.proto.Portnums.PortNum

/**
 * spec/PROTOCOL.md "The first direct message to a radio whose code we don't have" (W10-DMKEY): radios from 2.7.26 (and
 * the EF build) refuse a DM when they have no public key for the addressee (PKI_SEND_FAIL_PUBLIC_KEY). The app asks for
 * the addressee's NodeInfo first, waits for the code, then sends; a refusal gets one swap and one resend per bubble;
 * after that the bubble is "not delivered yet" with the swapped-codes words and Send again.
 */
class DmKeyTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val radios = mutableListOf<FakeRadio>()
    @After fun tearDown() { scope.cancel(); radios.forEach { it.close() } }

    private val codes = "your radios haven't swapped codes yet. Wait a minute and send again, or use your squad chat"

    /** A radio that has no code for Friend yet (a stock 2.7.26 or EF radio that hasn't heard Friend's NodeInfo). */
    private fun keylessRadio() = FakeRadio().also { it.friendHasCode = false; it.noCodeFor += FRIEND; radios += it }
    private suspend fun session(r: FakeRadio, keyWaitMs: Long = 3_000, keyRequestGapMs: Long = 60_000): RadioSession {
        val s = RadioSession({ TcpTransport("127.0.0.1", r.port) }, scope, configTimeoutMs = 5000, maxBackoffMs = 300,
            textGapMs = 30, positionGapMs = 30, textFallbackMs = 300, positionFallbackMs = 300, textRetryMs = 60, positionRetryMs = 60,
            keyWaitMs = keyWaitMs, keyRequestGapMs = keyRequestGapMs)
        s.start()
        assertNotNull("ready", s.awaitReady(5000))
        return s
    }
    private suspend fun until(ms: Long = 5000, cond: () -> Boolean) = withTimeoutOrNull(ms) { while (!cond()) delay(20); true } ?: false
    private fun RadioSession.shown(text: String) = messages.value.single { it.mine && it.text == text }
    private fun FakeRadio.order(): List<PortNum> = received.filter { it.hasPacket() }.map { it.packet.decoded.portnum }
        .filter { it == PortNum.NODEINFO_APP || it == PortNum.TEXT_MESSAGE_APP }

    @Test fun theFirstDmToARadioWithoutItsCodeAsksForItThenIsDelivered() = runBlocking {
        val r = keylessRadio(); val s = session(r)
        assertFalse("no code for Friend after the download", s.hasCode(FRIEND))
        s.sendText("first dm", 1, FRIEND)
        assertTrue(until { s.shown("first dm").delivery == Delivery.DELIVERED })
        assertEquals("NodeInfo request first, then the text", listOf(PortNum.NODEINFO_APP, PortNum.TEXT_MESSAGE_APP), r.order())
        val q = r.nodeInfoRequests.single()
        assertEquals(FRIEND, q.to); assertEquals("on the DM's slot (the squad)", 1, q.channel)
        assertTrue(q.decoded.wantResponse); assertFalse(q.wantAck); assertEquals(RadioSession.HOP_LIMIT, q.hopLimit)
        assertEquals("our own User, so they get our code too", "Test Node", MeshProtos.User.parseFrom(q.decoded.payload).longName)
        assertEquals("never refused, sent once", 0, r.refusedNoCode); assertEquals(1, r.texts.size)
        assertTrue(s.hasCode(FRIEND))
        s.close()
    }

    @Test fun whileWaitingForTheCodeTheBubbleIsSending() = runBlocking {
        val r = keylessRadio().also { it.nodeInfoReplyMs = 600 }; val s = session(r)
        scope.launch { s.sendText("wait for it", 1, FRIEND) }
        assertTrue(until { s.messages.value.any { it.text == "wait for it" } })
        delay(300)
        assertEquals(Delivery.SENDING, s.shown("wait for it").delivery)
        assertTrue("no text yet", r.texts.isEmpty())
        assertTrue(until { s.shown("wait for it").delivery == Delivery.DELIVERED })
        s.close()
    }

    @Test fun whenTheCodeNeverComesItIsNotDeliveredWithThePlainWords() = runBlocking {
        val r = keylessRadio().also { it.nodeInfoReplyMs = null }; val s = session(r, keyWaitMs = 300)
        s.sendText("nobody home", 1, FRIEND)
        assertTrue(until { s.shown("nobody home").delivery == Delivery.NOT_DELIVERED })
        assertEquals(codes, s.shown("nobody home").failReason)
        assertEquals("one request, one refused send, no second try", 1, r.nodeInfoRequests.size)
        assertEquals(1, r.refusedNoCode)
        delay(500)
        assertEquals(1, r.refusedNoCode)
        s.close()
    }

    @Test fun aRefusalWhenTheAppThoughtItHadTheCodeSwapsAndSendsOnceMore() = runBlocking {
        // The node list has Friend's code but the radio lost it (or the app's list is stale): the radio refuses (39).
        val r = FakeRadio().also { it.noCodeFor += FRIEND; radios += it }; val s = session(r)
        assertTrue(s.hasCode(FRIEND))
        val m = s.sendText("stale key", 1, FRIEND)
        assertTrue(until { s.shown("stale key").delivery == Delivery.DELIVERED })
        assertEquals(listOf(PortNum.TEXT_MESSAGE_APP, PortNum.NODEINFO_APP, PortNum.TEXT_MESSAGE_APP), r.order())
        assertEquals(1, r.refusedNoCode); assertEquals(1, r.texts.size)
        assertEquals("one bubble", 1, s.messages.value.count { it.mine && it.text == "stale key" })
        assertTrue("the resend has a new id", s.shown("stale key").packetId != m.packetId)
        s.close()
    }

    @Test fun theAddresseeMissingOurCodeAlsoGetsOneSwap() = runBlocking {
        // PKI_UNKNOWN_PUBKEY from the addressee: it couldn't read our DM. One swap (it gets our User), one resend.
        val r = FakeRadio().also { it.ackWith = Error.PKI_UNKNOWN_PUBKEY; it.nodeInfoReplyMs = 400; radios += it }; val s = session(r)
        s.sendText("who are you", 1, FRIEND)
        assertTrue(until { r.nodeInfoRequests.size == 1 })
        r.ackWith = Error.NONE
        assertEquals("the resend waits for their answer", 1, r.texts.size)
        assertTrue(until { s.shown("who are you").delivery == Delivery.DELIVERED })
        assertEquals(2, r.texts.size)
        s.close()
    }

    @Test fun neverMoreThanOneSwapPerBubble() = runBlocking {
        val r = FakeRadio().also { it.ackWith = Error.PKI_UNKNOWN_PUBKEY; radios += it }; val s = session(r)
        s.sendText("still no", 1, FRIEND)
        assertTrue(until { s.shown("still no").delivery == Delivery.NOT_DELIVERED })
        assertEquals(codes, s.shown("still no").failReason)
        delay(400)
        assertEquals("two sends, one request", 2, r.texts.size); assertEquals(1, r.nodeInfoRequests.size)
        s.close()
    }

    @Test fun aRadioWithAKnownCodeIsNotAsked() = runBlocking {
        val r = FakeRadio().also { radios += it }; val s = session(r)
        s.sendText("known", 1, FRIEND)
        assertTrue(until { s.shown("known").delivery == Delivery.DELIVERED })
        assertTrue(r.nodeInfoRequests.isEmpty())
        s.close()
    }

    @Test fun oneRequestPerRadioPerMinute() = runBlocking {
        val r = keylessRadio().also { it.nodeInfoReplyMs = null }; val s = session(r, keyWaitMs = 300)
        s.sendText("one", 1, FRIEND)
        s.sendText("two", 1, FRIEND)
        assertTrue(until { s.shown("two").delivery == Delivery.NOT_DELIVERED })
        assertEquals(1, r.nodeInfoRequests.size)
        s.close()
    }

    @Test fun broadcastsNeverAsk() = runBlocking {
        val r = keylessRadio(); val s = session(r)
        s.sendText("squad hi", channel = 1)
        assertTrue(until { s.shown("squad hi").delivery == Delivery.HEARD })
        assertTrue(r.nodeInfoRequests.isEmpty())
        s.close()
    }

    @Test fun theWordsForAMissingCode() {
        assertEquals(codes, RadioSession.failWords(Error.PKI_SEND_FAIL_PUBLIC_KEY))
        assertEquals(codes, RadioSession.failWords(Error.PKI_UNKNOWN_PUBKEY))
        assertEquals(Delivery.NOT_DELIVERED to codes, RadioSession.answered(direct = true, fromAddressee = false, e = Error.PKI_SEND_FAIL_PUBLIC_KEY))
        assertTrue(RadioSession.missingCode(Error.PKI_SEND_FAIL_PUBLIC_KEY) && RadioSession.missingCode(Error.PKI_FAILED))
        assertFalse(RadioSession.missingCode(Error.NO_ROUTE))
    }
}
