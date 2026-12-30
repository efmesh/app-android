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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.MeshProtos.Routing.Error

/**
 * spec/PROTOCOL.md "Delivery states" (W9-BCAST): a squad or forest-chat text is "sent", then "heard by another radio"
 * (implicit ack) or, when the radio gives up with no repeat, "no radio nearby repeated this"; never "not delivered".
 * A real refusal is "not sent" with the reason. Direct messages keep delivered / not delivered.
 */
class BroadcastDeliveryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val radios = mutableListOf<FakeRadio>()
    @After fun tearDown() { scope.cancel(); radios.forEach { it.close() } }

    private fun radio(r: FakeRadio = FakeRadio()) = r.also { radios += it }
    private suspend fun session(r: FakeRadio, ackTimeoutMs: Long = 120_000, textRetryMs: Long = 60, textFallbackMs: Long = 300): RadioSession {
        val s = RadioSession({ TcpTransport("127.0.0.1", r.port) }, scope, configTimeoutMs = 5000, ackTimeoutMs = ackTimeoutMs, maxBackoffMs = 300,
            textGapMs = 30, positionGapMs = 30, textFallbackMs = textFallbackMs, positionFallbackMs = 300, textRetryMs = textRetryMs, positionRetryMs = 60)
        s.start()
        assertNotNull("ready", s.awaitReady(5000))
        return s
    }
    private suspend fun until(ms: Long = 5000, cond: () -> Boolean) = withTimeoutOrNull(ms) { while (!cond()) delay(20); true } ?: false
    private fun RadioSession.shown(text: String) = messages.value.single { it.mine && it.text == text }

    @Test fun aRepeatedBroadcastIsHeardByAnotherRadio() = runBlocking {
        val r = radio(); val s = session(r)
        s.sendText("squad hi", channel = 1)
        assertTrue(until { s.shown("squad hi").delivery == Delivery.HEARD })
        s.close()
    }

    @Test fun aBroadcastNobodyRepeatedIsQuietNotNotDelivered() = runBlocking {
        val r = radio().also { it.ackWith = Error.MAX_RETRANSMIT }; val s = session(r)
        s.sendText("anyone?", channel = 1)
        assertTrue(until { s.shown("anyone?").delivery == Delivery.NOT_REPEATED })
        assertNull("no failure reason: nothing failed", s.shown("anyone?").failReason)
        s.close()
    }

    @Test fun aBroadcastTimeoutFromTheRadioIsAlsoNotRepeated() = runBlocking {
        val r = radio().also { it.ackWith = Error.TIMEOUT }; val s = session(r)
        s.sendText("forest hi", channel = 0)
        assertTrue(until { s.shown("forest hi").delivery == Delivery.NOT_REPEATED })
        s.close()
    }

    @Test fun aBroadcastWithNoAnswerAtAllEndsNotRepeated() = runBlocking {
        val r = radio().also { it.ackWith = null }; val s = session(r, ackTimeoutMs = 400)
        s.sendText("quiet", channel = 1)
        assertTrue(until { s.shown("quiet").delivery == Delivery.NOT_REPEATED })
        s.close()
    }

    @Test fun aLateRepeatStillTurnsItHeard() = runBlocking {
        val r = radio().also { it.ackWith = null }; val s = session(r, ackTimeoutMs = 300)
        val m = s.sendText("late", channel = 1)
        assertTrue(until { s.shown("late").delivery == Delivery.NOT_REPEATED })
        r.pushPacket(MeshProtos.MeshPacket.newBuilder().setFrom(r.state.myNodeNum!!).setTo(r.state.myNodeNum!!).setId(77)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(org.meshtastic.proto.Portnums.PortNum.ROUTING_APP).setRequestId(m.packetId)
                .setPayload(MeshProtos.Routing.newBuilder().setErrorReason(Error.NONE).build().toByteString())).build())
        assertTrue(until { s.shown("late").delivery == Delivery.HEARD })
        s.close()
    }

    @Test fun aRealRefusalOfABroadcastIsNotSentWithTheReason() = runBlocking {
        for ((e, words) in listOf(Error.NO_CHANNEL to "the radio couldn't send it", Error.TOO_LARGE to "the message is too long",
                                  Error.DUTY_CYCLE_LIMIT to "the radio has used its sending time; try again in a bit")) {
            val r = radio().also { it.ackWith = e }; val s = session(r)
            s.sendText("x$e", channel = 1)
            assertTrue("$e", until { s.shown("x$e").delivery == Delivery.NOT_SENT })
            assertEquals(words, s.shown("x$e").failReason)
            s.close()
        }
    }

    @Test fun aBroadcastRefusedTwiceForTheRateLimitIsNotSent() = runBlocking {
        val r = radio().also { it.textLimitMs = 5000 }; val s = session(r, textRetryMs = 300)
        s.sendText("one", channel = 1); s.sendText("two", channel = 1)
        assertTrue(until { s.shown("two").delivery == Delivery.NOT_SENT })
        assertEquals("the radio was busy; send it again", s.shown("two").failReason)
        s.close()
    }

    @Test fun directMessagesKeepDeliveredAndNotDelivered() = runBlocking {
        val r = radio(); val s = session(r)
        s.sendText("dm ok", 0, 0x0badbeef)
        assertTrue(until { s.shown("dm ok").delivery == Delivery.DELIVERED })
        r.ackWith = Error.MAX_RETRANSMIT
        s.sendText("dm gone", 0, 0x0badbeef)
        assertTrue(until { s.shown("dm gone").delivery == Delivery.NOT_DELIVERED })
        assertEquals("no radio answered", s.shown("dm gone").failReason)
        s.close()
    }

    @Test fun theStateTable() {
        // Pure mapping both apps share (spec/PROTOCOL.md "Delivery states").
        assertEquals(Delivery.HEARD to null, RadioSession.answered(direct = false, fromAddressee = false, e = Error.NONE))
        assertEquals(Delivery.SENT to null, RadioSession.answered(direct = true, fromAddressee = false, e = Error.NONE))
        assertEquals(Delivery.DELIVERED to null, RadioSession.answered(direct = true, fromAddressee = true, e = Error.NONE))
        assertEquals(Delivery.NOT_REPEATED to null, RadioSession.answered(direct = false, fromAddressee = false, e = Error.MAX_RETRANSMIT))
        assertEquals(Delivery.NOT_DELIVERED to "no radio answered", RadioSession.answered(direct = true, fromAddressee = false, e = Error.MAX_RETRANSMIT))
        assertEquals(Delivery.NOT_SENT to "the radio couldn't send it", RadioSession.answered(direct = false, fromAddressee = false, e = Error.NO_CHANNEL))
    }

    // ---------------------------------------------------------------- W9-SENT: "sending…" until the radio accepts it

    @Test fun aTextIsSendingUntilTheRadioAcceptsItThenSentByQueueStatus() = runBlocking {
        // QueueStatus for our packet id = the radio took it; no Routing answer yet, pacing fallback far away.
        val r = radio().also { it.ackWith = null }; val s = session(r, textFallbackMs = 20_000)
        s.sendText("took it", channel = 1)
        assertTrue(until(2000) { s.shown("took it").delivery == Delivery.SENT })
        s.close()
    }

    @Test fun withNoQueueStatusOurRadiosRoutingReplyIsTheAcceptance() = runBlocking {
        val r = radio().also { it.sendQueueStatus = false }; val s = session(r, textFallbackMs = 20_000)
        s.sendText("routed", channel = 1)
        assertTrue(until(2000) { s.shown("routed").delivery == Delivery.HEARD })
        s.close()
    }

    @Test fun neitherAnswerStaysSendingThenSentAfterTheFallback() = runBlocking {
        // Old firmware without QueueStatus and no Routing reply yet: "sending…" until the fallback, then "sent" anyway.
        val r = radio().also { it.ackWith = null; it.sendQueueStatus = false }; val s = session(r, textFallbackMs = 1500)
        val m = s.sendText("old fw", channel = 1)
        assertEquals(Delivery.SENDING, m.delivery)
        delay(600)
        assertEquals("still sending before the fallback", Delivery.SENDING, s.shown("old fw").delivery)
        assertTrue(until(3000) { s.shown("old fw").delivery == Delivery.SENT })
        s.close()
    }

    @Test fun aRefusingQueueStatusIsNotSentNotSent() = runBlocking {
        val r = radio().also { it.ackWith = null; it.queueRes = 1 }; val s = session(r, textFallbackMs = 20_000)
        s.sendText("full", channel = 1)
        assertTrue(until(2000) { s.shown("full").delivery == Delivery.NOT_SENT })
        assertEquals("the radio's send queue is full", s.shown("full").failReason)
        s.close()
    }

    @Test fun theOneResendAfterARateLimitShowsSendingAgain() = runBlocking {
        val r = radio().also { it.textLimitMs = 600; it.ackWith = null }; val s = session(r, textRetryMs = 900, textFallbackMs = 20_000)
        s.sendText("one", channel = 1); val first = s.sendText("two", channel = 1).packetId
        assertTrue("refused: the bubble moves to the resend, sending", until(3000) { s.shown("two").let { it.packetId != first && it.delivery == Delivery.SENDING } })
        assertTrue("the resend is taken", until(3000) { s.shown("two").delivery == Delivery.SENT })
        s.close()
    }
}
