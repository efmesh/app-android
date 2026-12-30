// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.RosterStore
import com.efmesh.app.model.SquadRoster
import com.efmesh.core.radio.ChannelFix
import com.efmesh.core.radio.NodeEntry
import com.efmesh.core.rules.Squad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.meshtastic.proto.MeshProtos

/**
 * Squad membership (TROUBLESHOOT-AUDIT P1 / G3) as packet sequences: what the radio reports for a friend after
 * each packet, folded through the roster the way AppModel does it.
 */
class SquadRosterTest {
    private val sq = Samples.squadIndex
    private val forest = Samples.ready.liveChannels.first { com.efmesh.core.rules.Checker.classify(it) == "forest-chat" }.index
    private val t0 = Samples.NOW - 3_600_000
    private val alexUser = Samples.user(0x22, "Alex", "ALX")
    private val exact = Samples.pos(43.5224, -86.3622)
    private val rough = MeshProtos.Position.newBuilder().setLatitudeI(435200000).setLongitudeI(-863600000).setPrecisionBits(19).build()

    /** The friend as the radio reports them after a squad position, a default-chat name broadcast and a forest-chat rough copy. */
    private fun afterMixedPackets(): NodeEntry = NodeEntry(0x22, alexUser, rough, forest, t0 + 120_000, t0 + 120_000,
        heardOnChannelMs = mapOf(sq to t0, 0 to t0 + 60_000, forest to t0 + 120_000),
        positionsByChannel = mapOf(sq to ChannelFix(exact, t0), forest to ChannelFix(rough, t0 + 120_000)))

    private fun members(nodes: Map<Int, NodeEntry>, saved: Map<Int, com.efmesh.app.model.SquadSighting> = emptyMap(), now: Long = Samples.NOW) =
        SquadRoster.members(nodes, sq, Samples.ME, saved, now)

    @Test fun lastPacketOnAnotherChatKeepsThemInTheSquad() {
        val m = members(mapOf(0x22 to afterMixedPackets())).single()
        assertEquals("Alex", m.name)
        // Exact squad dot kept, with its own age (not the rough copy's).
        assertEquals(exact.latitudeI, m.position!!.latitudeI); assertEquals(sq, m.positionChannel); assertEquals(t0, m.positionTimeMs)
        assertEquals(t0, m.heardOnChannelMs[sq])
        assertEquals(t0 + 120_000, m.lastHeardMs) // "last heard" is any packet: the radio is alive
    }

    @Test fun neverHeardOnTheSquadIsNotAMember() {
        val stranger = NodeEntry(0x99, Samples.user(0x99, "Stranger", "STR"), rough, forest, t0, t0, heardOnChannelMs = mapOf(forest to t0, 0 to t0))
        assertTrue(members(mapOf(0x99 to stranger)).isEmpty())
    }

    @Test fun meIsNeverAMember() {
        val me = NodeEntry(Samples.ME, heardOnChannelMs = mapOf(sq to t0))
        assertTrue(members(mapOf(Samples.ME to me)).isEmpty())
    }

    @Test fun festivalWindowDropsOldSightings() {
        val n = mapOf(0x22 to afterMixedPackets())
        assertEquals(1, members(n, now = t0 + SquadRoster.WINDOW_MS).size)
        assertTrue(members(n, now = t0 + SquadRoster.WINDOW_MS + 1).isEmpty())
        assertTrue(SquadRoster.update(SquadRoster.update(emptyMap(), n, sq, Samples.ME, Samples.NOW), emptyMap(), sq, Samples.ME, t0 + SquadRoster.WINDOW_MS + 1).isEmpty())
    }

    @Test fun rememberedAcrossRestartWithTheirSquadSpot() {
        val store = RosterStore(null)
        val id = SquadRoster.squadId(Samples.squad)
        store.save(id, SquadRoster.update(emptyMap(), mapOf(0x22 to afterMixedPackets()), sq, Samples.ME, Samples.NOW))
        // Restart: the radio's node list has Alex again, but only with the rough position and no channel (as after a reboot).
        val fromNodeDb = NodeEntry(0x22, alexUser, rough, null, t0 + 120_000, t0 + 120_000)
        val saved = store.load(id)
        val m = members(mapOf(0x22 to fromNodeDb), saved).single()
        assertEquals(exact.latitudeI, m.position!!.latitudeI); assertEquals(t0, m.positionTimeMs)
        // Not in the node list at all yet: still listed from memory, with name and squad spot.
        val m2 = members(emptyMap(), saved).single()
        assertEquals("Alex", m2.name); assertEquals(exact.longitudeI, m2.position!!.longitudeI); assertEquals(t0, m2.lastHeardMs)
    }

    @Test fun newerSquadPositionWinsOverTheSavedOne() {
        val saved = SquadRoster.update(emptyMap(), mapOf(0x22 to afterMixedPackets()), sq, Samples.ME, Samples.NOW)
        val moved = Samples.pos(43.5230, -86.3630)
        val later = afterMixedPackets().let { it.copy(heardOnChannelMs = it.heardOnChannelMs + (sq to t0 + 300_000),
            positionsByChannel = it.positionsByChannel + (sq to ChannelFix(moved, t0 + 300_000))) }
        val next = SquadRoster.update(saved, mapOf(0x22 to later), sq, Samples.ME, Samples.NOW)
        assertEquals(moved.latitudeI, next.getValue(0x22).latitudeI); assertEquals(t0 + 300_000, next.getValue(0x22).heardMs)
        // A text on the squad (no position) moves the heard time but keeps the spot.
        val talked = later.copy(heardOnChannelMs = later.heardOnChannelMs + (sq to t0 + 400_000))
        val n2 = SquadRoster.update(next, mapOf(0x22 to talked), sq, Samples.ME, Samples.NOW).getValue(0x22)
        assertEquals(t0 + 400_000, n2.heardMs); assertEquals(t0 + 300_000, n2.positionMs)
    }

    @Test fun noSquadPositionYetFallsBackToTheirOtherSpot() {
        val n = NodeEntry(0x44, Samples.user(0x44, "Kai", "KAI"), rough, forest, t0, t0, heardOnChannelMs = mapOf(sq to t0, forest to t0))
        val m = members(mapOf(0x44 to n)).single()
        assertEquals(rough.latitudeI, m.position!!.latitudeI); assertEquals(forest, m.positionChannel)
    }

    @Test fun eachSquadHasItsOwnRoster() {
        val a = SquadRoster.squadId(Squad("Owls", ByteArray(32) { 1 }))
        assertNotEquals(a, SquadRoster.squadId(Squad("owls", ByteArray(32) { 1 }))) // capitals count
        assertNotEquals(a, SquadRoster.squadId(Squad("Owls", ByteArray(32) { 2 })))
        assertTrue(!a.contains("0101010101")) // a short hash, never the key
    }

    @Test fun jsonRoundTrip() {
        val m = SquadRoster.update(emptyMap(), mapOf(0x22 to afterMixedPackets(), 0x44 to Samples.nodes.getValue(0x44)), sq, Samples.ME, Samples.NOW)
        assertEquals(m, SquadRoster.fromJson(SquadRoster.toJson(m)))
        assertEquals(emptyMap<Int, Any>(), SquadRoster.fromJson("not json"))
    }

    /** The whole app path: RadioView with the saved roster. */
    @Test fun radioViewUsesTheRoster() {
        val r = Samples.readyRadio
        assertEquals(listOf("Alex", "Kai", "Robin"), r.squadMembers(Samples.NOW).map { it.name })
        val alexRough = r.state.nodes.getValue(0x22).copy(position = rough, positionChannel = forest)
        val v = r.copy(state = r.state.copy(nodes = r.state.nodes + (0x22 to alexRough)))
        assertEquals(exact.latitudeI, v.squadMembers(Samples.NOW).first { it.name == "Alex" }.position!!.latitudeI)
    }
}
