// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.RadioView
import com.efmesh.core.radio.ChatMessage
import com.efmesh.core.radio.Delivery
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.NodeEntry
import com.efmesh.core.radio.RadioState
import com.efmesh.core.radio.applying
import com.efmesh.core.radio.withChannel
import com.efmesh.core.rules.Profile
import com.efmesh.core.rules.Snapshot
import com.efmesh.core.rules.Squad
import com.google.protobuf.ByteString
import org.meshtastic.proto.ChannelProtos.Channel
import org.meshtastic.proto.ChannelProtos.ChannelSettings
import org.meshtastic.proto.ConfigProtos.Config
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig

/** Fixed sample data for screenshots: invented names, a placeholder squad key, no real radios. */
object Samples {
    const val NOW = 1_783_000_000_000L // a fixed instant so "2 min ago" never changes
    const val ME = 0x1234abcd
    val squad = Squad("Glowworms", ByteArray(32) { (it * 7 + 3).toByte() })

    fun user(num: Int, long: String, short: String) = MeshProtos.User.newBuilder().setId(NodeEntry.idString(num)).setLongName(long).setShortName(short).build()
    fun pos(lat: Double, lon: Double) = MeshProtos.Position.newBuilder().setLatitudeI((lat * 1e7).toInt()).setLongitudeI((lon * 1e7).toInt()).build()

    val fresh = Snapshot(
        myNodeNum = ME, firmwareVersion = "2.8.3.65961e2", hwModel = MeshProtos.HardwareModel.HELTEC_V3_VALUE,
        lora = Config.LoRaConfig.newBuilder().setUsePreset(true).setModemPreset(Config.LoRaConfig.ModemPreset.LONG_FAST).setRegion(Config.LoRaConfig.RegionCode.US).setHopLimit(3).setTxEnabled(true).build(),
        device = Config.DeviceConfig.newBuilder().setRole(Config.DeviceConfig.Role.CLIENT).build(),
        telemetry = ModuleConfig.TelemetryConfig.newBuilder().setDeviceTelemetryEnabled(false).build(),
        externalNotification = ModuleConfig.ExternalNotificationConfig.newBuilder().setEnabled(true).build(),
        channels = listOf(Channel.newBuilder().setIndex(0).setRoleValue(1).setSettings(ChannelSettings.newBuilder().setPsk(ByteString.copyFrom(byteArrayOf(1)))).build()),
    )
    val ready: Snapshot = Profile.planEfSetup(fresh, squad, true).writes.fold(fresh) { s, w -> s.applying(w) }
    val squadIndex: Int = ready.liveChannels.first { it.settings.name == squad.name }.index

    /** A squad friend heard on the squad channel at [heardMs], with that position (if any) from the same packet. */
    fun friend(num: Int, long: String, short: String, p: MeshProtos.Position?, heardMs: Long, idx: Int = squadIndex) = NodeEntry(num, user(num, long, short), p,
        if (p != null) idx else null, if (p != null) heardMs else null, heardMs, heardOnChannelMs = mapOf(idx to heardMs),
        positionsByChannel = if (p != null) mapOf(idx to com.efmesh.core.radio.ChannelFix(p, heardMs)) else emptyMap())

    val nodes = mapOf(
        ME to NodeEntry(ME, user(ME, "Sunny Owl", "SO"), pos(43.5208, -86.3668), null, NOW - 60_000, NOW - 30_000, batteryLevel = 78),
        0x22 to friend(0x22, "Alex", "ALX", pos(43.5224, -86.3622), NOW - 120_000),
        0x33 to friend(0x33, "Robin", "RBN", pos(43.5178, -86.3690), NOW - 40 * 60_000),
        0x44 to friend(0x44, "Kai", "KAI", null, NOW - 5 * 60_000),
    )

    private val messages = listOf(
        ChatMessage(1, 0x22, -1, squadIndex, "At Tripolee, left side by the big tree", NOW - 9 * 60_000, mine = false),
        ChatMessage(2, ME, -1, squadIndex, "On my way!", NOW - 8 * 60_000, mine = true, delivery = Delivery.HEARD),
        ChatMessage(3, 0x33, -1, squadIndex, "Grabbing water first", NOW - 6 * 60_000, mine = false),
        ChatMessage(4, ME, -1, squadIndex, "Meet at the Ranch Arena after?", NOW - 2 * 60_000, mine = true, delivery = Delivery.NOT_REPEATED),
        ChatMessage(5, 0x44, -1, 0, "Anyone selling a spare power bank?", NOW - 30 * 60_000, mine = false),
    )

    /** Meet here: Robin's older meeting point (replaced) and Alex's current one at the Ranch Arena. */
    val meetRadio by lazy {
        val f = com.efmesh.app.model.Meet::format
        RadioView(Link.Ready, RadioState(ready, nodes = nodes, configComplete = true), listOf(
            ChatMessage(10, 0x33, -1, squadIndex, f(com.efmesh.app.model.MeetPoint(43.51918, -86.36826, "Tripolee")), NOW - 25 * 60_000, mine = false),
            ChatMessage(1, 0x22, -1, squadIndex, "At Tripolee, left side by the big tree", NOW - 9 * 60_000, mine = false),
            ChatMessage(2, ME, -1, squadIndex, "On my way!", NOW - 8 * 60_000, mine = true, delivery = Delivery.HEARD),
            ChatMessage(11, 0x22, -1, squadIndex, f(com.efmesh.app.model.MeetPoint(43.52228, -86.36437, "Ranch Arena", "at 9")), NOW - 4 * 60_000, mine = false),
        ), "Meshtastic 9f2a")
    }

    /** Every state an own squad text can show (spec/PROTOCOL.md "Delivery states"), for the shot and the words test. */
    val broadcastStatesRadio by lazy {
        RadioView(Link.Ready, RadioState(ready, nodes = nodes, configComplete = true), listOf(
            ChatMessage(20, ME, -1, squadIndex, "Heading to the Ranch Arena", NOW - 12 * 60_000, mine = true, delivery = Delivery.HEARD),
            ChatMessage(21, 0x22, -1, squadIndex, "See you there", NOW - 11 * 60_000, mine = false),
            ChatMessage(22, ME, -1, squadIndex, "Saving you a spot by the sound booth", NOW - 6 * 60_000, mine = true, delivery = Delivery.NOT_REPEATED),
            ChatMessage(23, ME, -1, squadIndex, "Water refill at the camp?", NOW - 60_000, mine = true, delivery = Delivery.NOT_SENT, failReason = "the radio was busy; send it again"),
            ChatMessage(24, ME, -1, squadIndex, "Leaving now", NOW - 10_000, mine = true, delivery = Delivery.SENT),
            // W9-SENT: handed over, the radio hasn't taken it yet.
            ChatMessage(25, ME, -1, squadIndex, "Bring the blanket", NOW - 1_000, mine = true, delivery = Delivery.SENDING),
        ), "Meshtastic 9f2a")
    }

    /** A direct message to Alex that wasn't delivered (Why can't I talk's "wasn't delivered" step). */
    val dmNotDeliveredRadio by lazy {
        readyRadio.copy(messages = readyRadio.messages + ChatMessage(30, ME, 0x22, squadIndex, "Got my jacket?", NOW - 60_000, mine = true,
            delivery = Delivery.NOT_DELIVERED, failReason = "no radio answered"))
    }

    val none = RadioView()
    val freshRadio = RadioView(Link.Ready, RadioState(fresh, nodes = mapOf(ME to nodes.getValue(ME)), configComplete = true), emptyList(), "Meshtastic 9f2a")
    val readyRadio = RadioView(Link.Ready, RadioState(ready, nodes = nodes, configComplete = true), messages, "Meshtastic 9f2a")
    /** The same radio set up on a camp's Wi-Fi (efmesh-setup wifiSet): it sends reports itself, no phone uplink. */
    val wifiRadio = readyRadio.copy(state = readyRadio.state.copy(snapshot = ready.copy(
        network = org.meshtastic.proto.ConfigProtos.Config.NetworkConfig.newBuilder().setWifiEnabled(true).setWifiSsid("camp").build())))
    val loading = RadioView(Link.Downloading, RadioState(), emptyList(), "Meshtastic 9f2a")

    // ---- "Why can't I talk?" cases (TROUBLESHOOT-AUDIT P2-P5)
    private fun withSnap(snap: Snapshot) = readyRadio.copy(state = readyRadio.state.copy(snapshot = snap))
    private fun prec(snap: Snapshot, index: Int, p: Int): Snapshot = snap.channel(index)!!.let { c ->
        snap.withChannel(c.toBuilder().setSettings(c.settings.toBuilder().setModuleSettings(c.settings.moduleSettings.toBuilder().setPositionPrecision(p))).build()) }
    val forestIndex: Int = ready.liveChannels.first { com.efmesh.core.rules.Checker.classify(it) == "forest-chat" }.index
    /** Was connected, link dropped 4 min ago; the session still knows the battery. */
    val lostRadio = readyRadio.copy(link = Link.Lost("radio disconnected (status 8)", 1, 2000), lostAtMs = NOW - 4 * 60_000)
    val pairingRadio = none.copy(link = Link.Lost(com.efmesh.core.radio.LinkProblems.PAIRING + " (status 5)", 1, 2000))
    val notShowingRadio = none.copy(link = Link.Lost("couldn't connect to the radio", 3, 4000))
    /** LongFast, a Router, and firmware 2.6: two settings Set up fixes, one it can't. */
    val wrongSettingsRadio = withSnap(ready.copy(firmwareVersion = "2.6.11.60ec05e",
        lora = ready.lora.toBuilder().setModemPreset(Config.LoRaConfig.ModemPreset.LONG_FAST).build(),
        device = ready.device.toBuilder().setRole(Config.DeviceConfig.Role.ROUTER).build()))
    /** Nobody heard for 20+ minutes. */
    val outOfRangeRadio = readyRadio.copy(state = readyRadio.state.copy(nodes = mapOf(ME to nodes.getValue(ME),
        0x22 to friend(0x22, "Alex", "ALX", pos(43.5224, -86.3622), NOW - 50 * 60_000))))
    /** Five strangers heard on forest-chat in the last minutes; the squad last heard 3 hours ago. */
    val wrongSquadRadio = readyRadio.copy(state = readyRadio.state.copy(nodes = mapOf(ME to nodes.getValue(ME),
        0x22 to friend(0x22, "Alex", "ALX", pos(43.5224, -86.3622), NOW - 3 * 3600_000)) +
        (0x50..0x54).associateWith { NodeEntry(it, user(it, "Raver $it", "R$it"), null, null, null, NOW - 3 * 60_000, heardOnChannelMs = mapOf(forestIndex to NOW - 3 * 60_000)) }),
        messages = emptyList())
    /** Still on the sample squad (its key is on the public QR) instead of Glowworms. */
    val sampleSquadRadio = withSnap(ready.withChannel(ready.channel(squadIndex)!!.toBuilder().setSettings(ready.channel(squadIndex)!!.settings.toBuilder()
        .setName(com.efmesh.core.rules.SquadRules.PLACEHOLDER_NAME).setPsk(ByteString.copyFrom(com.efmesh.core.rules.B64.decode(com.efmesh.core.rules.SquadRules.PLACEHOLDER_KEY_B64)))).build()))
        .copy(messages = emptyList())
    /** The radio default chat has position on, so the automatic position goes there first. */
    val positionElsewhereRadio = withSnap(prec(ready, 0, 13)).copy(messages = emptyList())
    /** "Who can see where I am": squad off. */
    val squadLocationOffRadio = withSnap(prec(ready, squadIndex, 0)).copy(messages = emptyList())

    /** The real map package (efmesh-app/map/package), read from disk: the build passes its path as efmesh.mapDir. */
    val mapDir = java.io.File(System.getProperty("efmesh.mapDir") ?: "../../efmesh-app/map/package")
    val mapPackage: com.efmesh.app.model.MapPackage by lazy {
        com.efmesh.app.model.MapPackage.parse(mapDir.toURI().toString()) { java.io.File(mapDir, it).readText() }
    }
}
