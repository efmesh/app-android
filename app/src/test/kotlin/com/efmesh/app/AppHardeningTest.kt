// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.Meet
import com.efmesh.app.model.MeetPoint
import com.efmesh.app.model.MessageAlerts
import com.efmesh.app.model.SafeText
import com.efmesh.core.radio.ChatMessage
import com.efmesh.core.radio.NodeEntry
import com.efmesh.core.rules.SquadRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import org.meshtastic.proto.MeshProtos

/** App-side fixes from CODE-REVIEW-ANDROID: M8 (stranger DMs), L2/L3 (names), L4 (Meet), L6/L11 (manifest, deep link). */
class AppHardeningTest {
    private val r = Samples.readyRadio
    private val N = Samples.NOW

    private fun withStranger(num: Int, long: String) = r.copy(state = r.state.copy(nodes = r.state.nodes +
        (num to NodeEntry(num, MeshProtos.User.newBuilder().setLongName(long).setShortName("X").build(), lastHeardMs = N - 1000))))

    @Test fun strangerDmIsMarkedNotInYourSquad() {
        val v = withStranger(0x0c0ffee0, "Kai") // named exactly like a squad friend
        val a = MessageAlerts.plan(v, listOf(ChatMessage(1, 0x0c0ffee0, Samples.ME, 0, "meet at the gate", N, mine = false)), N).single()
        assertEquals("Kai (fee0, not in your squad)", a.title)
        val friend = MessageAlerts.plan(v, listOf(ChatMessage(2, 0x44, Samples.ME, 0, "hi", N, mine = false)), N).single()
        assertEquals("Kai", friend.title)
    }

    @Test fun dmNotificationsAreRateLimited() {
        val l = MessageAlerts.DmLimit(perSenderMs = 60_000, perHour = 10)
        assertTrue(l.allow(1, 0)); assertFalse("same sender within a minute", l.allow(1, 30_000)); assertTrue(l.allow(1, 61_000))
        val many = MessageAlerts.DmLimit(perSenderMs = 60_000, perHour = 10)
        val allowed = (1..50).count { many.allow(100 + it, it * 1000L) }
        assertEquals("spoofed senders: at most 10 an hour", 10, allowed)
        assertTrue("an hour later it rings again", many.allow(999, 3_700_000L))
    }

    @Test fun namesLoseInvisibleAndBidiCharacters() {
        assertEquals("Kai", SafeText.name("Ka\u200Bi"))
        assertEquals("evil", SafeText.name("\u202Eevil\u2069\uFEFF"))
        val v = withStranger(0x0c0ffee1, "K\u200Dai\u202E")
        assertEquals("Kai", v.name(0x0c0ffee1))
        assertEquals("Meet at Ranch Arena (at 9)", Meet.words(MeetPoint(43.5, -86.3, "Ranch\u200B Arena\u202E", "at 9\u2066")))
        assertEquals("Meet at Ranch Arena", Meet.words(MeetPoint(43.5, -86.3, "Ranch Arena\u202E", null)))
        assertEquals("Ranch Arena", Meet.clean("Ranch\u202E Arena", Meet.MAX_NAME_BYTES))
    }

    @Test fun squadNameFromALinkIsChecked() {
        val key = ByteArray(32) { 3 }
        val ok = SafeText.squadsFromLink(SquadRules.buildEfSetupUrl(com.efmesh.core.rules.Squad("Glow\u200Bworms", key)))
        // Refused, not cleaned (PARITY-REVIEW B28): "Glow\u200Bworms" is not the squad "Glowworms".
        assertFalse(ok.ok); assertTrue(ok.squads.isEmpty())
        val long = SafeText.squadsFromLink(SquadRules.buildEfSetupUrl(com.efmesh.core.rules.Squad("A squad name far too long", key)))
        assertFalse(long.ok); assertTrue(long.squads.isEmpty())
    }

    @Test fun meetRefusesNonFiniteCoordinates() {
        for (p in listOf(MeetPoint(Double.NaN, 1.0, null), MeetPoint(1.0, Double.POSITIVE_INFINITY, null)))
            try { Meet.format(p); fail("must refuse $p") } catch (_: IllegalArgumentException) {}
    }

    @Test fun onlySquadLinksPrefillTheJoinField() {
        assertTrue(isSquadLink("https://meshtastic.org/e/#CgMSAQE"))
        for (s in listOf("http://meshtastic.org/e/#x", "https://evil.example/e/#x", "content://x", "https://meshtastic.org.evil.example/e/"))
            assertFalse(s, isSquadLink(s))
    }

    @Test fun nothingLeavesThePhoneInBackupsOrTransfers() {
        val f = listOf("src/main/res/xml/data_extraction_rules.xml", "app/src/main/res/xml/data_extraction_rules.xml").map { File(it) }.first { it.exists() }
        val x = f.readText()
        assertTrue(x.contains("<device-transfer>") && x.contains("<cloud-backup>"))
        assertEquals(2, Regex("""<exclude domain="sharedpref" path="\." />""").findAll(x).count())
        val manifest = f.parentFile.parentFile.parentFile.resolve("AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
    }
}
