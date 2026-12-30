// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.screens.HelpStep
import com.efmesh.app.screens.Permission
import com.efmesh.app.screens.PhoneSide
import com.efmesh.app.screens.WhyAction
import com.efmesh.app.screens.joinPhrases
import com.efmesh.app.screens.squadCheckCode
import com.efmesh.app.screens.whySteps
import com.efmesh.app.ui.Kind
import com.efmesh.ble.BluetoothStatus
import com.efmesh.core.rules.Squad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Why can't I talk?": one test per diagnosis in TROUBLESHOOT-AUDIT P2-P5, with the audit's words. */
class WhyTest {
    private val N = Samples.NOW
    private fun why(r: com.efmesh.app.model.RadioView, phone: PhoneSide = PhoneSide()) = whySteps(r, true, N, phone)
    private fun only(r: com.efmesh.app.model.RadioView, phone: PhoneSide = PhoneSide()): HelpStep = why(r, phone).single()
    private fun find(steps: List<HelpStep>, start: String) = steps.single { it.text.startsWith(start) }

    // ---- P2: the phone can't reach the radio

    @Test fun bluetoothOffComesFirst() {
        val s = only(Samples.none, PhoneSide(bluetooth = BluetoothStatus.OFF, bluetoothPermission = Permission.ASK))
        assertEquals("Bluetooth is off on your phone.", s.text); assertEquals("Turn it on in Quick Settings.", s.fix)
        assertEquals(WhyAction.TURN_ON_BLUETOOTH, s.action); assertEquals(Kind.BAD, s.kind)
    }

    @Test fun permissionNotGrantedCanBeAskedAgain() {
        val s = only(Samples.none, PhoneSide(bluetoothPermission = Permission.ASK))
        assertEquals("EF Mesh isn't allowed to use Bluetooth.", s.text); assertEquals(WhyAction.ALLOW_BLUETOOTH, s.action)
        assertTrue(s.fix!!.contains("Nearby devices"))
        assertTrue(only(Samples.none, PhoneSide(bluetoothPermission = Permission.ASK, nearbyDevices = false)).fix!!.contains("Location"))
    }

    @Test fun permissionDeniedForGoodSendsToSettings() {
        val s = only(Samples.none, PhoneSide(bluetoothPermission = Permission.DENIED_FOR_GOOD))
        assertEquals("Allow Nearby devices in Settings, Apps, EF Mesh, Permissions.", s.fix); assertEquals(WhyAction.OPEN_APP_SETTINGS, s.action)
    }

    @Test fun stalePairing() {
        val s = only(Samples.pairingRadio)
        assertEquals("Your phone and radio don't recognise each other any more.", s.text)
        assertTrue(s.fix!!.startsWith("This happens after a radio is reset or updated.")); assertEquals(WhyAction.OPEN_BLUETOOTH_SETTINGS, s.action)
    }

    @Test fun linkLostSaysWhenAndTheLastBattery() {
        val s = only(Samples.lostRadio)
        assertEquals("Your phone lost your radio 4 min ago. Its battery was 78%.", s.text)
        assertEquals("Turn the radio on and keep it close. If it's flat, charge it.", s.fix); assertEquals(WhyAction.CONNECT, s.action)
        // Plugged in (101) or unknown: no battery sentence.
        val plugged = Samples.lostRadio.copy(state = Samples.lostRadio.state.copy(nodes = Samples.lostRadio.state.nodes +
            (Samples.ME to Samples.lostRadio.state.nodes.getValue(Samples.ME).copy(batteryLevel = 101))))
        assertEquals("Your phone lost your radio 4 min ago.", only(plugged).text)
    }

    @Test fun radioNotShowingUpMeansBusyOrOff() {
        for (s in listOf(only(Samples.notShowingRadio), only(Samples.none, PhoneSide(radioNotFound = true)))) {
            assertEquals("Your radio isn't showing up.", s.text)
            assertTrue(s.fix!!.contains("a radio talks to one app at a time")); assertEquals(WhyAction.CONNECT, s.action)
        }
    }

    @Test fun neverConnectedIsTheGenericLine() {
        val s = only(Samples.none)
        assertEquals("Your phone isn't connected to your radio.", s.text); assertEquals(WhyAction.CONNECT, s.action)
    }

    // ---- P3: settings, named

    @Test fun everySettingThatStopsTalkingIsNamed() {
        val s = why(Samples.wrongSettingsRadio)
        val set = s.single { it.action == WhyAction.SET_UP }
        assertEquals("Your radio isn't on the Forest settings, so it can't hear anyone there: wrong radio channel (preset) and it's set up as a relay, not a personal radio.", set.text)
        assertEquals(WhyAction.SET_UP, set.action)
        assertEquals("Tap Set up for Electric Forest. It fixes this in one go and your radio restarts once.", set.fix)
        val fw = s.single { it.text.endsWith("firmware older than 2.7.") }
        assertEquals("Update your radio at efmesh.com/flash with a computer, or ask an EF Mesh volunteer.", fw.fix); assertEquals(WhyAction.UPDATE_FIRMWARE, fw.action)
        // Can't hear anyone: no range or squad guesses on top.
        assertTrue(s.none { it.text.contains("radios nearby") || it.text.contains("hasn't heard") })
    }

    @Test fun freshRadioNamesThePreset() {
        val set = find(why(Samples.freshRadio), "Your radio isn't on the Forest settings")
        assertTrue(set.text.endsWith(": wrong radio channel (preset)."))
    }

    @Test fun phrases() {
        assertEquals("a", joinPhrases(listOf("a"))); assertEquals("a and b", joinPhrases(listOf("a", "b"))); assertEquals("a, b and c", joinPhrases(listOf("a", "b", "c")))
    }

    // ---- P4: range or a different squad

    @Test fun nobodyHeardIsRange() {
        val s = find(why(Samples.outOfRangeRadio), "Your radio hasn't heard any other radio for 15 minutes.")
        assertEquals(Kind.WARN, s.kind); assertTrue(s.fix!!.startsWith("You may be out of range.")); assertEquals(WhyAction.TIPS, s.action)
    }

    @Test fun othersHeardButNotTheSquadIsAMismatch() {
        val s = find(why(Samples.wrongSquadRadio), "Your radio hears 5 radios nearby, but none of them is in your squad.")
        assertTrue(s.fix!!.contains("capitals too: 'Owls' and 'owls' are two different squads"))
        assertTrue(s.fix!!.contains("Here it's Glowworms, check code ${squadCheckCode(Samples.squad)}"))
        assertEquals(WhyAction.SCAN_SQUAD_CODE, s.action)
    }

    @Test fun squadHeardListsTheOnesNotHeard() {
        val s = why(Samples.readyRadio)
        assertEquals("2 from your squad heard recently.", find(s, "2 from your squad").text)
        val robin = find(s, "Robin:")
        assertEquals("Robin: last heard 40 min ago.", robin.text); assertEquals("Their radio may be off, flat or out of range.", robin.fix)
        assertEquals(Kind.INFO, robin.kind); assertNull(robin.action)
    }

    /** G3 through the Why screen: Alex's last packet came on forest-chat, but they were on the squad 10 min ago. */
    @Test fun lastPacketElsewhereStillCountsAsHeard() {
        val r = Samples.readyRadio
        val alex = r.state.nodes.getValue(0x22).let { it.copy(positionChannel = Samples.forestIndex, lastHeardMs = N - 60_000,
            heardOnChannelMs = it.heardOnChannelMs + (Samples.forestIndex to N - 60_000)) }
        val s = why(r.copy(state = r.state.copy(nodes = r.state.nodes + (0x22 to alex))))
        assertTrue(s.any { it.text == "2 from your squad heard recently." })
    }

    @Test fun checkCodeFollowsNameCapitalsAndKey() {
        val k = ByteArray(32) { 9 }
        val a = squadCheckCode(Squad("Owls", k))
        assertEquals(4, a.length); assertEquals(a, a.uppercase())
        assertNotEquals(a, squadCheckCode(Squad("owls", k)))
        assertNotEquals(a, squadCheckCode(Squad("Owls", ByteArray(32) { 8 })))
        assertEquals(a, squadCheckCode(Squad("Owls", k.copyOf())))
    }

    // ---- P5: they can hear me but can't see me

    @Test fun sampleSquad() {
        val s = why(Samples.sampleSquadRadio)
        val st = find(s, "You're on the sample squad.")
        assertEquals("You're on the sample squad. Everyone has its code, so it isn't private.", st.text); assertEquals(WhyAction.SQUAD, st.action)
        assertFalse(s.any { it.text == "You're not in a squad yet." })
    }

    @Test fun locationGoesToAnotherChat() {
        val st = find(why(Samples.positionElsewhereRadio), "Your location goes to")
        assertEquals("Your location goes to the radio default chat instead of your squad.", st.text)
        assertEquals("Tap Set up for Electric Forest to put your squad first.", st.fix); assertEquals(WhyAction.SET_UP, st.action)
    }

    @Test fun squadLocationTurnedOff() {
        val st = find(why(Samples.squadLocationOffRadio), "You've turned off sharing")
        assertEquals(Kind.INFO, st.kind); assertEquals(WhyAction.WHO_CAN_SEE, st.action)
        // Off on purpose: no "radio has no GPS" warning on top.
        assertTrue(why(Samples.squadLocationOffRadio, PhoneSide(location = Permission.ASK)).none { it.text.startsWith("Your squad can't see where you are") })
    }

    @Test fun noGpsAndNoPhoneLocation() {
        val ask = find(why(Samples.readyRadio, PhoneSide(location = Permission.ASK)), "Your squad can't see where you are")
        assertEquals(Kind.WARN, ask.kind); assertEquals(WhyAction.ALLOW_LOCATION, ask.action)
        assertEquals(WhyAction.OPEN_APP_SETTINGS, find(why(Samples.readyRadio, PhoneSide(location = Permission.DENIED_FOR_GOOD)), "Your squad can't see").action)
        // A radio with its own GPS doesn't need the phone's location.
        val gps = Samples.readyRadio.copy(state = Samples.readyRadio.state.copy(snapshot = Samples.ready.copy(position = Samples.ready.position.toBuilder()
            .setGpsMode(org.meshtastic.proto.ConfigProtos.Config.PositionConfig.GpsMode.ENABLED).build())))
        assertTrue(why(gps, PhoneSide(location = Permission.ASK)).none { it.text.startsWith("Your squad can't see") })
    }

    // ---- unchanged parts

    @Test fun undeliveredHasResend() {
        assertEquals(WhyAction.RESEND, find(why(Samples.dmNotDeliveredRadio), "1 message wasn't delivered.").action)
    }

    @Test fun everyProblemHasOneButtonAndPlainWords() {
        val all = listOf(Samples.none, Samples.pairingRadio, Samples.lostRadio, Samples.notShowingRadio, Samples.wrongSettingsRadio, Samples.outOfRangeRadio,
            Samples.wrongSquadRadio, Samples.sampleSquadRadio, Samples.positionElsewhereRadio, Samples.squadLocationOffRadio, Samples.readyRadio, Samples.freshRadio)
            .flatMap { why(it, PhoneSide(location = Permission.ASK)) } + why(Samples.none, PhoneSide(bluetooth = BluetoothStatus.OFF))
        for (s in all) {
            if (s.kind == Kind.BAD) assertTrue("button for: ${s.text}", s.action != null)
            for (j in listOf("node", "PSK", "MQTT", "hop", "GATT", "status"))
                assertFalse("$j in: ${s.text} ${s.fix}", (s.text + " " + (s.fix ?: "")).contains(j, ignoreCase = true))
        }
    }

    // ---- UX-4 W4-1: the page leads with the problem; passed checks fold; "Why?" opens on its own card

    @Test fun problemComesFirstAndPassedChecksFold() {
        val (shown, fine) = com.efmesh.app.screens.whyLayout(why(Samples.squadLocationOffRadio))
        assertEquals("You've turned off sharing your location with your squad.", shown.first().text)
        assertTrue(fine.isNotEmpty()); assertTrue(fine.all { it.kind == Kind.GOOD }); assertTrue(shown.none { it.kind == Kind.GOOD })
        assertEquals("Everything else looks fine (${fine.size})", com.efmesh.app.screens.fineWords(fine.size, true))
        // Problems before worth-fixing before information, whatever order the steps came in.
        val (mixed, _) = com.efmesh.app.screens.whyLayout(why(Samples.wrongSettingsRadio))
        val ranks = mixed.map { listOf(Kind.BAD, Kind.WARN, Kind.INFO).indexOf(it.kind) }
        assertEquals(ranks.sorted(), ranks)
    }

    @Test fun allFineIsOneFoldedRow() {
        val (shown, fine) = com.efmesh.app.screens.whyLayout(why(Samples.readyRadio.copy(messages = emptyList())))
        assertTrue(shown.none { it.kind == Kind.GOOD }); assertTrue(fine.size >= 3); assertEquals("Everything looks fine (${fine.size})", com.efmesh.app.screens.fineWords(fine.size, false))
    }

    @Test fun whyLinkOpensOnItsOwnCard() {
        val steps = whySteps(Samples.broadcastStatesRadio, true, N, PhoneSide(location = Permission.ASK))
        val (shown, _) = com.efmesh.app.screens.whyLayout(steps, com.efmesh.app.screens.WhyFocus.NOT_REPEATED)
        assertTrue(shown.first().text.startsWith("No radio nearby repeated"))
        // Without the link the warning comes first, as usual.
        assertEquals(Kind.WARN, com.efmesh.app.screens.whyLayout(steps).first.first().kind)
        val (dm, _) = com.efmesh.app.screens.whyLayout(why(Samples.dmNotDeliveredRadio), com.efmesh.app.screens.WhyFocus.NOT_DELIVERED)
        assertEquals("1 message wasn't delivered.", dm.first().text)
    }

    @Test fun titleSaysHearOrSee() = assertEquals("Why can't my squad hear or see me?", com.efmesh.app.screens.WHY_TITLE)
}
