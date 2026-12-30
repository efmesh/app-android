// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.rules

import com.google.protobuf.ByteString
import org.meshtastic.proto.AdminProtos.AdminMessage
import org.meshtastic.proto.ChannelProtos.Channel
import org.meshtastic.proto.ChannelProtos.ChannelSettings
import org.meshtastic.proto.ChannelProtos.ModuleSettings
import org.meshtastic.proto.ConfigProtos.Config
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig

/**
 * Turn checker fixes into admin writes (efmesh-setup src/client.js planWrites, pickSquadSlot,
 * shareCandidates, squadWrite). Meshtastic replaces a whole section on set, so each write starts from
 * the node's current section and overlays only the fixed fields.
 */
object Writes {
    val CONFIG_SECTIONS = listOf("lora", "device", "position", "display")
    val MODULE_SECTIONS = listOf("telemetry", "storeForward", "mqtt", "neighborInfo", "externalNotification")

    private fun int(v: Any) = (v as Number).toInt()
    private fun bool(v: Any) = v as Boolean
    private fun unknown(sec: String, k: String): Nothing = throw IllegalArgumentException("no field $sec.$k in the EF patch table")

    fun patchConfig(snap: Snapshot, sec: String, cur: Config?, vals: Map<String, Any>): Config {
        val b = Config.newBuilder()
        when (sec) {
            "lora" -> { val x = (cur?.lora ?: snap.lora).toBuilder()
                for ((k, v) in vals) when (k) {
                    "usePreset" -> x.usePreset = bool(v); "modemPreset" -> x.modemPresetValue = int(v); "region" -> x.regionValue = int(v)
                    "hopLimit" -> x.hopLimit = int(v); "txEnabled" -> x.txEnabled = bool(v); "channelNum" -> x.channelNum = int(v)
                    "configOkToMqtt" -> x.configOkToMqtt = bool(v); else -> unknown(sec, k) }
                b.setLora(x) }
            "device" -> { val x = (cur?.device ?: snap.device).toBuilder()
                for ((k, v) in vals) when (k) { "role" -> x.roleValue = int(v); "rebroadcastMode" -> x.rebroadcastModeValue = int(v); else -> unknown(sec, k) }
                b.setDevice(x) }
            "position" -> { val x = (cur?.position ?: snap.position).toBuilder()
                for ((k, v) in vals) when (k) {
                    "positionBroadcastSecs" -> x.positionBroadcastSecs = int(v); "positionBroadcastSmartEnabled" -> x.positionBroadcastSmartEnabled = bool(v)
                    "broadcastSmartMinimumIntervalSecs" -> x.broadcastSmartMinimumIntervalSecs = int(v); "broadcastSmartMinimumDistance" -> x.broadcastSmartMinimumDistance = int(v)
                    "gpsUpdateInterval" -> x.gpsUpdateInterval = int(v); else -> unknown(sec, k) }
                b.setPosition(x) }
            "display" -> { val x = (cur?.display ?: snap.display).toBuilder()
                for ((k, v) in vals) when (k) {
                    "units" -> x.unitsValue = int(v); "screenOnSecs" -> x.screenOnSecs = int(v)
                    "autoScreenCarouselSecs" -> x.autoScreenCarouselSecs = int(v); "wakeOnTapOrMotion" -> x.wakeOnTapOrMotion = bool(v); else -> unknown(sec, k) }
                b.setDisplay(x) }
            else -> unknown(sec, "*")
        }
        return b.build()
    }

    fun patchModule(snap: Snapshot, sec: String, cur: ModuleConfig?, vals: Map<String, Any>): ModuleConfig {
        val b = ModuleConfig.newBuilder()
        when (sec) {
            "telemetry" -> { val x = (cur?.telemetry ?: snap.telemetry).toBuilder()
                for ((k, v) in vals) when (k) { "deviceTelemetryEnabled" -> x.deviceTelemetryEnabled = bool(v); "deviceUpdateInterval" -> x.deviceUpdateInterval = int(v); else -> unknown(sec, k) }
                b.setTelemetry(x) }
            "storeForward" -> { val x = (cur?.storeForward ?: snap.storeForward).toBuilder()
                for ((k, v) in vals) when (k) { "enabled" -> x.enabled = bool(v); else -> unknown(sec, k) }
                b.setStoreForward(x) }
            "neighborInfo" -> { val x = (cur?.neighborInfo ?: snap.neighborInfo).toBuilder()
                for ((k, v) in vals) when (k) { "enabled" -> x.enabled = bool(v); "updateInterval" -> x.updateInterval = int(v); "transmitOverLora" -> x.transmitOverLora = bool(v); else -> unknown(sec, k) }
                b.setNeighborInfo(x) }
            "externalNotification" -> { val x = (cur?.externalNotification ?: snap.externalNotification).toBuilder()
                for ((k, v) in vals) when (k) { "enabled" -> x.enabled = bool(v); else -> unknown(sec, k) }
                b.setExternalNotification(x) }
            "mqtt" -> { val x = (cur?.mqtt ?: snap.mqtt).toBuilder()
                for ((k, v) in vals) when (k) {
                    "address" -> x.address = v as String; "username" -> x.username = v as String; "password" -> x.password = v as String; "root" -> x.root = v as String
                    "enabled" -> x.enabled = bool(v); "tlsEnabled" -> x.tlsEnabled = bool(v); "encryptionEnabled" -> x.encryptionEnabled = bool(v)
                    "jsonEnabled" -> x.jsonEnabled = bool(v); "mapReportingEnabled" -> x.mapReportingEnabled = bool(v); "proxyToClientEnabled" -> x.proxyToClientEnabled = bool(v)
                    else -> unknown(sec, k) }
                b.setMqtt(x) }
            else -> unknown(sec, "*")
        }
        return b.build()
    }

    private fun patchChannel(c: Channel, vals: Map<String, Any>): Channel {
        val s = c.settings.toBuilder()
        for ((k, v) in vals) when (k) {
            "positionPrecision" -> s.setModuleSettings(s.moduleSettings.toBuilder().setPositionPrecision(int(v)))
            "uplinkEnabled" -> s.uplinkEnabled = bool(v)
            "downlinkEnabled" -> s.downlinkEnabled = bool(v)
            else -> unknown("channel", k)
        }
        return c.toBuilder().setSettings(s).build()
    }

    /** Fixes that change settings; actions ("reflash", ...) are skipped, as in the JS. */
    fun planWrites(snap: Snapshot, fixes: List<Fix?>): List<AdminMessage> {
        val cfg = LinkedHashMap<String, Config>(); val mod = LinkedHashMap<String, ModuleConfig>(); val chans = sortedMapOf<Int, Channel>()
        for (f in fixes) when (f) {
            null, is Fix.Action -> Unit
            is Fix.Settings -> for ((sec, vals) in f.sections) {
                if (sec in CONFIG_SECTIONS) cfg[sec] = patchConfig(snap, sec, cfg[sec], vals)
                else if (sec in MODULE_SECTIONS) mod[sec] = patchModule(snap, sec, mod[sec], vals)
            }
            is Fix.Swap -> {
                // Swap two secondary slots (never slot 0): each slot keeps its index, takes the other's settings.
                require(f.a != 0 && f.b != 0) { "refusing to move the primary channel" }
                val ca = chans[f.a] ?: snap.channel(f.a)!!; val cb = chans[f.b] ?: snap.channel(f.b)!!
                chans[f.a] = ca.toBuilder().setRole(cb.role).setSettings(cb.settings).build()
                chans[f.b] = cb.toBuilder().setRole(ca.role).setSettings(ca.settings).build()
            }
            is Fix.ChannelPatch -> chans[f.channel] = patchChannel(chans[f.channel] ?: snap.channel(f.channel)!!, f.values)
        }
        val writes = mutableListOf<AdminMessage>()
        for (c in cfg.values) writes += AdminMessage.newBuilder().setSetConfig(c).build()
        for (m in mod.values) writes += AdminMessage.newBuilder().setSetModuleConfig(m).build()
        for (c in chans.values) writes += AdminMessage.newBuilder().setSetChannel(c).build()
        return writes
    }

    /** Where a new or joined squad goes: the placeholder's slot, else the first free secondary slot (1-7); null = all used. */
    fun pickSquadSlot(snap: Snapshot): Int? {
        snap.channels.filterNotNull().find { Checker.classify(it) == "squad-placeholder" }?.let { return it.index }
        for (i in 1 until 8) { val c = snap.channel(i); if (c == null || c.roleValue == 0) return i }
        return null
    }

    /** Private channels the person may choose to share (real squads only). */
    fun shareCandidates(snap: Snapshot): List<Channel> = snap.channels.filterNotNull().filter { it.roleValue != 0 && Checker.classify(it) == "squad" }

    fun squadWrite(index: Int, squad: Squad): AdminMessage = AdminMessage.newBuilder().setSetChannel(
        Channel.newBuilder().setIndex(index).setRole(Channel.Role.SECONDARY).setSettings(
            ChannelSettings.newBuilder().setName(squad.name).setPsk(ByteString.copyFrom(squad.keyBytes))
                .setUplinkEnabled(false).setDownlinkEnabled(false)
                .setModuleSettings(ModuleSettings.newBuilder().setPositionPrecision(32)))).build()
}
