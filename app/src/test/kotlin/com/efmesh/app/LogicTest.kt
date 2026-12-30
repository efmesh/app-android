// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.MapLayers
import com.efmesh.app.model.PlainWords
import com.efmesh.app.model.MapPackage
import com.efmesh.app.model.Place
import com.efmesh.app.model.Settings
import org.json.JSONObject
import com.efmesh.app.model.searchPlaces
import com.efmesh.app.screens.UPLINK_RADIO_WIFI
import com.efmesh.app.screens.UPLINK_REPORTS_OFF
import com.efmesh.app.screens.UPLINK_TITLE
import com.efmesh.app.screens.UPLINK_WHAT
import com.efmesh.app.screens.UplinkRow
import com.efmesh.app.screens.uplinkRow
import com.efmesh.app.screens.uplinkWords
import com.efmesh.app.screens.autoShortName
import com.efmesh.app.screens.saveFailedWords
import com.efmesh.app.screens.whySteps
import com.efmesh.app.ui.Kind
import com.efmesh.app.ui.SunClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class LogicTest {
    /** Phone uplink row: hidden in builds without it, a note (no toggle) when the radio is on Wi-Fi, else the toggle. */
    @Test fun uplinkRowFollowsBuildAndRadioWifi() {
        assertEquals(UplinkRow.HIDDEN, uplinkRow(false, Samples.readyRadio))
        assertEquals(UplinkRow.HIDDEN, uplinkRow(false, Samples.wifiRadio))
        assertEquals(UplinkRow.SHOWN, uplinkRow(true, Samples.readyRadio))
        assertEquals(UplinkRow.RADIO_WIFI, uplinkRow(true, Samples.wifiRadio))
        // Not read yet / no radio: the phone setting still shows (it is the phone's, not the radio's).
        assertEquals(UplinkRow.SHOWN, uplinkRow(true, Samples.none))
        // Wi-Fi on with no network name isn't "set up on Wi-Fi" (efmesh-setup checker wifiSet).
        val noSsid = Samples.readyRadio.copy(state = Samples.readyRadio.state.copy(snapshot = Samples.ready.copy(
            network = org.meshtastic.proto.ConfigProtos.Config.NetworkConfig.newBuilder().setWifiEnabled(true).build())))
        assertEquals(UplinkRow.SHOWN, uplinkRow(true, noSsid))
    }

    /** Plain words (PRODUCT rule 1): no MQTT/uplink/proxy jargon in the toggle and its explanation; says what goes and what never does. */
    @Test fun uplinkWordsArePlain() {
        for (t in listOf(UPLINK_TITLE, UPLINK_WHAT, UPLINK_RADIO_WIFI, UPLINK_REPORTS_OFF))
            for (j in listOf("MQTT", "uplink", "proxy", "node", "mesh", "channel")) assertFalse("$j in: $t", t.contains(j, ignoreCase = true))
        // W4-2: the same true sentence as everywhere else, no "over Wi-Fi" for a radio without it.
        assertTrue(UPLINK_WHAT.contains(PlainWords.NEVER_SENT) && UPLINK_WHAT.contains(PlainWords.FOREST_PUBLIC)); assertFalse(UPLINK_WHAT.contains("Wi-Fi"))
        assertEquals("Your radio sends this over its own Wi-Fi.", UPLINK_RADIO_WIFI)
    }

    /** Advanced shows what the uplink is doing; every off reason has words. */
    @Test fun uplinkStatusWords() {
        for (r in com.efmesh.core.mqtt.OffReason.entries) assertTrue(uplinkWords(com.efmesh.core.mqtt.UplinkStatus.Off(r)).startsWith("off ("))
        assertEquals("retrying in 4 s", uplinkWords(com.efmesh.core.mqtt.UplinkStatus.Waiting("x", 3_200)))
        assertEquals("connected", uplinkWords(com.efmesh.core.mqtt.UplinkStatus.Connected))
    }

    /** The setting survives restarts and is on by default (owner: on, opt-out). */
    @Test fun phoneUplinkSettingDefaultsOn() {
        val st = Settings(null)
        assertTrue(st.phoneUplink); st.phoneUplink = false; assertFalse(st.phoneUplink)
    }

    private val pkg get() = Samples.mapPackage

    @Test fun packageLoadsYearAndSearchIndex() {
        assertEquals("2026", pkg.year); assertTrue("2027" in pkg.years)
        assertTrue(pkg.places.size > 200)
        assertTrue("no efmap:// left", !pkg.styleDay.contains("efmap://") && !pkg.styleNight.contains("efmap://"))
        assertTrue(pkg.styleDay.contains(Samples.mapDir.toURI().toString() + "years/2026/features.geojson"))
        assertTrue("attribution names OSM and the festival map", pkg.attribution.contains("OpenStreetMap") && pkg.attribution.contains("Electric Forest"))
        assertTrue(pkg.defaultHidden.isEmpty())
    }

    @Test fun searchUsesTheIndex() {
        assertEquals("Tripolee", searchPlaces(pkg.places, "tripo").first().name)
        assertTrue(searchPlaces(pkg.places, "  ").isEmpty())
        // Repeated names: nearest to you first.
        val you = 43.5208 to -86.3668
        val r = searchPlaces(pkg.places, "restroom", you).filter { it.kind == "restroom" }
        assertTrue(r.size > 10)
        fun d(p: Place) = (p.lat - you.first) * (p.lat - you.first) + ((p.lon - you.second) * 0.73).let { it * it }
        assertTrue(d(r.first()) <= d(r.last()))
        assertEquals("toilets", r.first().group)
    }

    @Test fun chipsAreTheOwnerListAndMatchStyleGroups() {
        assertEquals(listOf("Stages", "Water", "Medical", "Toilets", "Food", "Info", "Camping", "Art", "Gates", "Transport", "Squad"), MapLayers.CHIPS.map { it.label })
        val style = JSONObject(pkg.styleDay)
        val ids = style.getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }
        val groups = style.getJSONObject("metadata").getJSONObject("efmap:groups")
        for (c in MapLayers.CHIPS) {
            val layers = MapLayers.layersFor(c, ids)
            assertTrue("${c.label} switches some layers", layers.isNotEmpty())
            if (c.key != MapLayers.SQUAD) {
                val g = groups.getJSONObject(c.key)
                assertEquals(c.label, g.getString("chip"))
                val listed = g.getJSONArray("layers").let { a -> (0 until a.length()).map { a.getString(it) } }
                assertEquals("${c.key} = the package's group", listed.sorted(), layers.sorted())
            } else assertEquals(listOf("squad-dot", "squad-initial", "squad-label"), layers)
        }
        // Every festival group in the style has a chip (no orphan group except the unshipped overlay).
        assertEquals(groups.keys().asSequence().filter { it != "overlay" }.toSet(), MapLayers.CHIPS.map { it.key }.filter { it != MapLayers.SQUAD }.toSet())
    }

    @Test fun placeCardWordsAndApproximate() {
        val low = pkg.places.first { it.confidence == "low" }
        assertTrue(low.approximate)
        assertFalse(pkg.places.first { it.confidence == "high" }.approximate)
        assertEquals("Drinking water", MapLayers.kindWords("water"))
        val f = MapPackage.placeFromFeature(JSONObject().put("id", "x").put("name", "Venue").put("category", "venue").put("confidence", "low"), 43.5, -86.3)!!
        assertEquals("stages", f.group); assertTrue(f.approximate); assertEquals("Festival grounds", f.kindWords)
    }

    @Test fun nearestQuickButtons() {
        val you = 43.5208 to -86.3668
        for ((label, cats) in com.efmesh.app.model.NEAREST) {
            val n = com.efmesh.app.model.nearestPlace(pkg.places, cats, you)
            assertTrue("$label found", n != null && n.kind in cats)
            assertTrue(pkg.places.filter { it.kind in cats }.all { (it.lat - you.first) * (it.lat - you.first) + ((it.lon - you.second) * 0.73).let { d -> d * d } >=
                (n!!.lat - you.first) * (n.lat - you.first) + ((n.lon - you.second) * 0.73).let { d -> d * d } })
        }
    }

    @Test fun hiddenLayersAreRemembered() {
        val st = Settings(null)
        assertEquals(null, st.hiddenLayers)
        st.hiddenLayers = setOf("toilets", "camping")
        assertEquals(setOf("camping", "toilets"), st.hiddenLayers)
        st.hiddenLayers = emptySet()
        assertEquals(emptySet<String>(), st.hiddenLayers)
    }

    @Test fun demoIsALabelledFakeSquad() {
        val d = com.efmesh.app.model.Demo.radio(Samples.NOW)
        assertTrue(d.isEfReady(true)); assertEquals("Glowworms", d.squad?.second?.name)
        assertEquals(3, d.squadMembers(Samples.NOW).size); assertTrue(d.messages.isNotEmpty())
        assertEquals("Demo radio", d.radioName)
    }

    @Test fun radioCodes() {
        assertEquals("9f2a", PlainWords.radioCode("Meshtastic 9f2a")); assertEquals("51c0", PlainWords.radioCode("T-Echo_51C0"))
        assertEquals("7731", PlainWords.radioCode("Alex's radio", "00:00:00:00:77:31")); assertEquals(null, PlainWords.radioCode("Alex's radio"))
        assertTrue(PlainWords.isFactoryName("Meshtastic 9f2a")); assertFalse(PlainWords.isFactoryName("Alex's radio"))
        assertEquals("Your radio (9f2a)", PlainWords.radioLabel("Meshtastic 9f2a")); assertEquals("Your radio", PlainWords.radioLabel(null))
    }

    /** A friend's full code: one plan holds the Forest settings and the squad, so it goes in one transaction (UX F05). */
    @Test fun friendsCodeIsOnePlan() {
        val link = com.efmesh.core.rules.SquadRules.buildEfSetupUrl(Samples.squad)
        val squads = com.efmesh.core.rules.SquadRules.squadsFromLink(link).squads
        assertEquals("Glowworms", squads.single().name)
        val w = Samples.freshRadio.plan(squads.single(), true)!!.writes
        assertTrue(w.any { it.hasSetConfig() }); assertTrue(w.any { it.hasSetChannel() && it.setChannel.settings.name == "Glowworms" })
    }

    @Test fun shortNames() {
        assertEquals("SO", autoShortName("Sunny Owl"))
        assertEquals("alex", autoShortName("alexandra")) // case kept: short names show as the radio has them (Lead decision)
        assertEquals("abcd", autoShortName("a b c d e"))
    }

    @Test fun nightAtForest() {
        val z = ZoneId.of("America/Detroit")
        assertTrue(SunClock.isNight(ZonedDateTime.of(2026, 6, 25, 23, 30, 0, 0, z)))
        assertFalse(SunClock.isNight(ZonedDateTime.of(2026, 6, 25, 14, 0, 0, 0, z)))
        assertTrue(SunClock.isNight(ZonedDateTime.of(2026, 6, 26, 4, 0, 0, 0, z)))
    }

    @Test fun whyStepsFromLiveRadio() {
        assertEquals(Kind.BAD, whySteps(Samples.none, true, Samples.NOW).single().kind)
        val s = whySteps(Samples.readyRadio, true, Samples.NOW)
        // The sample squad text nobody repeated is a quiet note (INFO), not a failure (W9-BCAST).
        assertEquals(listOf(Kind.GOOD, Kind.GOOD, Kind.GOOD, Kind.GOOD, Kind.INFO, Kind.INFO), s.map { it.kind })
        val f = whySteps(Samples.freshRadio, true, Samples.NOW)
        assertEquals(Kind.BAD, f[1].kind); assertEquals("You're not in a squad yet.", f[2].text)
    }

    @Test fun readySampleIsEfReady() {
        assertTrue(Samples.readyRadio.isEfReady(true))
        assertFalse(Samples.freshRadio.isEfReady(true))
        assertEquals("Glowworms", Samples.readyRadio.squad?.second?.name)
    }

    @Test fun words() {
        assertEquals("2 min ago", PlainWords.ago(Samples.NOW - 120_000, Samples.NOW))
        assertEquals("Very close", PlainWords.signal(-50))
    }

    /** UX-2 N02: nothing in the demo ever says "delivered". */
    @Test fun demoNeverSaysDelivered() {
        val d = com.efmesh.app.model.Demo.radio(Samples.NOW)
        assertTrue(d.demo)
        assertTrue(d.messages.none { it.delivery == com.efmesh.core.radio.Delivery.DELIVERED })
        assertEquals("Demo: not really sent", com.efmesh.app.screens.DEMO_NOT_SENT)
        assertFalse(Samples.readyRadio.demo)
    }

    /** UX-2 N14: the welcome says what leaves the phone. */
    @Test fun welcomeIsHonest() {
        val w = com.efmesh.app.screens.WELCOME_WHAT_LEAVES
        assertFalse(w.contains("Nothing leaves", ignoreCase = true))
        assertTrue(w.contains("through your radio") && w.contains("EF Mesh"))
    }

    /** UX-2 N15: What will change names the rough area in reports. */
    @Test fun changesNameTheRoughArea() {
        val c = PlainWords.changes(Samples.freshRadio.plan(Samples.squad, true)!!, true).first()
        assertTrue(c.contains("rough area") && c.contains(PlainWords.NEVER_SENT) && c.contains(PlainWords.FOREST_PUBLIC))
        assertEquals("Never your squad messages or direct messages.", PlainWords.NEVER_SENT)
        // Nowhere in the app the old, wider promise ("never your messages") that public forest-chat contradicts (W4-2).
        val src = java.io.File("src/main/kotlin").walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        assertFalse(src.contains("never your messages", ignoreCase = true))
    }

    /** UX-3 section 4: the squad line comes second, right after reports, as on iOS. */
    @Test fun changesPutTheSquadSecond() {
        val c = PlainWords.changes(Samples.freshRadio.plan(Samples.squad, true)!!, true)
        assertTrue(c[1], c[1].startsWith("Your squad Glowworms"))
        assertTrue(c.last().startsWith("Your radio restarts once"))
    }

    /** Lead decision: a prefilled name, never a radio's factory name or a friend's "X's radio" (UX-2 N12). */
    @Test fun nameSuggestion() {
        val s = com.efmesh.app.screens.suggestName("Meshtastic 9f2a", 0x1234abcd)
        assertTrue(s.isNotBlank() && !s.contains("9f2a") && s.contains(' '))
        assertEquals(s, com.efmesh.app.screens.suggestName("Meshtastic 9f2a", 0x1234abcd))
        assertFalse(com.efmesh.app.screens.suggestName("Alex's radio", 7).contains("Alex"))
        assertEquals("Sunny Owl", com.efmesh.app.screens.suggestName("Sunny Owl", 7))
        assertTrue(com.efmesh.app.screens.suggestName(null, null).isNotBlank())
    }

    /** UX-2 N05: the arrow turns with the phone; without a compass it is drawn from map north. */
    @Test fun arrowFollowsHeading() {
        assertEquals(90.0, com.efmesh.app.screens.arrowAngle(90.0, null), 1e-9)
        assertEquals(0.0, com.efmesh.app.screens.arrowAngle(90.0, 90.0), 1e-9)
        assertEquals(270.0, com.efmesh.app.screens.arrowAngle(0.0, 90.0), 1e-9)
        assertEquals("arrow points the way to go", com.efmesh.app.screens.arrowWords(10.0))
        // UX-4 W4-6: without a compass the direction is in the words.
        assertEquals("0.3 mi north-east · top of the map is north", com.efmesh.app.screens.wayWords(483.0, 45.0, null))
        assertEquals("0.3 mi · arrow points the way to go", com.efmesh.app.screens.wayWords(483.0, 45.0, 10.0))
        assertEquals("You are somewhere in this circle (about 90 ft).", com.efmesh.app.screens.accuracyCaption(25.0))
        // W4-12: "water" finds drinking water before places merely named Water-something.
        val w = searchPlaces(Samples.mapPackage.places, "water")
        val firstNamed = w.indexOfFirst { !it.kindWords.lowercase().contains("water") }
        assertTrue(firstNamed == -1 || w.take(firstNamed).isNotEmpty())
        assertTrue(w.first().kindWords.lowercase().split(Regex("[^a-z0-9]+")).any { it.startsWith("water") })
        // W4-11: a named radio right by the phone goes first; a far one doesn't.
        val code = com.efmesh.ble.FoundRadio("Meshtastic 9f2a", "00:00:00:00:9f:2a", -70, null)
        assertTrue(com.efmesh.app.screens.namedFirst(listOf(code), listOf(com.efmesh.ble.FoundRadio("Alex's radio", "00:00:00:00:77:31", -45, null))))
        assertFalse(com.efmesh.app.screens.namedFirst(listOf(code), listOf(com.efmesh.ble.FoundRadio("Alex's radio", "00:00:00:00:77:31", -75, null))))
        assertEquals(355.0, com.efmesh.app.model.Compass.roundHeading(-4.0), 1e-9)
        assertEquals(0.0, com.efmesh.app.model.Compass.roundHeading(359.0), 1e-9)
        // The search list gives distance only, never a compass word.
        val pl = pkg.places.first { it.kind == "water" }
        assertFalse(com.efmesh.app.screens.placeLine(pl, 43.5208 to -86.3668).contains("north"))
    }

    /** UX-2 N19: Nearest water counts PODs, like the iPhone app. */
    @Test fun nearestTableMatchesIos() {
        assertEquals(setOf("water", "pod"), com.efmesh.app.model.NEAREST.toMap()["Water"])
        assertEquals(setOf("restroom", "pod"), com.efmesh.app.model.NEAREST.toMap()["Toilets"])
    }

    /** UX F34, UX-2 N09: with the radio away, no live "Ready", and the privacy summary says it is from last time. */
    @Test fun radioAwayWords() {
        val away = Samples.readyRadio.copy(link = com.efmesh.core.radio.Link.Lost("out of reach", 2, 4000))
        assertEquals("Last checked while connected: ready", com.efmesh.app.screens.forestCheckWords(away, true))
        assertEquals("Ready for Electric Forest", com.efmesh.app.screens.forestCheckWords(Samples.readyRadio, true))
        assertTrue(com.efmesh.app.screens.privacySummary(away).endsWith("(when last connected)"))
        assertEquals("Connect your radio to see and change this.", com.efmesh.app.screens.privacySummary(Samples.none))
    }

    /** A save the radio refused shows the radio's own sentence (what wasn't saved), not "That didn't work: ...". */
    @Test fun refusedSaveIsShownInPlainWords() {
        val refused = "Your radio didn't take the Forest gateway (MQTT) settings, so that wasn't saved. Everything else was. Try again; if it keeps happening, update the radio's firmware."
        assertEquals(refused, saveFailedWords(refused))
        assertEquals("never the raw error (S8)", "Not saved. Keep your radio close and try again.", saveFailedWords("no radio"))
        assertEquals("Not saved. Keep your radio close and try again.", saveFailedWords(null))
    }

    /** UX-3 NEW-1: an empty name field saves nothing (the radio keeps its name); the suggestion is saved only when picked. */
    @Test fun nameStepNeverSavesTheSuggestionSilently() {
        assertEquals(null, com.efmesh.app.screens.nameToSave("", ""))
        assertEquals(null, com.efmesh.app.screens.nameToSave("   ", "SO"))
        assertEquals("Alex" to "ALEX", com.efmesh.app.screens.nameToSave(" Alex ", "ALEX"))
        assertEquals("Sunny Owl" to "SO", com.efmesh.app.screens.nameToSave("Sunny Owl", ""))
    }
}
