// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.rules

import com.google.protobuf.ByteString
import org.meshtastic.proto.AdminProtos.AdminMessage
import org.meshtastic.proto.ChannelProtos.Channel
import org.meshtastic.proto.ChannelProtos.ChannelSettings
import org.meshtastic.proto.ChannelProtos.ModuleSettings
import org.meshtastic.proto.ConfigProtos.Config

/** One row of the EF27 profile: section + values to write, and how a person finds it in the official app. */
data class ProfileRow(val id: String, val section: String, val values: Map<String, Any>, val where: String, val what: String, val why: String, val secret: String? = null)

/** A channel slot as the "what will change" screen shows it. position: "off" | "exact" | "about 90 m" | "approximate". */
data class SlotLabel(val name: String, val label: String, val position: String)

data class EfPlan(val writes: List<AdminMessage>, val layout: List<SlotLabel>, val kept: List<String>, val dropped: List<String>, val gateway: Boolean)

/** The EF27 settings profile (efmesh-setup src/profile.js, source of truth; keep behaviour identical). */
object Profile {
    val EF_PROFILE = listOf(
        ProfileRow("preset", "lora", linkedMapOf("usePreset" to true, "modemPreset" to Checker.PRESET.number, "region" to Checker.REGION.number, "hopLimit" to 3, "txEnabled" to true, "channelNum" to 0),
            "Radio Configuration → LoRa", "Preset: Medium Range - Fast. Region: United States. Max hops: 3. Frequency slot: 0.", "Same as 2026. Everyone at Forest is on it."),
        ProfileRow("role", "device", linkedMapOf("role" to Config.DeviceConfig.Role.CLIENT_VALUE, "rebroadcastMode" to Config.DeviceConfig.RebroadcastMode.ALL_VALUE),
            "Radio Configuration → Device", "Role: Client.", "Router and Repeater flood a crowded mesh."),
        ProfileRow("position", "position", linkedMapOf("positionBroadcastSecs" to 3600, "positionBroadcastSmartEnabled" to true, "broadcastSmartMinimumIntervalSecs" to 300, "broadcastSmartMinimumDistance" to 200, "gpsUpdateInterval" to 30),
            "Radio Configuration → Position", "Smart position: on. Minimum interval: 5 minutes. Minimum distance: 200 m (about 650 ft). Broadcast interval: 1 hour. GPS update: 30 seconds.", "Updates your squad when you move, and saves battery when you don't."),
        ProfileRow("telemetry", "telemetry", linkedMapOf("deviceTelemetryEnabled" to true, "deviceUpdateInterval" to 3600),
            "Module Configuration → Telemetry", "Device metrics: on, every 60 minutes.", "Battery and health for the network pages. Firmware 2.8 turns it off when you update."),
        ProfileRow("neighbor", "neighborInfo", linkedMapOf("enabled" to true, "updateInterval" to 14400, "transmitOverLora" to false),
            "Module Configuration → Neighbor Info", "On, every 4 hours. Transmit over LoRa: off.", "Shows which nodes hear which, without using airtime."),
        ProfileRow("notify", "externalNotification", linkedMapOf("enabled" to false),
            "Module Configuration → External Notification", "Off.", "Saves battery. Hundreds of nodes means hundreds of beeps."),
        ProfileRow("display", "display", linkedMapOf("units" to Config.DisplayConfig.DisplayUnits.IMPERIAL_VALUE, "screenOnSecs" to 30, "autoScreenCarouselSecs" to 0, "wakeOnTapOrMotion" to false),
            "Radio Configuration → Display", "Units: Imperial. Screen on: 30 seconds. Carousel: off. Wake on tap or motion: off.", "Feet and miles, and a screen that sleeps to save battery."),
        ProfileRow("sf", "storeForward", linkedMapOf("enabled" to false),
            "Module Configuration → Store & Forward", "Off.", "It floods a festival mesh."),
    )

    private fun pub(name: String, psk: ByteArray, prec: Int, uplink: Boolean): ChannelSettings = ChannelSettings.newBuilder()
        .setName(name).setPsk(ByteString.copyFrom(psk)).setUplinkEnabled(uplink).setDownlinkEnabled(false)
        .setModuleSettings(ModuleSettings.newBuilder().setPositionPrecision(prec)).build()

    /**
     * Plan the one-click EF setup. squad: the squad for slot 1 (new or joined), or null to keep the
     * node's own first real squad. Layout: 0 public primary (position off), 1 squad (exact, never
     * uploaded), forest-chat (19 bits; off when not sharing), Weather (off), then other private
     * channels with uplink off. The sample squad and duplicate public channels are dropped.
     */
    fun planEfSetup(snap: Snapshot, squad: Squad? = null, sharing: Boolean = true): EfPlan {
        val live = snap.liveChannels
        val real = live.filter { Checker.classify(it) == "squad" }
        val chosen: Squad? = squad ?: real.firstOrNull()?.let { Squad(it.settings.name, it.settings.psk.toByteArray()) }
        val others = live.filter {
            when (Checker.classify(it)) {
                "squad" -> chosen == null || B64.encode(it.settings.psk.toByteArray()) != B64.encode(chosen.keyBytes)
                "public-other" -> it.index != 0
                else -> false
            }
        }
        val gateway = sharing
        val slots = mutableListOf(pub("", byteArrayOf(1), 0, gateway))
        val labels = mutableListOf(SlotLabel("", "Public channel (everyone at Forest)", "off"))
        if (chosen != null) {
            slots += pub(chosen.name, chosen.keyBytes, 32, false)
            labels += SlotLabel(chosen.name, "Your squad", "exact")
        }
        val fcPrec = if (sharing) SquadRules.FOREST_CHAT_PRECISION else 0
        slots += pub("forest-chat", B64.decode(SquadRules.FOREST_CHAT_KEY_B64), fcPrec, gateway)
        labels += SlotLabel("forest-chat", "forest-chat (public chat)", if (fcPrec != 0) "about 90 m" else "off")
        slots += pub("Weather", B64.decode("Ww=="), 0, gateway)
        labels += SlotLabel("Weather", "Weather alerts", "off")

        val kept = mutableListOf<String>(); val dropped = mutableListOf<String>()
        for (c in others) {
            val k = Checker.classify(c); val s = c.settings
            if (slots.size >= 8) { dropped += s.name.ifEmpty { "channel ${c.index}" }; continue }
            val prec = if (k == "public-other") 0 else s.moduleSettings.positionPrecision
            slots += s.toBuilder().setUplinkEnabled(false).setDownlinkEnabled(false).setModuleSettings(ModuleSettings.newBuilder().setPositionPrecision(prec)).build()
            labels += SlotLabel(s.name, if (k == "squad") "Your other private channel" else "Other public channel",
                when { prec == 32 -> "exact"; prec != 0 -> "approximate"; else -> "off" })
            kept += s.name
        }
        for (c in live) if (Checker.classify(c) == "squad-placeholder") dropped += "${c.settings.name.ifEmpty { "chgme-squad" }} (the sample squad)"

        val writes = mutableListOf<AdminMessage>()
        for (i in 0 until 8) {
            val s = slots.getOrNull(i)
            val wasUsed = snap.channel(i)?.let { it.roleValue != 0 } ?: false
            if (s == null && !wasUsed) continue
            val ch = if (s != null) Channel.newBuilder().setIndex(i).setRoleValue(if (i == 0) 1 else 2).setSettings(s)
                     else Channel.newBuilder().setIndex(i).setRoleValue(0)
            writes += AdminMessage.newBuilder().setSetChannel(ch).build()
        }
        val fixes = mutableListOf<Fix>()
        EF_PROFILE.forEach { fixes += Fix.Settings(mapOf(it.section to it.values)) }
        fixes += Fix.Settings(mapOf("lora" to mapOf("configOkToMqtt" to sharing)))
        // Opted out: OK to MQTT alone isn't enough; the node's own uploading and the phone proxy go off too.
        if (!sharing) fixes += Fix.Settings(mapOf("mqtt" to linkedMapOf("enabled" to false, "proxyToClientEnabled" to false)))
        // Sharing: "MQTT via phone" on as well, unless the node is set up on Wi-Fi (then it sends directly).
        else fixes += Fix.Settings(mapOf("mqtt" to (EfMqtt.values() + ("proxyToClientEnabled" to !Checker.wifiSet(snap)))))
        writes += Writes.planWrites(snap, fixes)
        return EfPlan(writes, labels, kept, dropped, gateway)
    }

    /**
     * The sharing switch ("Battery and signal reports to EF Mesh") on its own, set exactly as [planEfSetup] sets those
     * fields for that choice, nothing else touched (same rule as the iPhone app's Profile.sharingWrites):
     * on: OK to MQTT, the whole EF MQTT preset (phone proxy unless the radio is on Wi-Fi), uplink on the public channels;
     * off: OK to MQTT off, MQTT and the phone proxy off, uplink off, and forest-chat's position off (the checker's
     * mqtt-optout and optout-forest-pos fixes). Turning it on does not bring forest-chat's rough position back: that
     * stays the person's own choice.
     */
    fun sharingWrites(snap: Snapshot, on: Boolean): List<AdminMessage> {
        val fixes = mutableListOf<Fix>(Fix.Settings(mapOf("lora" to mapOf("configOkToMqtt" to on))))
        fixes += if (on) Fix.Settings(mapOf("mqtt" to (EfMqtt.values() + ("proxyToClientEnabled" to !Checker.wifiSet(snap)))))
                 else Fix.Settings(mapOf("mqtt" to linkedMapOf("enabled" to false, "proxyToClientEnabled" to false)))
        for (c in snap.liveChannels) {
            val k = Checker.classify(c)
            if (k != "primary" && k != "forest-chat" && k != "weather") continue
            val f = linkedMapOf<String, Any>()
            if (c.settings.uplinkEnabled != on) f["uplinkEnabled"] = on
            if (!on && k == "forest-chat" && c.settings.moduleSettings.positionPrecision != 0) f["positionPrecision"] = 0
            if (f.isNotEmpty()) fixes += Fix.ChannelPatch(c.index, f)
        }
        return Writes.planWrites(snap, fixes)
    }

    /** The phone path's checklist: the same table, plus the channel and sharing rows the EF QR sets. */
    fun manualChecklist(): List<ProfileRow> = buildList {
        add(ProfileRow("channels", "", emptyMap(), "Channels", "Your squad sits right below the first channel, with position on and set to precise. forest-chat: about 90 m. Weather and the first channel: position off.",
            "Your node sends its automatic location to the first channel with position on. That should be your squad."))
        addAll(EF_PROFILE)
        add(ProfileRow("sharing", "", emptyMap(), "Radio Configuration → LoRa", "OK to MQTT: on. To opt out, turn it off and set forest-chat position to off.", "Shares anonymous mesh-health data. It's your choice."))
        add(ProfileRow("mqtt", "", emptyMap(), "Module Configuration → MQTT",
            "On. Address: ${EfMqtt.ADDRESS}. Username: ${EfMqtt.USERNAME}. Password: the one shown below. Root topic: ${EfMqtt.ROOT}. TLS: on. Encryption: on. JSON: off. Map reporting: off. MQTT client proxy (\"MQTT via phone\"): on, unless this node is on Wi-Fi (then off, so it sends over Wi-Fi). Then in Channels, turn Uplink on for the first channel, forest-chat and Weather only. Never on your squad.",
            "Makes your node a gateway: it passes public-channel data to EF Mesh so we can see dead spots. The phone proxy uses a little phone data (a few MB a day) and only works while the app is connected. Skip this if you opted out.",
            secret = EfMqtt.password))
    }
}
