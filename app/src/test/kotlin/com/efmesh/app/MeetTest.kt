// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.Meet
import com.efmesh.app.model.MeetPoint
import com.efmesh.app.model.MeetState
import com.efmesh.app.model.MessageAlerts
import com.efmesh.app.model.Place
import com.efmesh.core.radio.ChatMessage
import com.efmesh.core.radio.RadioSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Meet here" wire format (efmesh-app spec/PROTOCOL.md addendum), channel rule, expiry and replace. */
class MeetTest {
    private val N = Samples.NOW
    private val sq = Samples.squadIndex
    private fun msg(id: Int, from: Int, text: String, ageMs: Long, channel: Int = sq, to: Int = RadioSession.BROADCAST, mine: Boolean = false) =
        ChatMessage(id, from, to, channel, text, N - ageMs, mine = mine)
    private fun radioWith(vararg m: ChatMessage) = Samples.readyRadio.copy(messages = m.toList())

    @Test fun formatsTheSpecExamplesExactly() {
        assertEquals("📍 Meet at Sherwood Court (at 9) efm:43.52775,-86.36333", Meet.format(MeetPoint(43.527753, -86.363327, "Sherwood Court", "at 9")))
        assertEquals("📍 Meet at Ranch Arena efm:43.52228,-86.36437", Meet.format(MeetPoint(43.522282, -86.364371, "Ranch Arena")))
        assertEquals("📍 Meet here (at 9) efm:43.52080,-86.36680", Meet.format(MeetPoint(43.5208, -86.3668, null, "at 9")))
        assertEquals("📍 Meet here efm:43.52080,-86.36680", Meet.format(MeetPoint(43.5208, -86.3668)))
        // The pin is U+1F4CD, 4 bytes, no variation selector.
        assertEquals(listOf(0xF0, 0x9F, 0x93, 0x8D), Meet.format(MeetPoint(0.0, 0.0)).toByteArray().take(4).map { it.toInt() and 0xff })
    }

    @Test fun roundTrips() {
        val cases = listOf(MeetPoint(43.52775, -86.36333, "Sherwood Court", "at 9"), MeetPoint(43.52228, -86.36437, "Ranch Arena"),
            MeetPoint(43.5208, -86.3668, null, "after the set"), MeetPoint(-33.86785, 151.20732, "Café Größe", "um 9 ☀️"),
            MeetPoint(0.0, 0.0), MeetPoint(90.0, 180.0, "N"), MeetPoint(-90.0, -180.0, null, "x"))
        for (p in cases) {
            val t = Meet.format(p)
            assertEquals(t, p, Meet.parse(t))
            assertEquals(t, Meet.format(Meet.parse(t)!!))
        }
    }

    @Test fun coordinatesAlwaysHaveFiveDecimalsWhateverTheLocale() {
        val old = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("📍 Meet here efm:43.50000,-86.00001", Meet.format(MeetPoint(43.5, -86.000006)))
        } finally { java.util.Locale.setDefault(old) }
        assertEquals("📍 Meet here efm:0.00000,0.00000", Meet.format(MeetPoint(-0.000001, -0.000004))) // no "-0.00000"
    }

    @Test fun cleansNamesAndNotesToFit() {
        assertEquals("📍 Meet at Center Stage, Wander Whirled efm:43.52000,-86.36000", Meet.format(MeetPoint(43.52, -86.36, "Center Stage (Wander Whirled)")))
        assertEquals("Good Life Entrance, venue, middle", Meet.clean("Good Life Entrance (venue, middle)", Meet.MAX_NAME_BYTES))
        assertEquals("at 9", Meet.clean("  at\n 9  EFM: ", Meet.MAX_NOTE_BYTES))
        assertNull(Meet.clean("   ", Meet.MAX_NOTE_BYTES))
        assertNull(Meet.clean("()", Meet.MAX_NOTE_BYTES))
        // Cut at a character boundary, never inside an emoji or a multi-byte letter.
        val long = Meet.clean("🌲".repeat(20), Meet.MAX_NAME_BYTES)!!
        assertEquals(48, long.toByteArray().size); assertEquals("🌲".repeat(12), long)
        val worst = Meet.format(MeetPoint(-89.99999, -179.99999, "é".repeat(40), "ü".repeat(40)))
        assertEquals(Meet.MAX_BYTES, worst.toByteArray().size)
        assertNotNull(Meet.parse(worst))
        assertTrue(worst.toByteArray().size <= RadioSession.MAX_TEXT_BYTES)
    }

    @Test fun malformedIsAnOrdinaryText() {
        val bad = listOf(
            "Meet at Sherwood Court efm:43.52775,-86.36333",            // no pin
            "📍️ Meet here efm:43.52775,-86.36333",                       // pin + U+FE0F
            "📍 Meet at Sherwood Court efm:43.5277,-86.36333",            // 4 decimals
            "📍 Meet at Sherwood Court efm:43.527753,-86.363327",         // 6 decimals
            "📍 Meet at Sherwood Court efm:91.00000,-86.36333",           // lat out of range
            "📍 Meet at Sherwood Court efm:43.52775,-181.00000",          // lon out of range
            "📍 Meet at Sherwood Court efm:+43.52775,-86.36333",          // plus sign
            "📍 Meet at Sherwood Court efm:043.52775,-86.36333",          // leading zero
            "📍 Meet at Sherwood Court efm:43,52775,-86,36333",           // decimal comma
            "📍 Meet at Sherwood Court efm:43.52775, -86.36333",          // space
            "📍 Meet at Sherwood Court efm:43.52775,-86.36333 ",          // trailing space
            " 📍 Meet at Sherwood Court efm:43.52775,-86.36333",          // leading space
            "📍 Meet at Sherwood Court efm:43.52775,-86.36333 efm:1.00000,1.00000",
            "📍 Meet at  Sherwood Court efm:43.52775,-86.36333",          // double space
            "📍 Meet at efm:43.52775,-86.36333",                          // "at" without a name
            "📍 Meet at Sherwood Court () efm:43.52775,-86.36333",        // empty note
            "📍 Meet at Sherwood (Court) (at 9) efm:43.52775,-86.36333",  // brackets in the name
            "📍 Meet at Efm:x efm:43.52775,-86.36333",                    // tag inside the name
            "📍 Meet at ${"a".repeat(49)} efm:43.52775,-86.36333",        // name over 48 bytes
            "📍 Meet here (${"b".repeat(33)}) efm:43.52775,-86.36333",    // note over 32 bytes
            "📍 meet here efm:43.52775,-86.36333",                        // lower case
            "📍 Meet there efm:43.52775,-86.36333",
            "📍 Meet here\nefm:43.52775,-86.36333",
            "📍 Meet here efm:43.52775,-86.36333\n",
            "📍 Meet here",
            "Meet at the Ranch Arena after?",
            "",
        )
        for (t in bad) assertNull("should not parse: $t", Meet.parse(t))
        assertEquals("Meet at the Ranch Arena after?", Meet.display("Meet at the Ranch Arena after?"))
    }

    @Test fun onlySquadChannelBroadcastsCount() {
        val t = Meet.format(MeetPoint(43.52775, -86.36333, "Sherwood Court"))
        // forest-chat: strangers' pins would spread to everyone.
        assertNull(Meet.active(radioWith(msg(1, 0x22, t, 60_000, channel = Samples.forestIndex)), N))
        // The radio default chat.
        assertNull(Meet.active(radioWith(msg(2, 0x22, t, 60_000, channel = 0)), N))
        // A direct message, even one that says it is on the squad's slot.
        assertNull(Meet.active(radioWith(msg(3, 0x22, t, 60_000, to = Samples.ME)), N))
        // No squad at all.
        assertNull(Meet.active(Samples.freshRadio.copy(messages = listOf(msg(4, 0x22, t, 60_000, channel = 0))), N))
        // The squad chat: yes, with the sender's name.
        val a = Meet.active(radioWith(msg(5, 0x22, t, 60_000)), N)!!
        assertEquals("Sherwood Court", a.point.place); assertEquals("Alex", a.fromName)
        // My own: yes, from "You".
        assertEquals("You", Meet.active(radioWith(msg(6, Samples.ME, t, 60_000, mine = true)), N)!!.fromName)
        // Words shown outside the squad chat stay as sent.
        val forest = msg(7, 0x22, t, 0, channel = Samples.forestIndex)
        assertEquals(t, Meet.shown(forest, radioWith(forest)))
    }

    @Test fun newestReplacesAndSixHoursExpire() {
        val a = msg(1, 0x22, Meet.format(MeetPoint(43.52775, -86.36333, "Sherwood Court")), 50 * 60_000)
        val b = msg(2, 0x33, Meet.format(MeetPoint(43.52228, -86.36437, "Ranch Arena", "at 9")), 10 * 60_000)
        val chat = msg(3, 0x44, "On my way", 5 * 60_000)
        val r = radioWith(a, b, chat)
        assertEquals("Ranch Arena", Meet.active(r, N)!!.point.place)
        assertEquals(MeetState.REPLACED, Meet.state(a, r, N, emptySet()))
        assertEquals(MeetState.ACTIVE, Meet.state(b, r, N, emptySet()))
        assertNull(Meet.state(chat, r, N, emptySet()))
        // Order in the list doesn't matter, the receive time does.
        assertEquals("Ranch Arena", Meet.active(radioWith(b, a), N)!!.point.place)
        // Expires 6 h after it came in (just before: still on).
        assertNotNull(Meet.active(r, b.timeMs + Meet.EXPIRES_MS - 1))
        assertNull(Meet.active(r, b.timeMs + Meet.EXPIRES_MS))
        assertEquals(MeetState.EXPIRED, Meet.state(b, r, b.timeMs + Meet.EXPIRES_MS, emptySet()))
        // An expired newer one doesn't bring the older one back.
        assertNull(Meet.active(r, b.timeMs + 7 * 3600_000))
        // A malformed newer "meet" is an ordinary text and replaces nothing.
        val broken = msg(4, 0x44, "📍 Meet here efm:43.5,-86.3", 60_000)
        assertEquals("Ranch Arena", Meet.active(radioWith(a, b, broken), N)!!.point.place)
    }

    @Test fun doneHidesOnlyThatOne() {
        val a = msg(1, 0x22, Meet.format(MeetPoint(43.52775, -86.36333, "Sherwood Court")), 50 * 60_000)
        val r = radioWith(a)
        val done = setOf(Meet.active(r, N)!!.key)
        assertNull(Meet.active(r, N, done))
        assertEquals(MeetState.DONE, Meet.state(a, r, N, done))
        val b = msg(2, 0x33, Meet.format(MeetPoint(43.52228, -86.36437, "Ranch Arena")), 60_000)
        assertEquals("Ranch Arena", Meet.active(radioWith(a, b), N, done)!!.point.place)
    }

    @Test fun wordsForChatListAndNotification() {
        val t = Meet.format(MeetPoint(43.52775, -86.36333, "Sherwood Court", "at 9"))
        val m = msg(9, 0x22, t, 30_000)
        val r = radioWith(m)
        assertEquals("Meet at Sherwood Court (at 9)", Meet.shown(m, r))
        val alert = MessageAlerts.plan(r, listOf(m)).single()
        assertEquals("Alex" to "Meet at Sherwood Court (at 9)", alert.lines.single())
        // What the notification's text line reads ("who: what" for a squad chat).
        assertEquals("Alex: Meet at Sherwood Court (at 9)", alert.lines.last().let { (who, text) -> "$who: $text" })
        assertEquals("Meet here", Meet.display(Meet.format(MeetPoint(1.0, 2.0))))
        assertEquals("Send to Glowworms: Meet at Sherwood Court?", Meet.question("Glowworms", "Sherwood Court"))
        assertEquals("Send to Glowworms: Meet at this spot?", Meet.question("Glowworms", null))
    }

    @Test fun longPressTakesANearbyUniqueName() {
        val places = Samples.mapPackage.places
        val sherwood = places.first { it.name == "Sherwood Court" }
        assertEquals("Sherwood Court", Meet.nearestName(places, sherwood.lat + 0.0002, sherwood.lon))
        // Repeated names ("Restrooms") never name a spot.
        val restroom = places.first { it.name == "Restrooms" }
        assertTrue(Meet.nearestName(places, restroom.lat, restroom.lon) != "Restrooms")
        // Far from everything: no name ("this spot").
        assertNull(Meet.nearestName(listOf(Place("x", "Lonely", "art", 43.0, -86.0)), 43.01, -86.0))
    }

    @Test fun pinOnTheMapAndWhatTalkBackSays() {
        val r = Samples.meetRadio
        val meet = Meet.active(r, N)!!
        val people = com.efmesh.app.screens.MapPeople(43.5208 to -86.3668, r.squadMembers(N), N, meet = meet)
        val one = org.json.JSONObject(com.efmesh.app.screens.meetGeoJson(com.efmesh.app.screens.meetPins(people))).getJSONArray("features")
        assertEquals(1, one.length())
        assertEquals("Meet: Ranch Arena", one.getJSONObject(0).getJSONObject("properties").getString("label"))
        assertEquals(-86.36437, one.getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates").getDouble(0), 1e-9)
        // While the confirm sheet is open only the point waiting for Send shows, with a question mark.
        val pending = com.efmesh.app.screens.meetPins(people.copy(pendingMeet = MeetPoint(43.52, -86.37)))
        assertEquals(listOf("Meet here?"), pending.map { it.second })
        assertEquals(0, org.json.JSONObject(com.efmesh.app.screens.meetGeoJson(emptyList())).getJSONArray("features").length())
        val map = com.efmesh.app.screens.MapInputs.of(Samples.mapPackage, false)
        val said = com.efmesh.app.screens.mapSummary(map, people, emptySet())
        assertTrue(said, "Meeting point: Meet at Ranch Arena (at 9), from Alex, 4 min ago." in said)
        assertTrue("Meeting point" !in com.efmesh.app.screens.mapSummary(map, people.copy(meet = null), emptySet()))
    }
}
