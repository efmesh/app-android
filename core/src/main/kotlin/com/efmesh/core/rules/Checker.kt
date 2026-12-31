// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.rules

import org.meshtastic.proto.ChannelProtos.Channel
import org.meshtastic.proto.ConfigProtos.Config.DeviceConfig.Role
import org.meshtastic.proto.ConfigProtos.Config.LoRaConfig

enum class Severity { RED, YELLOW, INFO; val js get() = name.lowercase() }

/**
 * What a finding's "Fix" button does, in the same shapes as checker.js:
 *  - [Action]: "reflash", "channel0", "squad-step" (a flow, not a write)
 *  - [Settings]: { lora: {...}, mqtt: {...} } section patches
 *  - [ChannelPatch]: { channel: i, positionPrecision?, uplinkEnabled?, downlinkEnabled? }
 *  - [Swap]: { swapChannels: [a, b] }
 * Enum values are their protobuf numbers, as in the JS.
 */
sealed interface Fix {
    data class Action(val name: String) : Fix
    data class Settings(val sections: Map<String, Map<String, Any>>) : Fix
    data class ChannelPatch(val channel: Int, val values: Map<String, Any>) : Fix
    data class Swap(val a: Int, val b: Int) : Fix

    /** The JS object form, for comparing with the shared test vectors. */
    fun toJs(): Any = when (this) {
        is Action -> name
        is Settings -> sections
        is ChannelPatch -> linkedMapOf<String, Any>("channel" to channel) + values
        is Swap -> mapOf("swapChannels" to listOf(a, b))
    }
}

data class Finding(val sev: Severity, val id: String, val text: String, val fix: Fix?)

/** EF Mesh config checker, ported from efmesh-setup src/checker.js (source of truth; keep behaviour identical). */
object Checker {
    const val BUILD_VERSION = "2.8.4" // set at the May 15 freeze
    const val FLOOR = "2.7.0"
    val PRESET = LoRaConfig.ModemPreset.MEDIUM_FAST
    val REGION = LoRaConfig.RegionCode.US
    const val FOREST_CHAT_KEY_B64 = SquadRules.FOREST_CHAT_KEY_B64
    val PUBLIC_NAMES = listOf("", "MediumFast", "forest-chat", "Weather")
    /** Most precise position allowed on a public channel: the forest-chat cell size, 19 bits. */
    const val PUBLIC_PRECISION_MAX = SquadRules.FOREST_CHAT_PRECISION
    private val BAD_ROLES = setOf(Role.ROUTER_VALUE, Role.REPEATER_VALUE, Role.ROUTER_CLIENT_VALUE, Role.ROUTER_LATE_VALUE)

    fun parseVersion(v: String?): List<Int>? {
        val m = Regex("""^(\d+)\.(\d+)\.(\d+)""").find(v ?: "") ?: return null
        return m.groupValues.drop(1).map { it.toInt() }
    }

    /** <0, 0, >0, or null when either side isn't a version (JS NaN: every comparison false). */
    fun cmpVersion(a: String?, b: String?): Int? {
        val x = parseVersion(a) ?: return null; val y = parseVersion(b) ?: return null
        for (i in 0 until 3) if (x[i] != y[i]) return x[i] - y[i]
        return 0
    }

    /** EF builds carry ".ef<yy>" in the version string (e.g. 2.8.4.ef27-cf1f92e). */
    fun isEfBuild(v: String?): Boolean = Regex("""\.ef\d{2}\b""").containsMatchIn(v ?: "")

    fun wifiSet(s: Snapshot): Boolean = s.network.wifiEnabled && s.network.wifiSsid.isNotEmpty()

    /** No Wi-Fi (nRF52 boards): the node reaches MQTT only through the phone app's client proxy. */
    fun noWifi(s: Snapshot): Boolean {
        s.hasWifi?.let { return !it }
        val d = Devices.forHwModel(s.hwModel)
        return d.isNotEmpty() && d.all { it.arch == "nrf52" }
    }

    // Meshtastic's well-known default key, expanded (firmware defaultpsk). Firmware that stores the expanded
    // 16-byte form instead of the 1-byte index AQ== (the EF build does) is still on the public default key.
    // Index n (1..10) = this key with the last byte + (n - 1). Port of efmesh-setup checker.js.
    private val DEFAULT_PSK = byteArrayOf(
        0xd4.toByte(), 0xf1.toByte(), 0xbb.toByte(), 0x3a, 0x20, 0x29, 0x07, 0x59,
        0xf0.toByte(), 0xbc.toByte(), 0xff.toByte(), 0xab.toByte(), 0xcf.toByte(), 0x4e, 0x69, 0x01,
    )
    private fun expandedIndex(psk: ByteArray): Int {
        if (psk.size != 16) return 0
        for (i in 0 until 15) if (psk[i] != DEFAULT_PSK[i]) return 0
        val last = psk[15].toInt() and 0xff
        return if (last in 1..10) last else 0
    }
    /** A public key: none, a 1-byte default index, or an expanded default-family key. */
    fun isPublicKey(psk: ByteArray): Boolean = psk.size <= 1 || expandedIndex(psk) > 0
    /** Exactly the default primary key: AQ== or its expanded form. */
    fun isDefaultKey(psk: ByteArray): Boolean = (psk.size == 1 && psk[0].toInt() == 1) || expandedIndex(psk) == 1

    fun classify(ch: Channel): String {
        val s = ch.settings
        val psk = s.psk.toByteArray()
        if (ch.roleValue == 0) return "disabled"
        if (ch.roleValue == 1) return "primary"
        // By key, not name: the forest-chat and sample-squad keys are printed on public QRs.
        if (B64.encode(psk) == FOREST_CHAT_KEY_B64) return "forest-chat"
        if (s.name == "Weather" && isPublicKey(psk)) return "weather"
        if (isPublicKey(psk)) return "public-other"
        if (B64.encode(psk) == SquadRules.PLACEHOLDER_KEY_B64) return "squad-placeholder"
        return "squad"
    }

    private class K(val c: Channel, val kind: String, val prec: Int)

    private fun lt(a: String?, b: String) = cmpVersion(a, b)?.let { it < 0 } ?: false
    private fun ge(a: String?, b: String) = cmpVersion(a, b)?.let { it >= 0 } ?: false

    fun check(snap: Snapshot, sharingOptIn: Boolean = true): List<Finding> {
        val out = mutableListOf<Finding>()
        fun f(sev: Severity, id: String, text: String, fix: Fix?) { out += Finding(sev, id, text, fix) }
        val red = Severity.RED; val yellow = Severity.YELLOW; val info = Severity.INFO
        val v = snap.firmwareVersion
        if (ge(v, "3.0.0")) f(red, "fw-3x", "Your node is on $v. 3.x may not talk to most of the Forest mesh.", Fix.Action("reflash"))
        else if (lt(v, FLOOR)) f(red, "fw-old", "Your node is on $v. Below 2.7 your squad may not get your position and newer nodes may not hear you.", Fix.Action("reflash"))
        else if (lt(v, BUILD_VERSION)) f(yellow, "fw-behind", "Your node is on $v; the EF build is $BUILD_VERSION. Updating fixes bugs and saves battery.", Fix.Action("reflash"))

        val l = snap.lora
        if (!l.usePreset || l.modemPresetValue != PRESET.number)
            f(red, "preset", "Your radio isn't on MediumFast, so it can't hear the Forest mesh. (New 2.8 nodes often start on LongTurbo.)",
                Fix.Settings(mapOf("lora" to linkedMapOf("usePreset" to true, "modemPreset" to PRESET.number))))
        if (l.regionValue != REGION.number) f(red, "region", "Region isn't set to US.", Fix.Settings(mapOf("lora" to mapOf("region" to REGION.number))))

        val kinds = snap.liveChannels.map { K(it, classify(it), it.settings.moduleSettings.positionPrecision) }
        val prim = kinds.find { it.kind == "primary" }
        if (prim == null || prim.c.settings.name !in listOf("", "MediumFast") ||
            !isDefaultKey(prim.c.settings.psk.toByteArray()))
            f(red, "primary", "Channel 0 must be the default: blank name (or exactly \"MediumFast\") with key AQ==. \"Primary\" as a name won't connect.", Fix.Action("channel0"))

        val first = kinds.filter { it.prec != 0 }.minByOrNull { it.c.index }
        // Firmware sends the periodic position only to the FIRST channel with precision != 0.
        val exactSquad = kinds.find { it.kind == "squad" && it.prec == 32 }
        fun nm(k: K) = k.c.settings.name.ifEmpty { "channel 0" }
        when {
            first != null && first.kind == "squad-placeholder" -> Unit // red below (pos-placeholder-N)
            first != null && first.kind == "forest-chat" && exactSquad != null && exactSquad.c.index > first.c.index ->
                f(yellow, "pos-squad-after-forest", "Your automatic position goes to forest-chat (approximate) instead of ${nm(exactSquad)} (exact), because ${nm(exactSquad)} sits lower in your channel list. Move ${nm(exactSquad)} up.",
                    Fix.Swap(first.c.index, exactSquad.c.index))
            first != null && first.kind == "forest-chat" && first.prec <= PUBLIC_PRECISION_MAX && exactSquad == null -> Unit // by design
            first != null && !first.kind.startsWith("squad") ->
                f(red, "pos-first", "Your automatic position goes to ${nm(first)} (public), not your squad.", Fix.ChannelPatch(first.c.index, mapOf("positionPrecision" to 0)))
            first != null && first.kind == "squad" && first.prec != 32 && exactSquad != null ->
                f(yellow, "pos-squad-order", "Your automatic position goes to ${nm(first)} (approximate), not ${nm(exactSquad)} (exact). Move ${nm(exactSquad)} above ${nm(first)}, or turn off position on ${nm(first)}.",
                    Fix.ChannelPatch(first.c.index, mapOf("positionPrecision" to 0)))
        }
        for (k in kinds) {
            val pub = k.kind in listOf("primary", "forest-chat", "weather", "public-other")
            val s = k.c.settings
            if (pub && k.prec > PUBLIC_PRECISION_MAX)
                f(red, "pos-public-${k.c.index}", "${s.name.ifEmpty { "Channel 0" }} would share your exact location with anyone who asks.",
                    Fix.ChannelPatch(k.c.index, mapOf("positionPrecision" to if (k.kind == "forest-chat") SquadRules.FOREST_CHAT_PRECISION else 0)))
            if (!pub && s.uplinkEnabled)
                f(red, "uplink-${k.c.index}", "${s.name} is private but set to upload to MQTT.", Fix.ChannelPatch(k.c.index, mapOf("uplinkEnabled" to false)))
            if (s.downlinkEnabled)
                f(red, "downlink-${k.c.index}", "${s.name.ifEmpty { "Channel 0" }} has MQTT downlink on. EF uses uplink only.", Fix.ChannelPatch(k.c.index, mapOf("downlinkEnabled" to false)))
            if (k.kind == "squad-placeholder")
                f(yellow, "placeholder", "You're still on the sample squad key, so anyone else who skipped this step can see you. Make a new squad (30 seconds)?", Fix.Action("squad-step"))
            if (k.kind == "squad-placeholder" && k.prec != 0)
                f(red, "pos-placeholder-${k.c.index}", "${nm(k)} is the sample squad: its key is printed on the public QR, so anyone can read the position it shares. Fix turns position off there.",
                    Fix.ChannelPatch(k.c.index, mapOf("positionPrecision" to 0)))
            if (k.kind == "squad" && k.prec != 32)
                f(info, "squad-prec-${k.c.index}", "${s.name}: turn on precise position so your squad can find you.", Fix.ChannelPatch(k.c.index, mapOf("positionPrecision" to 32)))
        }
        // EF build only: every channel with position on (besides the most precise) gets its own copy every 30 min.
        if (isEfBuild(v)) {
            val best = kinds.filter { it.prec != 0 }.sortedWith(compareBy<K>({ -it.prec }, { it.c.index })).firstOrNull()
            for (k in kinds)
                if (k !== best && k.kind == "squad" && k.prec > PUBLIC_PRECISION_MAX)
                    f(info, "ef-copy-${k.c.index}", "${nm(k)} also gets a copy of your exact position every 30 minutes. Fine if you trust everyone on ${nm(k)}; otherwise lower its precision.",
                        Fix.ChannelPatch(k.c.index, mapOf("positionPrecision" to PUBLIC_PRECISION_MAX)))
        }
        if (kinds.none { it.kind.startsWith("squad") }) f(info, "no-squad", "No squad yet. Make one, or join your friends'.", Fix.Action("squad-step"))

        if (snap.device.roleValue in BAD_ROLES) f(red, "role", "Attendee nodes must be Client, not Router or Repeater.", Fix.Settings(mapOf("device" to mapOf("role" to Role.CLIENT_VALUE))))
        if (snap.storeForward.enabled) f(red, "sf", "Store & Forward floods the festival mesh. Turn it off.", Fix.Settings(mapOf("storeForward" to mapOf("enabled" to false))))
        if (!snap.telemetry.deviceTelemetryEnabled) f(yellow, "telemetry", "Device health reports are off (2.8 turns them off on upgrade). They help us spot dead zones.",
            Fix.Settings(mapOf("telemetry" to linkedMapOf("deviceTelemetryEnabled" to true, "deviceUpdateInterval" to 3600))))
        if (sharingOptIn && !l.configOkToMqtt) f(info, "mqtt-consent", "Mesh-health sharing is off. That's fine. Turn it on to help the busy map.", Fix.Settings(mapOf("lora" to mapOf("configOkToMqtt" to true))))
        val mq = snap.mqtt
        if (sharingOptIn && !wifiSet(snap) && !mq.proxyToClientEnabled)
            f(yellow, "mqtt-proxy", "Your node can't reach the EF server without your phone. Fix turns on MQTT via phone (it uses a little phone data while the app is connected).",
                Fix.Settings(mapOf("mqtt" to mapOf("proxyToClientEnabled" to true))))
        if (sharingOptIn && wifiSet(snap) && mq.proxyToClientEnabled)
            f(yellow, "mqtt-proxy-wifi", "Your node is on Wi-Fi but set to send MQTT through your phone, so it sends nothing when the phone isn't connected. Fix turns MQTT via phone off so it sends over Wi-Fi.",
                Fix.Settings(mapOf("mqtt" to mapOf("proxyToClientEnabled" to false))))
        if (!sharingOptIn && (l.configOkToMqtt || mq.enabled || mq.proxyToClientEnabled))
            f(yellow, "mqtt-optout", "You chose not to share, but your node is still set to share with MQTT. Fix turns it off.",
                Fix.Settings(linkedMapOf("lora" to mapOf("configOkToMqtt" to false), "mqtt" to linkedMapOf("enabled" to false, "proxyToClientEnabled" to false))))
        if (!sharingOptIn)
            for (k in kinds.filter { it.kind == "forest-chat" && it.prec != 0 })
                f(yellow, "optout-forest-pos-${k.c.index}", "You chose not to share, but forest-chat still sends your rough area (about 90 m) to anyone with that public channel. Fix turns forest-chat position off.",
                    Fix.ChannelPatch(k.c.index, mapOf("positionPrecision" to 0)))

        return out.sortedBy { it.sev.ordinal } // stable, like Array.prototype.sort
    }
}
