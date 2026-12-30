// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.rules.B64
import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.Snapshot
import com.efmesh.core.rules.Squad
import com.efmesh.core.rules.SquadRules as S
import com.efmesh.core.rules.Writes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.meshtastic.proto.ConfigProtos.Config

/** Ports of squad.test.js, squadlink.test.js, setupurl.test.js, squadslot.test.js. */
class SquadTest {
    private val SITE_QR = "https://meshtastic.org/e/#CgMSAQEKNBIggr0KuFkTIM9Lp2hj5qlw41jNe9Trl3cJPzSVWlUkwMUaC2NoZ21lLXNxdWFkJQEAAAAKNBIgoU03W9b8s0vpL0IjhBIIHZtuW_sHui3QDhmlaOLflkkaC2ZvcmVzdC1jaGF0JQIAAAAKERIBWxoHV2VhdGhlciUDAAAAEhUIARAEGPoBIAsoBTgBQANIAVAeaAE"

    @Test fun keysAreRandom32() {
        val a = S.generateKey(); val b = S.generateKey()
        assertEquals(32, a.size); assertNotEquals(B64.encode(a), B64.encode(b)); assertTrue(S.checkKey(B64.encode(a)).ok)
    }
    @Test fun keyChecks() {
        assertFalse(S.checkKey("AQ==").ok); assertFalse(S.checkKey("").ok); assertFalse(S.checkKey(S.PLACEHOLDER_KEY_B64).ok)
        val k16 = S.checkKey(B64.encode(bytes(16, 7))); assertTrue(k16.ok); assertEquals(1, k16.warnings.size)
        assertFalse(S.checkKey(B64.encode(ByteArray(20))).ok)
        assertTrue(S.checkKey(B64.url(S.generateKey())).ok)
        assertFalse(S.checkKey("not base64 !!").ok)
    }
    @Test fun nameChecks() {
        assertTrue(S.checkName("Owls").ok); assertFalse(S.checkName("TwelveChars!").ok); assertTrue(S.checkName("ElevenChars").ok)
        assertFalse(S.checkName("forest-chat").ok); assertFalse(S.checkName("MediumFast").ok)
        assertEquals(1, S.checkName("owls", previouslyTyped = "Owls").warnings.size)
        assertFalse(S.checkName("🦉🦉🦉").ok) // 12 bytes
    }
    @Test fun inviteRoundTrip() {
        val k = S.generateKey(); val url = S.buildInviteUrl(Squad("Owls", k))
        assertTrue(Regex("^https://meshtastic\\.org/e/\\?add=true#[A-Za-z0-9_-]+$").matches(url))
        val p = S.parseChannelUrl(url)
        assertTrue(p.add); assertEquals(1, p.set.settingsCount); assertFalse(p.set.hasLoraConfig())
        val c = p.set.getSettings(0)
        assertEquals("Owls", c.name); assertArrayEquals(k, c.psk.toByteArray()); assertEquals(32, c.moduleSettings.positionPrecision); assertFalse(c.uplinkEnabled)
    }
    @Test fun liveSiteQrDecodes() {
        val sq = S.parseChannelUrl(SITE_QR).set.settingsList.find { it.name == S.PLACEHOLDER_NAME }
        assertNotNull(sq); assertEquals(S.PLACEHOLDER_KEY_B64, B64.encode(sq!!.psk.toByteArray()))
    }
    // squadlink.test.js
    @Test fun linkInviteRoundTrip() {
        val key = S.generateKey(); val r = S.squadsFromLink(S.buildInviteUrl(Squad("Owls", key)))
        assertTrue(r.ok); assertEquals(true, r.add); assertEquals(listOf("Owls"), r.squads.map { it.name }); assertArrayEquals(key, r.squads[0].keyBytes)
    }
    @Test fun linkFullSetupYieldsSquadOnly() {
        val r = S.squadsFromLink(S.buildEfSetupUrl(Squad("TacoTues", S.generateKey())))
        assertTrue(r.ok); assertEquals(false, r.add); assertEquals(listOf("TacoTues"), r.squads.map { it.name })
    }
    @Test fun linkPublicQrRefused() { val r = S.squadsFromLink(S.buildEfSetupUrl()); assertFalse(r.ok); assertTrue(r.errors[0].contains("sample squad")) }
    @Test fun linkPastedVariants() {
        val url = S.buildInviteUrl(Squad("Owls", bytes(16, 4)))
        for (t in listOf("  $url\n", url.replace("https://", ""), "join us! $url see you at Forest")) assertTrue(t, S.squadsFromLink(t).ok)
    }
    @Test fun linkGarbage() {
        assertTrue(S.squadsFromLink("hello").errors[0].contains("isn't a Meshtastic squad link"))
        assertTrue(S.squadsFromLink("https://evil.example/e/#CgUSAQE").errors[0].contains("isn't a Meshtastic"))
        assertTrue(Regex("cut off|only public").containsMatchIn(S.squadsFromLink("https://meshtastic.org/e/#Cg").errors[0]))
    }
    @Test fun linkSampleUnderOtherName() {
        assertEquals(1, S.squadsFromLink(S.buildInviteUrl(Squad("A", bytes(32, 1)))).squads.size)
        assertFalse(S.squadsFromLink(S.buildEfSetupUrl(Squad("x", b64(S.PLACEHOLDER_KEY_B64)))).ok)
    }
    // setupurl.test.js
    private fun asSnap(url: String): Snapshot { val set = S.parseChannelUrl(url).set
        return Snapshot(firmwareVersion = "2.8.4.x", myNodeNum = 1, lora = set.loraConfig, device = Config.DeviceConfig.getDefaultInstance(),
            channels = set.settingsList.mapIndexed { i, s -> org.meshtastic.proto.ChannelProtos.Channel.newBuilder().setIndex(i).setRoleValue(if (i == 0) 1 else 2).setSettings(s).build() }) }
    @Test fun publicQrV2() {
        val p = S.parseChannelUrl(S.buildEfSetupUrl()); val set = p.set
        assertFalse(p.add)
        assertEquals(listOf("", "chgme-squad", "forest-chat", "Weather"), set.settingsList.map { it.name })
        assertEquals(S.PLACEHOLDER_KEY_B64, B64.encode(set.getSettings(1).psk.toByteArray()))
        assertEquals(listOf(0, 0, 19, 0), set.settingsList.map { it.moduleSettings.positionPrecision })
        assertTrue(set.settingsList.all { !it.uplinkEnabled && !it.downlinkEnabled })
        assertEquals(4, set.loraConfig.modemPresetValue); assertEquals(1, set.loraConfig.regionValue); assertTrue(set.loraConfig.configOkToMqtt)
        assertFalse(Checker.check(asSnap(S.buildEfSetupUrl())).any { it.id.startsWith("pos-") })
    }
    @Test fun organiserSquadQr() {
        val key = S.generateKey(); val set = S.parseChannelUrl(S.buildEfSetupUrl(Squad("Owls", key))).set
        assertEquals("Owls", set.getSettings(1).name); assertArrayEquals(key, set.getSettings(1).psk.toByteArray()); assertEquals(32, set.getSettings(1).moduleSettings.positionPrecision)
        val f = Checker.check(asSnap(S.buildEfSetupUrl(Squad("Owls", key))))
        assertFalse(f.any { it.id.startsWith("pos-") || it.id == "placeholder" }); assertFalse(f.any { it.id == "mqtt-consent" })
    }
    // squadslot.test.js
    private fun c(i: Int, role: Int, name: String, psk: ByteArray) = ch(i, role, name, psk)
    @Test fun placeholderSlotReused() = assertEquals(1, Writes.pickSquadSlot(Snapshot(channels = listOf(c(0, 1, "", byteArrayOf(1)), c(1, 2, "chgme-squad", b64(S.PLACEHOLDER_KEY_B64)), c(2, 2, "forest-chat", ByteArray(32))))))
    @Test fun firstFreeOrNull() {
        assertEquals(2, Writes.pickSquadSlot(Snapshot(channels = listOf(c(0, 1, "", byteArrayOf(1)), c(1, 2, "Owls", bytes(32, 3))))))
        assertNull(Writes.pickSquadSlot(Snapshot(channels = (0 until 8).map { c(it, if (it == 0) 1 else 2, "c$it", bytes(32, it + 1)) })))
    }
    @Test fun squadWrite() {
        val k = S.generateKey(); val w = Writes.squadWrite(1, Squad("Owls", k)).setChannel
        assertEquals(2, w.roleValue); assertEquals(32, w.settings.moduleSettings.positionPrecision); assertFalse(w.settings.uplinkEnabled); assertArrayEquals(k, w.settings.psk.toByteArray())
    }
    @Test fun shareCandidates() {
        val snap = Snapshot(channels = listOf(c(0, 1, "", byteArrayOf(1)), c(1, 2, "Family", bytes(32, 3)), c(2, 2, "chgme-squad", b64(S.PLACEHOLDER_KEY_B64)),
            c(3, 2, "forest-chat", b64(S.FOREST_CHAT_KEY_B64)), c(4, 2, "Owls", bytes(32, 5)), c(5, 0, "Old", bytes(32, 6))))
        assertEquals(listOf("Family", "Owls"), Writes.shareCandidates(snap).map { it.settings.name })
    }
    @Test fun squadToStringHidesKey() = assertFalse(Squad("Owls", bytes(32, 9)).toString().contains(B64.encode(bytes(32, 9))))
}
