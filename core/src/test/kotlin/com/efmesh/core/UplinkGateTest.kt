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

/** Phone uplink gates (Lead decision after PARITY-REVIEW, spec/PROTOCOL.md) and B25. */
class UplinkGateTest {
    // ---------------------------------------------------------------- uplink gates (Lead decision) and B25

    @Test fun uplinkSubscribesOnlyToDownlinkChannels() {
        val ready = Profile.planEfSetup(freshNode(), null, true).writes.fold(freshNode()) { s, w -> s.applying(w) }
        val on = PhoneUplink.decide(true, true, ready) as UplinkPlan.Run
        assertEquals("the EF profile has no downlink: nothing to subscribe", emptyList<String>(), on.subscriptions)
        val down = ready.copy(channels = ready.channels.map { c -> if (c != null && c.settings.name == "Weather")
            c.toBuilder().setSettings(c.settings.toBuilder().setDownlinkEnabled(true)).build() else c })
        val subs = (PhoneUplink.decide(true, true, down) as UplinkPlan.Run).subscriptions
        assertEquals(listOf("${EfMqtt.ROOT}/2/e/Weather/+"), subs)
    }

    @Test fun plainPortInTheAddressStillUsesTls() {
        val c = ModuleConfig.MQTTConfig.newBuilder().setAddress("${EfMqtt.ADDRESS}:1883").build()
        assertEquals(8883, PhoneUplink.efEndpoint(c)!!.port)
        assertEquals(8883, PhoneUplink.efEndpoint(ModuleConfig.MQTTConfig.newBuilder().setAddress(EfMqtt.ADDRESS).build())!!.port)
    }
}
