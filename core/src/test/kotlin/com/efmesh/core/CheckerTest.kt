// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.Checker.check
import com.efmesh.core.rules.Fix
import com.efmesh.core.rules.Severity
import com.efmesh.core.rules.Snapshot
import com.efmesh.core.rules.SquadRules
import com.efmesh.core.rules.Writes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.meshtastic.proto.ChannelProtos.Channel
import org.meshtastic.proto.ConfigProtos.Config
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig

/** Port of efmesh-setup test/checker.test.js. */
class CheckerTest {
    private val FC = b64(SquadRules.FOREST_CHAT_KEY_B64)
    private val PH = b64(SquadRules.PLACEHOLDER_KEY_B64)

    private fun good() = Snapshot(
        firmwareVersion = "2.8.4.abc",
        lora = Config.LoRaConfig.newBuilder().setUsePreset(true).setModemPreset(Checker.PRESET).setRegion(Checker.REGION).setConfigOkToMqtt(true).build(),
        device = Config.DeviceConfig.newBuilder().setRoleValue(0).build(),
        telemetry = ModuleConfig.TelemetryConfig.newBuilder().setDeviceTelemetryEnabled(true).build(),
        mqtt = ModuleConfig.MQTTConfig.newBuilder().setProxyToClientEnabled(true).build(),
        channels = listOf(ch(0, 1, "", byteArrayOf(1)), ch(1, 2, "Owls", SquadRules.generateKey(), 32),
            ch(2, 2, "forest-chat", FC, 19, uplink = true), ch(3, 2, "Weather", b64("Ww=="))),
    )
    private fun ids(s: Snapshot, optIn: Boolean = true) = check(s, optIn).map { it.id }
    private fun Snapshot.chan(i: Int, f: (org.meshtastic.proto.ChannelProtos.ChannelSettings.Builder) -> Unit) = copy(channels = channels.mapIndexed { k, c -> if (k == i) c!!.toBuilder().setSettings(c.settings.toBuilder().also(f)).build() else c })
    private fun Snapshot.prec(i: Int, p: Int) = chan(i) { it.setModuleSettings(org.meshtastic.proto.ChannelProtos.ModuleSettings.newBuilder().setPositionPrecision(p)) }
    private fun mk(index: Int, name: String, pskLen: Int, prec: Int) = ch(index, if (index == 0) 1 else 2, name, if (pskLen == 1) byteArrayOf(1) else bytes(pskLen, 7), prec)
    private fun base(vararg c: Channel) = Snapshot(firmwareVersion = "2.8.4.abc", myNodeNum = 1,
        lora = Config.LoRaConfig.newBuilder().setModemPresetValue(4).setRegionValue(1).build(), device = Config.DeviceConfig.newBuilder().setRoleValue(0).build(), channels = c.toList())

    @Test fun versionCompare() { assertTrue(Checker.cmpVersion("2.7.26.x", "2.8.4")!! < 0); assertEquals(0, Checker.cmpVersion("2.8.4.1", "2.8.4")) }
    @Test fun idealNodeHasNoFindings() = assertEquals(emptyList<Any>(), check(good()))
    @Test fun longTurboIsRed() = assertTrue("preset" in ids(good().copy(lora = good().lora.toBuilder().setModemPresetValue(9).build())))
    @Test fun firmwareLevels() {
        assertTrue("fw-old" in ids(good().copy(firmwareVersion = "2.6.11")))
        assertTrue("fw-behind" in ids(good().copy(firmwareVersion = "2.7.26")))
        assertTrue("fw-3x" in ids(good().copy(firmwareVersion = "3.0.1")))
        assertFalse(ids(good().copy(firmwareVersion = null)).any { it.startsWith("fw-") }) // unknown version: JS NaN, no finding
    }
    @Test fun preciseForestChatRedFixTo19() {
        val f = check(good().prec(2, 32)).first { it.id == "pos-public-2" }
        assertEquals(Severity.RED, f.sev); assertEquals(Fix.ChannelPatch(2, mapOf("positionPrecision" to 19)), f.fix)
    }
    @Test fun forestChatUpTo19ByDesign() {
        assertEquals(19, Checker.PUBLIC_PRECISION_MAX)
        for (p in listOf(17, 18, 19)) assertFalse("$p", ids(good().prec(2, p)).any { it.startsWith("pos-") })
        for (p in listOf(20, 24, 32)) assertTrue("$p", "pos-public-2" in ids(good().prec(2, p)))
    }
    @Test fun forestChatAloneNoSquad() { val s = good(); val t = s.copy(channels = listOf(s.channels[0], s.channels[2]!!, s.channels[3]!!)); assertFalse(ids(t).any { it.startsWith("pos-") }) }
    @Test fun exactOnChannel0OrWeatherRed() {
        for (i in listOf(0, 3)) { val f = check(good().prec(i, 32)).find { it.id == "pos-public-$i" }; assertNotNull(f); assertEquals(Fix.ChannelPatch(i, mapOf("positionPrecision" to 0)), f!!.fix) }
    }
    @Test fun publicFirstStealsPosition() = assertTrue("pos-first" in ids(good().prec(0, 13)))
    @Test fun privateUplinkAndDownlinkRed() {
        val s = good().chan(1) { it.uplinkEnabled = true }.chan(3) { it.downlinkEnabled = true }
        val i = ids(s); assertTrue("uplink-1" in i); assertTrue("downlink-3" in i)
    }
    @Test fun placeholderAndPrimaryName() {
        val s = good().chan(1) { it.psk = com.google.protobuf.ByteString.copyFrom(PH) }.chan(0) { it.name = "Primary" }
        val i = ids(s); assertTrue("placeholder" in i); assertTrue("primary" in i)
    }
    @Test fun telemetryRoleSf() {
        val s = good().copy(telemetry = ModuleConfig.TelemetryConfig.getDefaultInstance(), device = Config.DeviceConfig.newBuilder().setRoleValue(2).build(),
            storeForward = ModuleConfig.StoreForwardConfig.newBuilder().setEnabled(true).build())
        val i = ids(s); assertTrue("telemetry" in i); assertTrue("role" in i); assertTrue("sf" in i)
    }
    @Test fun todaysPublicQrAsLoaded() {
        val s = good().copy(lora = good().lora.toBuilder().setConfigOkToMqtt(false).build(),
            channels = listOf(ch(0, 1, "", byteArrayOf(1)), ch(1, 2, "chgme-squad", PH), ch(2, 2, "forest-chat", FC), ch(3, 2, "Weather", b64("Ww=="))))
        val i = ids(s); assertTrue("placeholder" in i); assertTrue("mqtt-consent" in i)
        assertFalse(i.any { it.startsWith("squad-prec") }); assertFalse(i.any { it.startsWith("pos-placeholder") })
    }
    @Test fun coarseSquadFirstExactSecond() {
        val f = check(base(mk(0, "", 1, 0), mk(1, "Fireflies", 32, 15), mk(2, "Family", 32, 32)))
        val i = f.map { it.id }; assertTrue("pos-squad-order" in i); assertFalse("pos-first" in i)
        assertTrue(Regex("Fireflies.*Family").containsMatchIn(f.first { it.id == "pos-squad-order" }.text))
    }
    @Test fun publicPrimaryFirstRed() = assertEquals(Severity.RED, check(base(mk(0, "", 1, 14), mk(1, "Family", 32, 32))).find { it.id == "pos-first" }?.sev)
    @Test fun placeholderFirstWithPosition() {
        val s = base(mk(0, "", 1, 0), ch(1, 2, "chgme-squad", PH, 32))
        val r = check(s).find { it.id == "pos-placeholder-1" }
        assertEquals(Severity.RED, r?.sev); assertEquals(Fix.ChannelPatch(1, mapOf("positionPrecision" to 0)), r!!.fix)
    }
    @Test fun placeholderBelowRealSquad() {
        for (p in listOf(32, 19, 13, 1)) {
            val s = base(mk(0, "", 1, 0), mk(1, "Owls", 32, 32), ch(2, 2, "forest-chat", FC, 19), ch(3, 2, "chgme-squad", PH, p))
            val f = check(s); val r = f.find { it.id == "pos-placeholder-3" }
            assertEquals("$p", Severity.RED, r?.sev); assertEquals(Fix.ChannelPatch(3, mapOf("positionPrecision" to 0)), r!!.fix)
            assertFalse(f.any { it.id == "squad-prec-3" })
        }
    }
    @Test fun placeholderAtZeroNoTip() {
        val i = ids(base(mk(0, "", 1, 0), ch(1, 2, "chgme-squad", PH, 0)))
        assertFalse(i.any { it.startsWith("squad-prec") || it.startsWith("pos-placeholder") }); assertTrue("placeholder" in i)
    }
    @Test fun forestChatAbove19AnySlotRenamed() {
        for (name in listOf("forest-chat", "fc")) for (p in listOf(20, 24, 32)) {
            val r = check(base(mk(0, "", 1, 0), mk(1, "Owls", 32, 32), mk(2, "Weather", 1, 0), ch(3, 2, name, FC, p))).find { it.id == "pos-public-3" }
            assertEquals("$name/$p", Severity.RED, r?.sev); assertEquals(Fix.ChannelPatch(3, mapOf("positionPrecision" to 19)), r!!.fix)
        }
    }
    @Test fun efBuildCopyTip() {
        fun mkf(fw: String) = check(base(mk(0, "", 1, 0), mk(1, "Owls", 32, 32), mk(2, "Family", 32, 32), mk(3, "Pals", 32, 14)).copy(firmwareVersion = fw))
        val ef = mkf("2.8.4.ef27-cf1f92e"); val t = ef.find { it.id == "ef-copy-2" }
        assertEquals(Severity.INFO, t?.sev); assertEquals(Fix.ChannelPatch(2, mapOf("positionPrecision" to 19)), t!!.fix)
        assertFalse(ef.any { it.id == "ef-copy-1" || it.id == "ef-copy-3" })
        assertFalse(mkf("2.8.4.abc").any { it.id.startsWith("ef-copy") })
    }
    @Test fun squadAfterForestSwap() {
        val snap = base(mk(0, "", 1, 0), ch(1, 2, "forest-chat", FC, 17), mk(2, "Weather", 1, 0), mk(3, "Owls", 32, 32))
        val f = check(snap).find { it.id == "pos-squad-after-forest" }
        assertNotNull(f)
        val w = Writes.planWrites(snap, listOf(f!!.fix))
        assertEquals(mapOf(1 to "Owls", 3 to "forest-chat"), w.associate { it.setChannel.index to it.setChannel.settings.name })
        assertThrows(IllegalArgumentException::class.java) { Writes.planWrites(snap, listOf(Fix.Swap(0, 3))) }
    }
    @Test fun optOutTurnsOffMqtt() {
        val s = base(mk(0, "", 1, 0), mk(1, "Owls", 32, 32)).let { it.copy(lora = it.lora.toBuilder().setConfigOkToMqtt(true).build(),
            mqtt = ModuleConfig.MQTTConfig.newBuilder().setEnabled(true).setProxyToClientEnabled(true).setAddress("mqtt.efmesh.com").build()) }
        val f = check(s, sharingOptIn = false).find { it.id == "mqtt-optout" }!!
        val m = Writes.planWrites(s, listOf(f.fix)).first { it.hasSetModuleConfig() }.setModuleConfig.mqtt
        assertFalse(m.enabled); assertFalse(m.proxyToClientEnabled); assertEquals("mqtt.efmesh.com", m.address)
        val off = ModuleConfig.MQTTConfig.getDefaultInstance()
        assertFalse(check(s.copy(lora = s.lora.toBuilder().setConfigOkToMqtt(false).build(), mqtt = off), false).any { it.id == "mqtt-optout" })
        assertTrue(check(s.copy(mqtt = off), false).any { it.id == "mqtt-optout" })
    }
    @Test fun optOutForestChatPosition() {
        val s = good().copy(lora = good().lora.toBuilder().setConfigOkToMqtt(false).build())
        val f = check(s, false).find { it.id == "optout-forest-pos-2" }
        assertEquals(Fix.ChannelPatch(2, mapOf("positionPrecision" to 0)), f?.fix)
        assertFalse("optout-forest-pos-2" in ids(s))
        assertFalse(check(s.prec(2, 0), false).any { it.id.startsWith("optout-forest-pos") })
    }
    @Test fun sortedRedYellowInfo() {
        val s = good().copy(firmwareVersion = "2.7.5", telemetry = ModuleConfig.TelemetryConfig.getDefaultInstance(), lora = good().lora.toBuilder().setRegionValue(0).build())
        val sev = check(s).map { it.sev }; assertEquals(sev.sortedBy { it.ordinal }, sev)
    }
    @Test fun noWifiFromDeviceList() {
        assertTrue(Checker.noWifi(Snapshot(hwModel = 128))); assertFalse(Checker.noWifi(Snapshot(hwModel = 43))); assertFalse(Checker.noWifi(Snapshot(hwModel = 128, hasWifi = true)))
        assertNull(null)
    }
}
