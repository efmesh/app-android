// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.AppModel
import com.efmesh.app.model.MapLayers
import com.efmesh.app.model.PhoneFixGate
import com.efmesh.app.model.PlainWords
import com.efmesh.app.model.RadioView
import com.efmesh.app.model.Route
import com.efmesh.app.model.SharedTables
import com.efmesh.app.model.shouldReconnectOnLaunch
import com.efmesh.app.screens.MapPeople
import com.efmesh.app.screens.autoShortName
import com.efmesh.app.screens.canSend
import com.efmesh.app.screens.composerCounter
import com.efmesh.app.screens.composerNote
import com.efmesh.app.screens.friendCardLines
import com.efmesh.app.screens.inviteShare
import com.efmesh.app.screens.nameToSave
import com.efmesh.app.screens.nameValid
import com.efmesh.app.screens.shortNameInput
import com.efmesh.app.screens.suggestName
import com.efmesh.app.ui.setupStep
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.NodeEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.meshtastic.proto.ConfigProtos.Config
import java.io.File

/** The Android items of efmesh-app docs/PARITY-REVIEW.md section 5 that live in the app, and the Lead decisions after it. */
class ParityAppTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun tearDown() { scope.cancel() }
    private val specDir = File(System.getProperty("efmesh.specDir") ?: "../../efmesh-app/spec")
    private val mapDir = File(System.getProperty("efmesh.mapDir") ?: "../../efmesh-app/map/package")

    // ---------------------------------------------------------------- shared tables (S11, S34)

    @Test fun nameSuggestionsComeFromTheSharedTableAndMatchItsVectors() {
        val j = JSONObject(File(specDir, "name-suggestions.json").readText())
        assertEquals((0 until j.getJSONArray("first").length()).map { j.getJSONArray("first").getString(it) }, SharedTables.NAME_FIRST)
        assertEquals((0 until j.getJSONArray("second").length()).map { j.getJSONArray("second").getString(it) }, SharedTables.NAME_SECOND)
        val v = j.getJSONArray("vectors")
        for (i in 0 until v.length()) {
            val c = v.getJSONObject(i)
            assertEquals(c.toString(), c.getString("suggestion"), suggestName("Meshtastic 9f2a", c.getLong("node").toInt()))
        }
    }

    @Test fun placeKindWordsComeFromTheSharedTable() {
        val kinds = JSONObject(File(mapDir, "place-kinds.json").readText()).getJSONObject("kinds")
        for (k in kinds.keys()) {
            assertEquals(k, kinds.getJSONObject(k).getString("words"), MapLayers.kindWords(k))
            assertEquals(k, kinds.getJSONObject(k).getString("group"), MapLayers.groupOf(k))
        }
        assertEquals("Drinking water", MapLayers.kindWords("water"))
        assertEquals("Harm reduction (End Overdose)", MapLayers.kindWords("harm_reduction"))
        assertEquals("Showers, water and toilets", MapLayers.kindWords("pod"))
        assertEquals("Food truck", MapLayers.kindWords("food_truck"))
    }

    // ---------------------------------------------------------------- B3, B4, S10, S12: names

    @Test fun namesFollowTheRadiosByteLimits() {
        assertTrue(nameValid("Alexandria Wolfgang Long", "AWL")) // 24 bytes
        assertFalse("25 bytes: the firmware would cut it", nameValid("Alexandria Wolfgang Longn", "AWL"))
        assertEquals("Ren", autoShortName("Renée")); assertTrue(nameValid("Renée", autoShortName("Renée")))
        assertEquals("Ren", shortNameInput("Renée")); assertEquals("ab", shortNameInput("ab"))
        assertEquals("Alex", autoShortName("Alex")); assertEquals("MJ", autoShortName("Mary-Jane"))
        assertEquals("Sunny Owl" to "SO", nameToSave(" Sunny Owl ", ""))
    }

    // ---------------------------------------------------------------- B21, B22: phone position

    @Test fun onlyPreciseFixesAtMostEvery30sOr50m() {
        val g = PhoneFixGate()
        assertFalse("no accuracy", g.take(43.52, -86.36, null, 0))
        assertFalse("approximate (network or coarse)", g.take(43.52, -86.36, 1500f, 0))
        assertTrue(g.take(43.52, -86.36, 12f, 0))
        assertFalse("10 s later, 11 m away", g.take(43.5201, -86.36, 12f, 10_000))
        assertTrue("60 m away", g.take(43.5206, -86.36, 12f, 15_000))
        assertTrue("30 s later", g.take(43.5206, -86.36, 12f, 45_000))
    }

    @Test fun phoneFixesOnlyForRadiosWithoutTheirOwnGps() {
        fun snap(m: Config.PositionConfig.GpsMode) = Samples.ready.copy(position = Config.PositionConfig.newBuilder().setGpsMode(m).build())
        assertFalse(PhoneFixGate.radioWantsPhoneFix(snap(Config.PositionConfig.GpsMode.ENABLED)))
        assertTrue(PhoneFixGate.radioWantsPhoneFix(snap(Config.PositionConfig.GpsMode.DISABLED)))
        assertTrue(PhoneFixGate.radioWantsPhoneFix(snap(Config.PositionConfig.GpsMode.NOT_PRESENT)))
    }

    // ---------------------------------------------------------------- B15: reconnect on launch

    @Test fun reconnectsToTheRememberedRadioOnceOnLaunch() {
        assertTrue(shouldReconnectOnLaunch(true, Route.MAIN, Link.Idle, false, true, "AA:BB", false))
        assertFalse("once", shouldReconnectOnLaunch(true, Route.MAIN, Link.Idle, false, true, "AA:BB", true))
        assertFalse("first run", shouldReconnectOnLaunch(false, Route.WELCOME, Link.Idle, false, true, "AA:BB", false))
        assertFalse("already connecting", shouldReconnectOnLaunch(true, Route.MAIN, Link.Connecting(1), false, true, "AA:BB", false))
        assertFalse("demo", shouldReconnectOnLaunch(true, Route.MAIN, Link.Idle, true, true, "AA:BB", false))
        assertFalse("Bluetooth off", shouldReconnectOnLaunch(true, Route.MAIN, Link.Idle, false, false, "AA:BB", false))
        assertFalse("no radio yet", shouldReconnectOnLaunch(true, Route.MAIN, Link.Idle, false, true, "", false))
    }

    // ---------------------------------------------------------------- S29, S30, B36, S31, B35: chat

    @Test fun composerCounterFrom150AndSendOnlyWhenReady() {
        assertNull(composerCounter(149)); assertEquals("50 letters left", composerCounter(150)); assertEquals("Too long: remove 3", composerCounter(203))
        val ready = Samples.readyRadio
        assertTrue(canSend(ready, "hi"))
        assertFalse("still reading the radio", canSend(ready.copy(link = Link.Downloading), "hi"))
        assertFalse(canSend(ready.copy(link = Link.Idle), "hi"))
        assertNull(composerNote(ready))
        assertEquals(true to "Radio not connected", composerNote(ready.copy(link = Link.Idle)))
        assertEquals(false to "Reading your radio…", composerNote(ready.copy(link = Link.Downloading)))
    }

    @Test fun notDeliveredSaysTheRadiosReason() {
        assertEquals("The radio was busy; send it again.", PlainWords.notDelivered("the radio was busy; send it again"))
        assertEquals("No way to reach them right now. Try again from higher up or closer to a stage.", PlainWords.notDelivered("no way to reach them right now"))
        assertEquals("Try again from higher up or closer to a stage.", PlainWords.notDelivered(null))
    }

    // ---------------------------------------------------------------- S39, S40: friend card

    @Test fun friendCardSaysLastHeardAndMayHaveMoved() {
        val n = Samples.readyRadio.squadMembers(Samples.NOW)
        val robin = n.first { it.name == "Robin" } // spot 40 min old
        val alex = n.first { it.name == "Alex" }
        val people = MapPeople(43.5208 to -86.3668, n, Samples.NOW)
        val r = friendCardLines(robin, people, null)
        assertEquals("Last heard 40 min ago", r[1]); assertEquals("This spot is 40 min old. They may have moved.", r[2])
        assertEquals(2, friendCardLines(alex, people, null).size)
        val noFix = friendCardLines(robin, people.copy(you = null), null)
        assertEquals("no phone fix: no distance, but their spot's age stays", listOf("Last heard 40 min ago", "This spot is 40 min old. They may have moved."), noFix)
        val kai = n.first { it.name == "Kai" }
        assertEquals("No location from them yet.", friendCardLines(kai, people, null)[0])
    }

    // ---------------------------------------------------------------- S16, B31, B37, B13, S7

    @Test fun inviteShareIsASentenceWithTheLink() {
        assertEquals("Join Glowworms" to "Join my squad on EF Mesh: https://x", inviteShare("Glowworms", "https://x"))
    }

    @Test fun squadListIsMostRecentlyHeardFirst() {
        val nodes = Samples.readyRadio.state.nodes + (0x55 to Samples.friend(0x55, "Aaron", "AA", null, Samples.NOW - 30 * 60_000))
        val v = Samples.readyRadio.copy(state = Samples.readyRadio.state.copy(nodes = nodes))
        assertEquals(listOf("Alex", "Kai", "Aaron", "Robin"), v.squadMembers(Samples.NOW).map { it.name })
    }

    @Test fun meetDoneIsSavedInSettings() {
        val m = AppModel(null, scope, uplinkAvailable = false)
        m.markMeetDone("1:2:3"); m.markMeetDone("4:5:6")
        assertEquals(setOf("1:2:3", "4:5:6"), m.settings.meetDone)
        repeat(60) { m.markMeetDone("k$it") }
        assertEquals("bounded", com.efmesh.app.model.MEET_DONE_KEPT, m.settings.meetDone.size)
        assertTrue("newest kept", "k59" in m.settings.meetDone)
    }

    @Test fun bleReadsWait30s() { assertEquals(30_000L, com.efmesh.ble.BleTransport.READ_TIMEOUT_MS) }

    @Test fun settingUpStepsFollowTheLink() {
        assertEquals(0, setupStep(Link.Ready)); assertEquals(1, setupStep(Link.Lost("x", 1, 2000))); assertEquals(1, setupStep(Link.Connecting(1)))
        assertEquals(2, setupStep(Link.Downloading))
    }

    @Suppress("unused") private fun unusedKeepsImports(v: RadioView, n: NodeEntry) = v to n
}
