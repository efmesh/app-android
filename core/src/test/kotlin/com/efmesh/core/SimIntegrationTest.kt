// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.radio.Link
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.TcpTransport
import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.Squad
import com.efmesh.core.rules.SquadRules
import com.efmesh.core.rules.Writes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import org.meshtastic.proto.AdminProtos.AdminMessage
import org.meshtastic.proto.ConfigProtos.Config

/**
 * Against efmesh-app sim/ (two meshtasticd nodes, SimRadio + UDP multicast, no RF): node A on 4403, B on 4404.
 * Skipped cleanly when the sim isn't running (`sim/up.sh` in efmesh-app starts it).
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SimIntegrationTest {
    companion object {
        private val host = System.getProperty("efmesh.sim.host", "127.0.0.1")
        private val portA = System.getProperty("efmesh.sim.portA", "4403").toInt()
        private val portB = System.getProperty("efmesh.sim.portB", "4404").toInt()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var a: RadioSession? = null
        private var b: RadioSession? = null
        private val squad = Squad("SimOwls", SquadRules.generateKey())
        private var slotA = -1; private var slotB = -1

        private fun session(port: Int) = RadioSession({ TcpTransport(host, port, 2000) }, scope, configTimeoutMs = 8000, maxBackoffMs = 2000)

        @BeforeClass @JvmStatic fun connect() = runBlocking {
            if (System.getProperty("efmesh.sim") != "true") return@runBlocking // not requested: don't even connect
            val sa = session(portA); sa.start()
            if (sa.awaitReady(10_000) == null) { sa.close(); return@runBlocking } // sim not up: every test skips
            val sb = session(portB); sb.start()
            if (sb.awaitReady(10_000) == null) { sa.close(); sb.close(); return@runBlocking }
            a = sa; b = sb
        }

        @AfterClass @JvmStatic fun close() = runBlocking { a?.close(); b?.close(); scope.cancel() }

        /** A write that restarts the radio: wait for the link to drop, then for the new config download. */
        suspend fun awaitRestart(s: RadioSession, before: Long = 15_000) {
            withTimeoutOrNull(before) { s.link.first { it != Link.Ready && it != Link.Downloading } }
            assertNotNull("ready again after restart", withTimeout(30_000) { s.link.first { it == Link.Ready } })
        }
    }

    private fun need() = assumeTrue("sim test not requested (-Pefmesh.sim=true) or sim not running on $host:$portA/$portB (efmesh-app sim/up.sh)", System.getProperty("efmesh.sim") == "true" && a != null && b != null)

    @Test fun t1_connectAndConfig() { need()
        for (s in listOf(a!!, b!!)) {
            val st = s.state.value
            assertNotNull(st.myNodeNum); assertTrue(st.configComplete)
            assertTrue("firmware ${st.snapshot.firmwareVersion}", Checker.parseVersion(st.snapshot.firmwareVersion) != null)
            assertEquals(8, st.snapshot.channels.filterNotNull().size)
        }
    }

    @Test fun t2_efRadioSettings() = runBlocking { need()
        for (s in listOf(a!!, b!!)) {
            val l = s.state.value.snapshot.lora
            if (l.regionValue == Checker.REGION.number && l.usePreset && l.modemPresetValue == Checker.PRESET.number && l.hopLimit == 3) continue
            val lora = l.toBuilder().setRegion(Config.LoRaConfig.RegionCode.US).setUsePreset(true).setModemPreset(Checker.PRESET).setHopLimit(3).setTxEnabled(true).build()
            s.applyWrites(listOf(AdminMessage.newBuilder().setSetConfig(Config.newBuilder().setLora(lora)).build()))
            awaitRestart(s)
            val after = s.state.value.snapshot.lora
            assertEquals(Checker.REGION.number, after.regionValue); assertEquals(Checker.PRESET.number, after.modemPresetValue)
        }
    }

    @Test fun t3_setName() = runBlocking { need()
        val s = a!!
        val name = "Sim Owl ${System.currentTimeMillis() % 1000}"
        s.setOwner(name, "SOWL")
        awaitRestart(s)
        withTimeout(10_000) { while (s.state.value.owner?.longName != name) delay(100) }
        assertEquals("SOWL", s.state.value.owner?.shortName)
    }

    @Test fun t4_addSquadBothNodes() = runBlocking { need()
        for ((i, s) in listOf(a!!, b!!).withIndex()) {
            val snap = s.state.value.snapshot
            val existing = snap.liveChannels.find { it.settings.name == squad.name }
            val slot = existing?.index ?: Writes.pickSquadSlot(snap) ?: error("no free slot")
            s.applyWrites(listOf(Writes.squadWrite(slot, squad)))
            delay(1500); s.reread(); withTimeout(10_000) { s.link.first { it == Link.Ready } }
            val c = s.state.value.snapshot.channel(slot)!!
            assertEquals(squad.name, c.settings.name); assertArrayEquals(squad.keyBytes, c.settings.psk.toByteArray())
            assertEquals(32, c.settings.moduleSettings.positionPrecision)
            if (i == 0) slotA = slot else slotB = slot
        }
    }

    @Test fun t5_textAtoB() = runBlocking { need(); assumeTrue(slotA > 0)
        val text = "hello from A ${System.nanoTime() % 100000}"
        a!!.sendText(text, channel = slotA)
        val got = withTimeout(15_000) { b!!.messages.first { l -> l.any { it.text == text } } }.first { it.text == text }
        assertEquals(a!!.state.value.myNodeNum, got.from); assertEquals(slotB, got.channel)
    }

    @Test fun t6_positionAtoB() = runBlocking { need(); assumeTrue(slotA > 0)
        val lat = 43.6489 + (System.nanoTime() % 100) / 1e6; val lon = -86.2617
        assertTrue(a!!.sharePosition(slotA, lat, lon))
        val me = a!!.state.value.myNodeNum!!
        val n = withTimeout(15_000) { b!!.state.first { st -> st.nodes[me]?.latitude?.let { kotlin.math.abs(it - lat) < 1e-6 } == true } }.nodes[me]!!
        assertEquals(lon, n.longitude!!, 1e-6); assertEquals(slotB, n.positionChannel)
    }
}
