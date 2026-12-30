// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.rules

import com.google.protobuf.ByteString
import org.meshtastic.proto.AppOnlyProtos.ChannelSet
import org.meshtastic.proto.ChannelProtos.ChannelSettings
import org.meshtastic.proto.ChannelProtos.ModuleSettings
import org.meshtastic.proto.ConfigProtos.Config.LoRaConfig
import java.security.SecureRandom

/** A squad: a private channel name + key. Keys never leave the phone except to the radio and the invite QR. */
data class Squad(val name: String, val keyBytes: ByteArray) {
    override fun equals(other: Any?) = other is Squad && other.name == name && other.keyBytes.contentEquals(keyBytes)
    override fun hashCode() = name.hashCode() * 31 + keyBytes.contentHashCode()
    override fun toString() = "Squad($name, ${keyBytes.size} bytes)" // never print the key
}

data class Check(val ok: Boolean, val errors: List<String>, val warnings: List<String>)
data class KeyCheck(val ok: Boolean, val bytes: ByteArray?, val errors: List<String>, val warnings: List<String>)
data class SquadLink(val ok: Boolean, val squads: List<Squad>, val add: Boolean?, val errors: List<String>)

/** EF Mesh squad step, ported from efmesh-setup src/squad.js (source of truth; keep behaviour identical). */
object SquadRules {
    const val NAME_MAX_BYTES = 11 // ChannelSettings.name max_size:12 includes the terminator
    val PUBLIC_NAMES = listOf("mediumfast", "longfast", "longturbo", "longslow", "longmoderate", "mediumslow",
        "shortfast", "shortslow", "shortturbo", "forest-chat", "weather", "primary", "primary channel")
    const val PLACEHOLDER_NAME = "chgme-squad"
    /** Placeholder squad key published in the efmesh.com QR (public by design; people are told to replace it). */
    const val PLACEHOLDER_KEY_B64 = "gr0KuFkTIM9Lp2hj5qlw41jNe9Trl3cJPzSVWlUkwMU="
    const val URL_PREFIX = "https://meshtastic.org/e/"
    const val FOREST_CHAT_KEY_B64 = "oU03W9b8s0vpL0IjhBIIHZtuW/sHui3QDhmlaOLflkk="
    /** 19 bits (~90 x 65 m at EF). Anyone with the public forest-chat key sees this. */
    const val FOREST_CHAT_PRECISION = 19

    private val rng = SecureRandom()

    /** Fresh 256-bit key from the platform CSPRNG. */
    fun generateKey(): ByteArray = ByteArray(32).also { rng.nextBytes(it) }

    fun checkName(name: String?, previouslyTyped: String? = null): Check {
        val errors = mutableListOf<String>(); val warnings = mutableListOf<String>()
        val n = (name ?: "").trim()
        if (n.isEmpty()) errors += "Give your squad a name."
        if (n.toByteArray(Charsets.UTF_8).size > NAME_MAX_BYTES) errors += "Squad names can be at most $NAME_MAX_BYTES characters (fewer with emoji)."
        if (n.isNotEmpty() && n.lowercase() in PUBLIC_NAMES) errors += "That name belongs to a public channel. Pick something only your squad knows."
        if (n == PLACEHOLDER_NAME) warnings += "That's the sample squad name. Pick your own."
        if (previouslyTyped != null && previouslyTyped.isNotEmpty() && previouslyTyped != n && previouslyTyped.lowercase() == n.lowercase())
            warnings += "Capitals don't match what you typed before. Squad names must match exactly, capitals included."
        return Check(errors.isEmpty(), errors, warnings)
    }

    fun checkKey(text: String?): KeyCheck {
        val errors = mutableListOf<String>(); val warnings = mutableListOf<String>()
        val bytes = try { B64.decode(text ?: "") } catch (e: IllegalArgumentException) {
            errors += "That doesn't look like a Meshtastic key. Copy it again from your friend."
            return KeyCheck(false, null, errors, warnings)
        }
        when {
            bytes.isEmpty() -> errors += "That key is empty: the channel would be unencrypted."
            bytes.size == 1 -> errors += "That's a public default key, so anyone could read your squad. Make a new squad instead."
            bytes.size != 16 && bytes.size != 32 -> errors += "Keys are 16 or 32 bytes; this one is ${bytes.size}."
        }
        if (bytes.size == 16) warnings += "This is a 128-bit key. It works, but new squads get 256-bit."
        if (B64.encode(bytes) == PLACEHOLDER_KEY_B64) errors += "That's the sample key from the public QR, so anyone who skipped this step can see you. Make a new squad."
        return KeyCheck(errors.isEmpty(), bytes, errors, warnings)
    }

    private fun settings(name: String, psk: ByteArray, prec: Int): ChannelSettings = ChannelSettings.newBuilder()
        .setName(name).setPsk(ByteString.copyFrom(psk)).setUplinkEnabled(false).setDownlinkEnabled(false)
        .setModuleSettings(ModuleSettings.newBuilder().setPositionPrecision(prec)).build()

    /** Squad-only ChannelSet in add mode. lora_config omitted (as Android's getChannelUrl(shouldAdd=true)). */
    fun buildInviteUrl(squad: Squad): String {
        val set = ChannelSet.newBuilder().addSettings(settings(squad.name, squad.keyBytes, 32)).build()
        return "$URL_PREFIX?add=true#${B64.url(set.toByteArray())}"
    }

    data class ParsedUrl(val add: Boolean, val set: ChannelSet)

    fun parseChannelUrl(url: String): ParsedUrl {
        val hash = url.substringAfter('#', "")
        require(hash.isNotEmpty()) { "no #fragment" }
        val set = ChannelSet.parseFrom(B64.decode(hash))
        return ParsedUrl(Regex("[?&]add=true", RegexOption.IGNORE_CASE).containsMatchIn(url), set)
    }

    /**
     * A full EF27 setup as one channel URL (Replace mode, includes radio settings): blank public
     * primary, the squad in slot 1, forest-chat in slot 2, Weather in slot 3. Without a squad it is the
     * public QR: the sample squad's key is public, so its position is off.
     */
    fun buildEfSetupUrl(squad: Squad? = null): String {
        val name = squad?.name ?: PLACEHOLDER_NAME
        val key = squad?.keyBytes ?: B64.decode(PLACEHOLDER_KEY_B64)
        val set = ChannelSet.newBuilder()
            .addSettings(settings("", byteArrayOf(1), 0))
            .addSettings(settings(name, key, if (squad != null) 32 else 0))
            .addSettings(settings("forest-chat", B64.decode(FOREST_CHAT_KEY_B64), FOREST_CHAT_PRECISION))
            .addSettings(settings("Weather", B64.decode("Ww=="), 0))
            .setLoraConfig(LoRaConfig.newBuilder().setUsePreset(true).setModemPreset(LoRaConfig.ModemPreset.MEDIUM_FAST)
                .setRegion(LoRaConfig.RegionCode.US).setHopLimit(3).setTxEnabled(true).setConfigOkToMqtt(true))
            .build()
        return "$URL_PREFIX#${B64.url(set.toByteArray())}"
    }

    private val LINK = Regex("""(?:https?://)?(?:www\.)?meshtastic\.org/e/[^\s#]*#([A-Za-z0-9_\-+/=]+)""", RegexOption.IGNORE_CASE)

    /**
     * Read a friend's squad out of a pasted or scanned Meshtastic link. Only real private channels
     * count: public keys (1 byte or less), forest-chat and the sample squad are never offered as a squad.
     */
    fun squadsFromLink(text: String?): SquadLink {
        val t = (text ?: "").trim()
        val m = LINK.find(t) ?: return SquadLink(false, emptyList(), null,
            listOf("That isn't a Meshtastic squad link. It should start with meshtastic.org/e/. Ask your friend to share it again."))
        val addFlag = Regex("[?&]add=true", RegexOption.IGNORE_CASE).containsMatchIn(t)
        val parsed = try { parseChannelUrl("$URL_PREFIX${if (addFlag) "?add=true" else ""}#${m.groupValues[1]}") } catch (e: Exception) {
            return SquadLink(false, emptyList(), null, listOf("That link looks cut off. Copy the whole thing, or scan the QR again."))
        }
        val squads = mutableListOf<Squad>(); val seen = mutableSetOf<String>()
        var sample = false
        for (s in parsed.set.settingsList) {
            val psk = s.psk.toByteArray()
            val b64 = B64.encode(psk)
            if (psk.size <= 1 || b64 == FOREST_CHAT_KEY_B64) continue
            if (b64 == PLACEHOLDER_KEY_B64) { sample = true; continue }
            if (psk.size != 16 && psk.size != 32) continue
            if (s.name.isEmpty() || b64 in seen) continue
            seen += b64
            squads += Squad(s.name, psk)
        }
        if (squads.isEmpty()) return SquadLink(false, squads, parsed.add, listOf(
            if (sample) "That's the sample squad from the public EF QR, not a real squad. Ask your friend for their own squad QR."
            else "That link has only public channels in it, no squad. Ask your friend to share their squad channel."))
        return SquadLink(true, squads, parsed.add, emptyList())
    }
}
