// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.PlainWords
import com.efmesh.app.screens.PhoneSide
import com.efmesh.app.screens.whySteps
import com.efmesh.app.ui.Kind
import com.efmesh.core.radio.Delivery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** W9-BCAST: the words for a squad or forest-chat text (spec/PROTOCOL.md "Delivery states"); the same on the iPhone. */
class BroadcastWordsTest {
    @Test fun broadcastStatesSayWhatHappened() {
        // W9-SENT: "sending…" from hand-over until the radio takes it, then "sent".
        assertEquals("sending\u2026", PlainWords.delivery(Delivery.SENDING))
        assertEquals("sent", PlainWords.delivery(Delivery.SENT))
        assertEquals("heard by another radio", PlainWords.delivery(Delivery.HEARD))
        // Lead decision after UX-4: not a status of its own; "sent" with a quiet note under it.
        assertEquals("sent", PlainWords.delivery(Delivery.NOT_REPEATED))
        assertEquals("no radio nearby repeated this", PlainWords.quietNote(Delivery.NOT_REPEATED))
        for (d in Delivery.entries - Delivery.NOT_REPEATED) assertNull(PlainWords.quietNote(d))
        assertEquals("not sent", PlainWords.delivery(Delivery.NOT_SENT))
        assertEquals("Why?", PlainWords.WHY_LINK)
        // DMs keep theirs.
        assertEquals("delivered", PlainWords.delivery(Delivery.DELIVERED))
        assertEquals("not delivered", PlainWords.delivery(Delivery.NOT_DELIVERED))
        // At most five phrases a person sees (not sent / not delivered count as one).
        for (d in Delivery.entries) assertTrue("$d", PlainWords.delivery(d) in PlainWords.STATUS_PHRASES)
        assertEquals(6, PlainWords.STATUS_PHRASES.size)
    }

    @Test fun onlyRealFailuresAreRedWithSendAgain() {
        assertTrue(PlainWords.failed(Delivery.NOT_SENT)); assertTrue(PlainWords.failed(Delivery.NOT_DELIVERED))
        for (d in listOf(Delivery.NOT_REPEATED, Delivery.HEARD, Delivery.SENT, Delivery.SENDING, Delivery.DELIVERED, null)) assertFalse("$d", PlainWords.failed(d))
    }

    @Test fun noBroadcastEverSaysNotDelivered() {
        for (m in Samples.broadcastStatesRadio.messages.filter { it.mine })
            assertFalse(m.text, PlainWords.delivery(m.delivery).contains("delivered"))
    }

    @Test fun whyExplainsUnrepeatedTextsQuietly() {
        val steps = whySteps(Samples.broadcastStatesRadio, true, Samples.NOW, PhoneSide())
        val s = steps.single { it.text.startsWith("No radio nearby repeated") }
        assertEquals("No radio nearby repeated 1 of your messages.", s.text)
        assertEquals(Kind.INFO, s.kind); assertNull(s.action)
        assertEquals("Friends close by may still have got it straight from your radio. If nobody answers, try again from higher up or closer to a stage.", s.fix)
        assertTrue("a not-repeated text is not 'wasn't delivered'", steps.none { it.text.contains("delivered") })
    }
}
