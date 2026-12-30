// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.efmesh.app.model.Conversation
import com.efmesh.app.screens.ConnectingScreen
import com.efmesh.app.screens.ConversationScreen
import com.efmesh.app.screens.LayerChips
import com.efmesh.app.screens.MapInputs
import com.efmesh.app.screens.MapPeople
import com.efmesh.app.screens.MapTab
import com.efmesh.app.screens.NameScreen
import com.efmesh.app.screens.PrivacyPart
import com.efmesh.app.screens.PrivacyScreen
import com.efmesh.app.screens.RadioPill
import com.efmesh.app.screens.ScanScreen
import com.efmesh.app.screens.SquadTab
import com.efmesh.app.screens.UplinkRow
import com.efmesh.app.screens.mapSummary
import com.efmesh.app.ui.EfTheme
import com.efmesh.app.ui.Motion
import com.efmesh.app.ui.Palette
import com.efmesh.ble.BluetoothStatus
import com.efmesh.ble.FoundRadio
import com.efmesh.core.radio.Delivery
import com.efmesh.core.radio.Link
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * TalkBack-facing facts that ScreenshotTest's generic checks can't know: what the map says, which status lines are
 * live regions, labels on icon-only and repeated buttons, the switch and radio-button semantics, reduce motion, and
 * the contrast fixes (docs/A11Y-ANDROID.md). Renders with Paparazzi but writes no images.
 */
class A11yTest {
    private val a11y = A11yAudit.Collector()
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.NEXUS_5, theme = "android:Theme.Material.Light.NoActionBar", showSystemUi = false,
        snapshotHandler = A11yAudit.NoImages, renderExtensions = setOf(a11y))

    private val r = Samples.readyRadio
    private val n = Samples.NOW
    private val map = MapInputs.of(Samples.mapPackage, false).copy(styleJson = null)
    private val people = MapPeople(43.5208 to -86.3668, r.squadMembers(n), n)

    private fun render(night: Boolean = false, content: @Composable () -> Unit): A11yAudit.Report {
        a11y.last = null
        paparazzi.snapshot { CompositionLocalProvider(LocalInspectionMode provides true) { EfTheme(night) { content() } } }
        return checkNotNull(a11y.last)
    }

    @Test fun mapAnnouncesASummaryAsTheTabHeading() {
        val rep = render { MapTab(map, people, emptySet(), {}, {}) }
        val summary = rep.merged.single { it.label.startsWith("Festival map") }
        assertTrue(summary.heading)
        assertTrue(summary.label, "You are on the map." in summary.label)
        for (f in people.squad.filter { it.latitude != null }) assertTrue(f.name, f.name in summary.label)
        assertTrue("Nearest" in summary.label && "Squad tab" in summary.label)
        // Places and friends are reachable without the map: Nearest buttons and the squad strip are their own controls.
        for (w in listOf("Nearest water", "Nearest toilets", "Nearest medical")) assertTrue(w, rep.find(w).any { it.actionable && it.role == Role.Button })
        for (f in people.squad) assertTrue(f.name, rep.merged.any { it.actionable && it.label.startsWith("${f.name}, ") })
    }

    @Test fun mapSummaryWords() {
        assertTrue("Your location isn't on the map." in mapSummary(map, people.copy(you = null), emptySet()))
        assertTrue("Your squad is hidden on the map." in mapSummary(map, people, setOf(com.efmesh.app.model.MapLayers.SQUAD)))
        val one = people.copy(squad = people.squad.filter { it.latitude != null }.take(1))
        assertTrue(mapSummary(map, one, emptySet()), "1 friend on the map: " in mapSummary(map, one, emptySet()))
    }

    @Test fun layerChipsSayShownOrHidden() {
        val rep = render { LayerChips(setOf("camping"), {}) }
        assertEquals("hidden", rep.find("Camping").single().state)
        assertEquals("shown", rep.find("Stages").single().state)
    }

    @Test fun radioPillIsLive() {
        for (link in listOf(Link.Ready, Link.Lost("out of reach", 2, 4000))) {
            val rep = render { RadioPill(r.copy(link = link)) {} }
            assertTrue(link.toString(), rep.merged.single { it.actionable }.live)
        }
    }

    @Test fun connectingTitleIsLive() {
        val rep = render { ConnectingScreen("Keep your radio close.", null, {}, "Meshtastic 9f2a") }
        assertTrue(rep.live.map { it.label }.toString(), rep.live.any { it.heading && it.label.startsWith("Connecting") })
        assertTrue(rep.live.any { "Keep your radio close." in it.label })
    }

    @Test fun savedToYourRadioIsLive() {
        val rep = render { PrivacyScreen(r, true, false, "Saved to your radio.", { _, _ -> }, {}, savedIn = PrivacyPart.SQUAD) {} }
        assertTrue(rep.live.any { "Saved to your radio." in it.label })
        // Choices are radio buttons in a group, one stop each with the words.
        assertTrue(rep.merged.any { it.role == Role.RadioButton && it.label == "Exact spot" })
    }

    /** Lead decision after UX-4: Who can see where I am is the squad's three choices plus one sharing switch. */
    @Test fun whoCanSeeIsThreeChoicesAndOneSwitch() {
        val rep = render { PrivacyScreen(r, true, false, null, { _, _ -> }, {}, onBack = {}) }
        assertEquals(3, rep.merged.count { it.role == Role.RadioButton })
        assertEquals(listOf(com.efmesh.app.screens.SHARING_TITLE), rep.merged.filter { it.role == Role.Switch }.map { it.label })
    }

    @Test fun phoneUplinkRowIsOneSwitchInAdvanced() {
        val rep = render { com.efmesh.app.screens.AdvancedScreen(r, com.efmesh.app.ui.ThemeMode.AUTO, {}, true, {}, true, {}, false, {}, "", false, {}, {}, {}, {}, {},
            uplinkStatus = "connected", uplink = UplinkRow.SHOWN) }
        assertTrue(rep.merged.filter { it.role == Role.Switch }.any { it.label == com.efmesh.app.screens.UPLINK_TITLE })
    }

    @Test fun deliveryIsAnnouncedOnlyWhenItChanges() {
        // On opening the chat nothing extra is said; the announcer has no words.
        val rep = render { ConversationScreen(r, Conversation.OnChannel(Samples.squadIndex), n, "", {}, {}, {}) }
        assertTrue(rep.live.none { it.label.startsWith("Your message") })
        assertTrue(rep.merged.any { it.label == "Send" && it.actionable })
        assertTrue(rep.merged.any { it.label == "Back to messages" && it.actionable })
        // The delivery words used by the announcer exist for every state.
        for (d in Delivery.entries) assertTrue(d.name, com.efmesh.app.model.PlainWords.delivery(d).isNotBlank())
    }

    @Test fun scanSaysHowManyRadiosItFound() {
        val rep = render { ScanScreen(listOf(FoundRadio("Meshtastic 9f2a", "00:00:00:00:9f:2a", -52, null)), BluetoothStatus.ON, false, {}, {}) }
        assertTrue(rep.live.any { it.label == "1 radio found" })
        assertTrue(rep.merged.any { it.role == Role.Button && it.label.startsWith("Code 9 f 2 a") })
    }

    @Test fun useSuggestedNameChipIs48dp() {
        val rep = render { NameScreen("", "", {}, {}, false, {}, {}, withSetup = true, suggestion = "Sunny Owl") }
        val chip = rep.find("Use Sunny Owl").single { it.actionable }
        assertTrue("${chip.widthDp}x${chip.heightDp}", chip.heightDp >= 48f && chip.widthDp >= 48f)
        // UX-4 T1: the suggestion is the main button while the field is empty; keeping the radio's name is the quiet one.
        assertTrue(rep.find("Keep my radio's name").any { it.actionable })
        assertTrue(rep.find("Continue").none { it.actionable })
    }

    @Test fun squadButtonsNameTheFriendAndDotsAreSilent() {
        val rep = render { SquadTab(r, n, {}, {}, {}, {}, {}, {}) }
        val friend = r.squadMembers(n).first { it.latitude != null }
        assertTrue(rep.merged.any { it.actionable && it.label == "Message ${friend.name}" })
        assertTrue(rep.merged.any { it.actionable && it.label == "Find ${friend.name} on the map" })
        // The letter in the coloured dot isn't read before the name.
        assertTrue(rep.merged.none { it.label == friend.name.take(1).uppercase() })
    }

    @Test fun reduceMotionFollowsTheAnimatorScale() {
        assertTrue(Motion.reduced(0f))
        assertFalse(Motion.reduced(1f))
        assertFalse(Motion.reduced(0.5f))
    }

    @Test fun contrastOfThemePairs() {
        // Same formula as WCAG 2.x; the full table is in docs/A11Y-ANDROID.md.
        for (night in listOf(false, true)) {
            val p = Palette(night)
            for ((name, fg, bg, min) in listOf(
                Quad("text/background", p.text, p.background, 4.5), Quad("text/card", p.text, p.card, 4.5),
                Quad("secondary/background", p.secondary, p.background, 4.5), Quad("secondary/card", p.secondary, p.card, 4.5),
                Quad("accent/background", p.accent, p.background, 4.5), Quad("accent/card", p.accent, p.card, 4.5),
                Quad("onAccent/accent", p.onAccent, p.accent, 4.5), Quad("good/card", p.good, p.card, 4.5),
                Quad("warn/card", p.warn, p.card, 4.5), Quad("warn/background", p.warn, p.background, 4.5),
                Quad("bad/card", p.bad, p.card, 4.5), Quad("you/background", p.you, p.background, 3.0),
            )) assertTrue("$name night=$night ${contrast(fg, bg)}", contrast(fg, bg) >= min)
            // Faded (stale) friend dots: the letter stays readable on the faded colour.
            for (c in com.efmesh.app.screens.SQUAD_COLORS) {
                val faded = c.copy(alpha = 0.4f).compositeOver(p.background)
                assertTrue("stale initial night=$night $c ${contrast(p.staleInitial(true), faded)}", contrast(p.staleInitial(true), faded) >= 4.5)
            }
        }
    }

    private data class Quad(val a: String, val b: androidx.compose.ui.graphics.Color, val c: androidx.compose.ui.graphics.Color, val d: Double)
    private fun androidx.compose.ui.graphics.Color.compositeOver(bg: androidx.compose.ui.graphics.Color) =
        androidx.compose.ui.graphics.Color(red * alpha + bg.red * (1 - alpha), green * alpha + bg.green * (1 - alpha), blue * alpha + bg.blue * (1 - alpha))
    private fun contrast(a: androidx.compose.ui.graphics.Color, b: androidx.compose.ui.graphics.Color): Double {
        fun ch(v: Float) = if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        fun lum(c: androidx.compose.ui.graphics.Color) = 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
        val (x, y) = lum(a) to lum(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }
}
