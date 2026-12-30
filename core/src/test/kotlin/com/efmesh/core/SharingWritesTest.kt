// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.mqtt.PhoneUplink
import com.efmesh.core.mqtt.UplinkPlan
import com.efmesh.core.radio.Delivery
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.TcpTransport
import com.efmesh.core.radio.applying
import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.EfMqtt
import com.efmesh.core.rules.Profile
import com.efmesh.core.rules.Squad
import com.efmesh.core.rules.SquadRules
import com.efmesh.core.rules.TextLimits
import com.google.protobuf.ByteString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig
import org.meshtastic.proto.Portnums.PortNum

/** PARITY-REVIEW B1: the sharing switch writes exactly what the setup page writes for that choice, both ways. */
class SharingWritesTest {
    // ---------------------------------------------------------------- B1: sharing back on rewrites the whole EF preset

    @Test fun sharingOffThenOnRestoresTheEfGateway() {
        val ready = Profile.planEfSetup(freshNode(), Squad("Owls", SquadRules.generateKey()), true).writes.fold(freshNode()) { s, w -> s.applying(w) }
        assertTrue(Checker.check(ready, true).none { it.id.startsWith("mqtt") })
        val off = Profile.sharingWrites(ready, on = false).fold(ready) { s, w -> s.applying(w) }
        assertFalse(off.mqtt.enabled); assertFalse(off.mqtt.proxyToClientEnabled); assertFalse(off.lora.configOkToMqtt)
        val fc = off.liveChannels.first { Checker.classify(it) == "forest-chat" }
        assertEquals(0, fc.settings.moduleSettings.positionPrecision)
        assertTrue(off.liveChannels.none { it.settings.uplinkEnabled })
        assertTrue("off matches the checker's opt-out", Checker.check(off, false).none { it.id.startsWith("mqtt") || it.id.startsWith("optout") })

        val on = Profile.sharingWrites(off, on = true).fold(off) { s, w -> s.applying(w) }
        assertTrue(on.mqtt.enabled); assertTrue(on.mqtt.proxyToClientEnabled); assertTrue(on.lora.configOkToMqtt)
        assertEquals(EfMqtt.ADDRESS, on.mqtt.address); assertEquals(EfMqtt.ROOT, on.mqtt.root)
        assertTrue(on.mqtt.tlsEnabled); assertTrue(on.mqtt.encryptionEnabled)
        val kinds = on.liveChannels.associate { Checker.classify(it) to it.settings.uplinkEnabled }
        assertEquals(mapOf("primary" to true, "squad" to false, "forest-chat" to true, "weather" to true), kinds)
        assertEquals("forest-chat's rough spot stays the person's choice", 0,
            on.liveChannels.first { Checker.classify(it) == "forest-chat" }.settings.moduleSettings.positionPrecision)
        assertTrue("no sharing findings left", Checker.check(on, true).none { it.id.startsWith("mqtt") })
        assertTrue("the phone uplink runs again", PhoneUplink.decide(true, true, on) is UplinkPlan.Run)
    }

    @Test fun sharingOnWithWifiLeavesThePhoneProxyOff() {
        val wifi = freshNode().copy(network = org.meshtastic.proto.ConfigProtos.Config.NetworkConfig.newBuilder().setWifiEnabled(true).setWifiSsid("camp").build())
        val ready = Profile.planEfSetup(wifi, null, false).writes.fold(wifi) { s, w -> s.applying(w) }
        val on = Profile.sharingWrites(ready, on = true).fold(ready) { s, w -> s.applying(w) }
        assertTrue(on.mqtt.enabled); assertFalse(on.mqtt.proxyToClientEnabled)
    }
}
