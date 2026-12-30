// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.model

import com.efmesh.core.radio.ChatMessage
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.NodeEntry
import com.efmesh.core.radio.RadioState
import com.efmesh.core.radio.applying
import com.efmesh.core.rules.Profile
import com.efmesh.core.rules.Snapshot
import com.efmesh.core.rules.Squad
import com.google.protobuf.ByteString
import org.meshtastic.proto.ChannelProtos.Channel
import org.meshtastic.proto.ChannelProtos.ChannelSettings
import org.meshtastic.proto.ConfigProtos.Config
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig

/**
 * "Try without a radio" (PRODUCT store-driven rules): a made-up squad and messages on the real map, so
 * people (and app reviewers) can see the app with no radio. Nothing here talks to a radio or the network;
 * every screen shows a "Demo" label while it runs.
 */
object Demo {
    const val ME = 0x0de30001
    const val RADIO_NAME = "Demo radio"
    /** Where "you" stand in the demo: near the Ranch Arena side of the venue. */
    val YOU = 43.5208 to -86.3668
    /** The demo's meeting point: the Ranch Arena (2026 map), after the set. */
    val MEET = MeetPoint(43.52228, -86.36437, "Ranch Arena", "after the set")
    /** A made-up squad key (a fixed pattern). It never goes to any radio. */
    val squad = Squad("Glowworms", ByteArray(32) { (it * 11 + 5).toByte() })

    private fun user(num: Int, long: String, short: String) = MeshProtos.User.newBuilder().setId(NodeEntry.idString(num)).setLongName(long).setShortName(short).build()
    private fun pos(lat: Double, lon: Double) = MeshProtos.Position.newBuilder().setLatitudeI((lat * 1e7).toInt()).setLongitudeI((lon * 1e7).toInt()).build()

    private val fresh = Snapshot(
        myNodeNum = ME, firmwareVersion = "2.8.3.65961e2", hwModel = MeshProtos.HardwareModel.HELTEC_V3_VALUE,
        lora = Config.LoRaConfig.newBuilder().setUsePreset(true).setModemPreset(Config.LoRaConfig.ModemPreset.LONG_FAST).setRegion(Config.LoRaConfig.RegionCode.US).setHopLimit(3).setTxEnabled(true).build(),
        device = Config.DeviceConfig.newBuilder().setRole(Config.DeviceConfig.Role.CLIENT).build(),
        telemetry = ModuleConfig.TelemetryConfig.newBuilder().setDeviceTelemetryEnabled(false).build(),
        channels = listOf(Channel.newBuilder().setIndex(0).setRoleValue(1).setSettings(ChannelSettings.newBuilder().setPsk(ByteString.copyFrom(byteArrayOf(1)))).build()),
    )
    /** A radio on the Electric Forest settings with the demo squad. */
    val snapshot: Snapshot = Profile.planEfSetup(fresh, squad, true).writes.fold(fresh) { s, w -> s.applying(w) }
    val squadIndex: Int = snapshot.liveChannels.first { it.settings.name == squad.name }.index

    /** A squad friend heard on the squad channel at [heardMs], with that position (if any) from the same packet. */
    private fun friend(num: Int, long: String, short: String, p: MeshProtos.Position?, heardMs: Long) = NodeEntry(num, user(num, long, short), p,
        if (p != null) squadIndex else null, if (p != null) heardMs else null, heardMs, heardOnChannelMs = mapOf(squadIndex to heardMs),
        positionsByChannel = if (p != null) mapOf(squadIndex to com.efmesh.core.radio.ChannelFix(p, heardMs)) else emptyMap())

    /** The demo radio at [now]: three friends (one without a location yet) and a short squad chat. */
    fun radio(now: Long, sent: List<ChatMessage> = emptyList()): RadioView {
        val nodes = mapOf(
            ME to NodeEntry(ME, user(ME, "You (demo)", "YOU"), pos(YOU.first, YOU.second), null, now - 60_000, now - 30_000, batteryLevel = 81),
            0x0de30022 to friend(0x0de30022, "Alex", "ALX", pos(43.5224, -86.3622), now - 2 * 60_000),
            0x0de30033 to friend(0x0de30033, "Robin", "RBN", pos(43.5178, -86.3690), now - 25 * 60_000),
            0x0de30044 to friend(0x0de30044, "Kai", "KAI", null, now - 5 * 60_000),
        )
        val messages = listOf(
            ChatMessage(1, 0x0de30022, -1, squadIndex, "At Tripolee, left side by the big tree", now - 9 * 60_000, mine = false),
            ChatMessage(2, ME, -1, squadIndex, "On my way!", now - 8 * 60_000, mine = true, delivery = null),
            ChatMessage(3, 0x0de30033, -1, squadIndex, "Grabbing water first", now - 6 * 60_000, mine = false),
            // A demo meeting point (Meet here): Kai suggests the Ranch Arena, shown as a pin on the map.
            ChatMessage(4, 0x0de30044, -1, squadIndex, Meet.format(MEET), now - 3 * 60_000, mine = false),
        ) + sent
        return RadioView(Link.Ready, RadioState(snapshot, nodes = nodes, configComplete = true), messages, RADIO_NAME, demo = true)
    }
}
