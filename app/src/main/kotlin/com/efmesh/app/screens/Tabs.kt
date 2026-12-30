// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.screens

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efmesh.app.model.PlainWords
import com.efmesh.app.model.RadioView
import com.efmesh.app.ui.BigButton
import com.efmesh.app.ui.ButtonStyle
import com.efmesh.app.ui.InfoCard
import com.efmesh.app.ui.Kind
import com.efmesh.app.ui.LocalPalette
import com.efmesh.app.ui.SectionTitle
import com.efmesh.app.ui.StatusLine
import com.efmesh.app.ui.ThemeMode
import com.efmesh.core.radio.Delivery
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.NodeEntry
import com.efmesh.core.rules.Checker

/** The bar at the top of every tab: is my radio connected? Tap it for the radio sheet. */
@Composable
fun RadioPill(radio: RadioView, onClick: () -> Unit) {
    val p = LocalPalette.current
    val (kind, words) = if (radio.demo) Kind.INFO to "Demo radio (not real)" else when (radio.link) {
        Link.Ready -> Kind.GOOD to "Connected to ${PlainWords.radioLabel(radio.radioName).replaceFirstChar { it.lowercase() }}"
        Link.Downloading -> Kind.INFO to "Reading your radio…"
        is Link.Connecting -> Kind.INFO to "Connecting…"
        is Link.Lost -> Kind.WARN to "Radio out of reach. Trying again…"
        else -> Kind.BAD to "Radio not connected. Tap to connect."
    }
    val color = when (kind) { Kind.GOOD -> p.good; Kind.WARN -> p.warn; Kind.BAD -> p.bad; Kind.INFO -> p.secondary }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(p.card).clickable(role = Role.Button, onClick = onClick)
        // Live: "Connecting…" -> "Connected to radio 9f2a" -> "Radio out of reach" is said as it changes.
        .semantics(mergeDescendants = true) { contentDescription = "$words. Opens your radio"; liveRegion = LiveRegionMode.Polite }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(10.dp))
        Text(words, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = p.secondary)
    }
}

@Composable
fun TabPage(announce: String? = null, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(p.background).statusBarsPadding().verticalScroll(rememberScrollState(if (com.efmesh.app.ui.LocalScrolledToEnd.current) Int.MAX_VALUE else 0)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) { content() }
        // Over the page, not in the column: it takes no room.
        if (announce != null) com.efmesh.app.ui.LiveAnnouncer(announce)
    }
}

@Composable
fun PageTitle(text: String) {
    // lineHeight set: the theme's default is for body text and makes a wrapped title overlap at large font sizes.
    Text(text, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, color = LocalPalette.current.text, modifier = Modifier.semantics { heading() })
}

@Composable
fun BackRow(onBack: () -> Unit) {
    IconButton(onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = LocalPalette.current.text) }
}

@Composable
fun MemberDot(n: NodeEntry, size: Int = 44, stale: Boolean = false) {
    // Decorative: the name is always written next to it, so TalkBack skips the letter.
    Box(Modifier.size(size.dp).clip(CircleShape).background(SQUAD_COLORS[squadColor(n.num)].copy(alpha = if (stale) 0.4f else 1f)).clearAndSetSemantics {},
        contentAlignment = Alignment.Center) {
        // A fixed circle: the letter keeps its size at large text (it is decorative; the name beside it grows).
        val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        Text(n.name.take(1).uppercase(), color = LocalPalette.current.staleInitial(stale), fontWeight = FontWeight.Bold, fontSize = (size / 2 / scale).sp,
            lineHeight = (size / 2 / scale * 1.15f).sp)
    }
}

/** A position older than [STALE_MS] (15 min): drawn faded, "may have moved" (UX F29). */
fun isStale(n: NodeEntry, nowMs: Long) = nowMs - (n.positionTimeMs ?: n.lastHeardMs ?: 0L) > STALE_MS

/** Squad tab: who's in it, when we last heard them, invite, join another. */
@Composable
fun SquadTab(radio: RadioView, nowMs: Long, onRadio: () -> Unit, onInvite: () -> Unit, onStart: () -> Unit, onJoin: () -> Unit,
             onMessage: (NodeEntry) -> Unit, onRename: () -> Unit, onPrivacy: () -> Unit = {}, onFind: (NodeEntry) -> Unit = {}) {
    val p = LocalPalette.current
    TabPage {
        RadioPill(radio, onRadio)
        // You first, with Change right there (UX F30).
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(14.dp)).background(p.card).clickable(enabled = radio.connected, role = Role.Button, onClick = onRename)
            .semantics(mergeDescendants = true) { contentDescription = "You: ${radio.state.me?.name ?: "no name yet"}. Change your name" }.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("You: ", fontSize = 18.sp, color = p.secondary)
            Text(radio.state.me?.name ?: "no name yet", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.weight(1f), maxLines = 2)
            if (radio.connected) Text("Change", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.accent)
        }
        HelpRow(Icons.Filled.LocationOn, "Who can see where I am", privacySummary(radio), onPrivacy)
        val sq = radio.squad
        if (sq == null) {
            PageTitle("No squad yet")
            Text("Start one, or join your friends'.", fontSize = 19.sp, color = p.secondary)
            BigButton("Join my friends' squad", onClick = onJoin)
            BigButton("Start a squad", style = ButtonStyle.SECONDARY, onClick = onStart)
        } else {
            PageTitle(sq.second.name)
            Text("Your squad", fontSize = 19.sp, color = p.secondary)
            val members = radio.squadMembers(nowMs)
            if (members.isEmpty()) InfoCard { StatusLine(Kind.INFO, "No one from your squad heard yet. They show up here when their radios are near.") }
            for (n in members) {
                val stale = isStale(n, nowMs)
                val heard = "Last heard ${PlainWords.ago(n.lastHeardMs, nowMs)}" + when { n.latitude == null -> ". No location from them yet."; stale -> ", may have moved"; else -> "" }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.card).padding(12.dp)) {
                    Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                        MemberDot(n, stale = stale); Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(n.name, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = if (stale) p.secondary else p.text)
                            Text(heard, fontSize = 15.sp, color = p.secondary)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        androidx.compose.material3.TextButton({ onMessage(n) }, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Message ${n.name}" }) { Text("Message", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.accent) }
                        if (n.latitude != null) androidx.compose.material3.TextButton({ onFind(n) }, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Find ${n.name} on the map" }) { Text("Find", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.accent) }
                    }
                }
            }
            BigButton("Invite friends", Icons.Filled.Share, onClick = onInvite)
            BigButton("Join a different squad", style = ButtonStyle.SECONDARY, onClick = onJoin)
        }
    }
}

/** One line for the Squad tab: what the squad and forest-chat get today. */
fun privacySummary(radio: RadioView): String {
    if (!radio.state.configComplete) return "Connect your radio to see and change this."
    fun word(prec: Int?) = when { prec == null -> null; prec == 0 -> "off"; prec >= 32 -> "exact spot"; else -> "rough area" }
    val sq = radio.squad?.let { word(radio.snapshot.channel(it.first)?.settings?.moduleSettings?.positionPrecision) }
    val fc = word(radio.snapshot.liveChannels.firstOrNull { Checker.classify(it) == "forest-chat" }?.settings?.moduleSettings?.positionPrecision)
    val now = listOfNotNull(sq?.let { "Squad: $it" }, fc?.let { "Forest: $it" }).joinToString(" · ").ifEmpty { "Nothing shared yet" }
    return if (radio.connected) now else "$now (when last connected)"
}

@Composable
fun HelpRow(icon: ImageVector, title: String, detail: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(14.dp)).background(p.card).clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) {}.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = p.accent, modifier = Modifier.size(30.dp)); Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = p.text)
            Text(detail, fontSize = 15.sp, color = p.secondary)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = p.secondary)
    }
}

@Composable
fun HelpTab(radio: RadioView, sharing: Boolean, onRadio: () -> Unit, onWhy: () -> Unit, onCheck: () -> Unit, onTips: () -> Unit, onWeb: () -> Unit, onAdvanced: () -> Unit) {
    TabPage {
        RadioPill(radio, onRadio)
        PageTitle("Help")
        // Emergency first, where nobody has to scroll for it; one distinct icon per row (UX F43).
        InfoCard { StatusLine(Kind.WARN, "Emergency? Find staff or a medical tent. Don't rely on this app or your radio for emergencies.") }
        HelpRow(Icons.Filled.Email, WHY_TITLE, "What to fix first, step by step", onWhy)
        HelpRow(Icons.Filled.CheckCircle, "Check my radio for Forest", forestCheckWords(radio, sharing), onCheck)
        HelpRow(Icons.Filled.Star, "Battery and range tips", "Make it last all weekend", onTips)
        HelpRow(Icons.Filled.Info, "More help on efmesh.com", "Opens the website", onWeb)
        HelpRow(Icons.Filled.Settings, "Advanced", "Settings for people who know radios", onAdvanced)
    }
}

/** The Forest check line: with the radio out of reach it says when it was last checked, never a live "Ready" (UX F34). */
fun forestCheckWords(radio: RadioView, sharing: Boolean): String = when {
    !radio.state.configComplete -> "Connect your radio to check it"
    !radio.connected -> if (radio.isEfReady(sharing)) "Last checked while connected: ready" else "Last checked while connected: needs changes"
    radio.isEfReady(sharing) -> "Ready for Electric Forest"
    else -> "See what needs changing"
}

val TIPS = listOf(
    "Wear the radio high: a shoulder strap or the top of your bag beats a pocket.",
    "Charge it every night at camp. A small power bank gets you through the day.",
    "Your radio sends and receives messages with the app closed. If your radio has no GPS, your squad only sees where you are while EF Mesh is open, unless you turn on \"Keep sharing in the background\" in Advanced.",
    "Crowds block signal. Messages get through better from higher ground or near stages.",
    "Keep messages short. One message every few seconds is plenty.",
)

@Composable
fun TipsScreen(onBack: () -> Unit) = TabPage {
    BackRow(onBack); PageTitle("Battery and range")
    InfoCard { TIPS.forEach { StatusLine(Kind.INFO, it) } }
}

@Composable
internal fun ToggleRow(title: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val p = LocalPalette.current
    // The whole row is the switch (one TalkBack stop, "Title, on, switch"; the words are tappable too).
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 18.sp, color = if (enabled) p.text else p.secondary, modifier = Modifier.weight(1f))
        Switch(on, null, enabled = enabled, colors = SwitchDefaults.colors(checkedTrackColor = p.accent, checkedThumbColor = p.onAccent))
    }
}

@Composable
private fun Labeled(label: String, value: String) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        // Both sides may wrap (large text): a long value never squeezes the label to nothing.
        Text(label, fontSize = 16.sp, color = p.secondary, modifier = Modifier.weight(1f, fill = false))
        Text(value, fontSize = 16.sp, color = p.text, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f, fill = false).padding(start = 8.dp))
    }
}

/** Jargon is allowed here (PRODUCT rule 1): this is for people who know radios. */
@Composable
fun AdvancedScreen(radio: RadioView, theme: ThemeMode, onTheme: (ThemeMode) -> Unit, sharing: Boolean, onSharing: (Boolean) -> Unit,
                   phoneUplink: Boolean, onPhoneUplink: (Boolean) -> Unit, bgLocation: Boolean, onBgLocation: (Boolean) -> Unit,
                   attribution: String, showRaw: Boolean, onShowRaw: () -> Unit, onExportLog: () -> Unit, onOfficialApp: () -> Unit,
                   onForget: () -> Unit, onBack: () -> Unit, onLicence: () -> Unit = {},
                   /** Phone uplink state in radio words (Advanced may use jargon); null in builds without the uplink. */
                   uplinkStatus: String? = null,
                   /** The phone uplink's switch and forest-chat on its own, moved here from Who can see where I am (Lead decision after UX-4). */
                   uplink: UplinkRow = UplinkRow.HIDDEN, forest: (@Composable () -> Unit)? = null) {
    val p = LocalPalette.current
    val snap = radio.snapshot
    TabPage {
        BackRow(onBack); PageTitle("Advanced")
        SectionTitle("Look")
        InfoCard(Modifier.selectableGroup()) { ThemeMode.entries.forEach { m ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(m == theme, role = Role.RadioButton) { onTheme(m) }, verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.RadioButton(m == theme, null); Spacer(Modifier.width(8.dp)); Text(m.words, fontSize = 17.sp, color = p.text)
            }
        } }
        SectionTitle("Sharing")
        InfoCard {
            ToggleRow("Sharing with EF Mesh", sharing, onChange = onSharing)
            Text("Network health (battery, signal, rough area) goes to EF Mesh over MQTT. ${PlainWords.NEVER_SENT} ${PlainWords.FOREST_PUBLIC} Off also turns forest-chat's rough position off, as the setup page does. Also in Squad > Who can see where I am.",
                fontSize = 14.sp, color = p.secondary)
        }
        if (forest != null) InfoCard { forest() }
        when (uplink) {
            UplinkRow.HIDDEN -> Unit
            UplinkRow.RADIO_WIFI -> InfoCard { Text(UPLINK_TITLE, fontSize = 18.sp, color = p.text); StatusLine(Kind.INFO, UPLINK_RADIO_WIFI) }
            // A phone setting, not a radio one: it saves with the radio away and never restarts the radio.
            UplinkRow.SHOWN -> InfoCard {
                ToggleRow(UPLINK_TITLE, phoneUplink && sharing, enabled = sharing, onChange = onPhoneUplink)
                Text(if (sharing) UPLINK_WHAT else UPLINK_REPORTS_OFF, fontSize = 14.sp, color = p.secondary)
                if (uplinkStatus != null) Labeled("Phone uplink (MQTT client proxy)", uplinkStatus)
            }
        }
        SectionTitle("Location")
        InfoCard {
            ToggleRow("Keep sharing in the background", bgLocation, onChange = onBgLocation)
            Text("Gives your radio the phone's GPS while the app is closed. Only matters for radios without GPS. Uses more phone battery.", fontSize = 14.sp, color = p.secondary)
        }
        SectionTitle("Radio")
        InfoCard {
            Labeled("Name", radio.state.me?.name ?: "?")
            Labeled("Node", radio.state.myNodeNum?.let { NodeEntry.idString(it) } ?: "?")
            Labeled("Hardware", if (snap.hwModel != 0) "${snap.hwModel}" else "?")
            Labeled("Firmware", snap.firmwareVersion ?: "?")
            Labeled("Region / preset", "${snap.lora.region} / ${snap.lora.modemPreset}")
            Labeled("Role", "${snap.device.role}")
            Labeled("Nodes heard", "${radio.state.nodes.size - (if (radio.state.myNodeNum != null) 1 else 0)}")
        }
        SectionTitle("Channels")
        InfoCard { snap.liveChannels.forEach { c ->
            Labeled("${c.index}: ${c.settings.name.ifEmpty { "(default)" }}", "${Checker.classify(c)}, precision ${c.settings.moduleSettings.positionPrecision}")
        } }
        SectionTitle("Tools")
        BigButton(if (showRaw) "Hide raw settings" else "Show raw settings", style = ButtonStyle.SECONDARY, onClick = onShowRaw)
        if (showRaw) Text(snap.toString(), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = p.text)
        BigButton("Export connection log", style = ButtonStyle.SECONDARY, onClick = onExportLog)
        BigButton("Open the official Meshtastic app", style = ButtonStyle.SECONDARY, onClick = onOfficialApp)
        BigButton("Forget this radio", style = ButtonStyle.SECONDARY, onClick = onForget)
        SectionTitle("About")
        InfoCard {
            Text("EF Mesh is free software (GPL-3.0-or-later). Not made by Electric Forest or Meshtastic.", fontSize = 16.sp, color = p.text)
            Text(attribution, fontSize = 13.sp, color = p.secondary)
        }
        BigButton("Source code and licence", style = ButtonStyle.SECONDARY, onClick = onLicence)
    }
}

/**
 * Where the source code lives. Placeholder until the repository is public (the owner decides the
 * address before any store upload); the screen says so instead of showing a made-up link.
 */
const val SOURCE_URL = ""

/** Advanced > Source code and licence: the GPL-3.0 text bundled with the app, and where the code is. */
@Composable
fun LicenceScreen(licenceText: String, sourceUrl: String, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val p = LocalPalette.current
    TabPage {
        BackRow(onBack); PageTitle("Source code and licence")
        InfoCard {
            Text("EF Mesh is free software: you can share it and change it under the GNU General Public License, version 3 or (at your choice) any later version. " +
                "It comes with no warranty. Copyright (C) 2026 EF Mesh contributors.", fontSize = 16.sp, color = p.text)
            Text("It uses the Meshtastic protobufs (GPL-3.0), MapLibre (BSD-2-Clause), map data from OpenStreetMap (ODbL) and Noto Sans (SIL OFL 1.1). " +
                "Not made by Electric Forest or Meshtastic.", fontSize = 14.sp, color = p.secondary)
        }
        SectionTitle("Source code")
        if (sourceUrl.isNotEmpty()) BigButton("Open the source code", style = ButtonStyle.SECONDARY, onClick = { onOpen(sourceUrl) })
        else InfoCard { Text("The link to the source code is added here when the code is published.", fontSize = 16.sp, color = p.text) }
        SectionTitle("GNU General Public License v3")
        Text(licenceText.ifEmpty { "The licence text is missing from this build." }, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = p.text)
    }
}

/** The radio sheet behind the status pill. */
@Composable
fun RadioSheet(radio: RadioView, sharing: Boolean, onDisconnect: () -> Unit, onConnect: () -> Unit, onBack: () -> Unit) {
    val p = LocalPalette.current
    TabPage {
        BackRow(onBack)
        PageTitle(if (radio.connected) PlainWords.radioLabel(radio.radioName) else "Your radio")
        Text(if (radio.connected) "Your phone is connected to your radio." else "Your phone isn't connected to your radio.", fontSize = 19.sp, color = p.secondary)
        if (radio.connected) InfoCard {
            radio.state.batteryLevel?.let { b -> StatusLine(if (b > 20) Kind.GOOD else Kind.WARN, if (b > 100) "Plugged in" else "Battery $b%") }
            StatusLine(if (radio.isEfReady(sharing)) Kind.GOOD else Kind.WARN, if (radio.isEfReady(sharing)) "Ready for Electric Forest" else "Needs a few changes for Forest (Help tab)")
            StatusLine(Kind.INFO, "${maxOf(0, radio.state.nodes.size - 1)} radios heard nearby")
        }
        if (radio.connected) BigButton("Disconnect", style = ButtonStyle.SECONDARY, onClick = onDisconnect)
        BigButton(if (radio.connected) "Connect a different radio" else "Connect my radio", onClick = onConnect)
    }
}

/** The phone uplink's state for Advanced (jargon allowed there). */
fun uplinkWords(s: com.efmesh.core.mqtt.UplinkStatus): String = when (s) {
    is com.efmesh.core.mqtt.UplinkStatus.Connected -> "connected"
    is com.efmesh.core.mqtt.UplinkStatus.Connecting -> "connecting…"
    is com.efmesh.core.mqtt.UplinkStatus.Waiting -> "retrying in ${(s.retryInMs + 999) / 1000} s"
    is com.efmesh.core.mqtt.UplinkStatus.Off -> when (s.why) {
        com.efmesh.core.mqtt.OffReason.SETTING_OFF -> "off (your setting)"
        com.efmesh.core.mqtt.OffReason.NO_RADIO -> "off (no radio)"
        com.efmesh.core.mqtt.OffReason.RADIO_ON_WIFI -> "off (radio uses its Wi-Fi)"
        com.efmesh.core.mqtt.OffReason.RADIO_PROXY_OFF -> "off (MQTT via phone off on the radio)"
        com.efmesh.core.mqtt.OffReason.NOT_EF_BROKER -> "off (radio's MQTT isn't EF Mesh)"
        com.efmesh.core.mqtt.OffReason.RADIO_NOT_ENCRYPTED -> "off (radio's MQTT encryption is off)"
    }
}
