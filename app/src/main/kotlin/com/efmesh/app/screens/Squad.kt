// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.screens

import com.efmesh.core.rules.TextLimits
import androidx.compose.foundation.selection.selectableGroup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import com.efmesh.app.ui.SectionTitle
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efmesh.app.ui.BigButton
import com.efmesh.app.ui.ButtonStyle
import com.efmesh.app.ui.Hero
import com.efmesh.app.ui.InfoCard
import com.efmesh.app.ui.Kind
import com.efmesh.app.ui.LocalPalette
import com.efmesh.app.ui.QrImage
import com.efmesh.app.ui.QrScanner
import com.efmesh.app.ui.QuietButton
import com.efmesh.app.ui.StatusLine
import com.efmesh.app.ui.StepScreen
import com.efmesh.core.rules.Squad
import com.efmesh.core.rules.SquadRules

@Composable
fun bigField(): TextStyle = TextStyle(fontSize = 22.sp)

@Composable
fun fieldColors() = LocalPalette.current.let { p ->
    OutlinedTextFieldDefaults.colors(focusedTextColor = p.text, unfocusedTextColor = p.text, focusedBorderColor = p.accent, unfocusedBorderColor = p.secondary,
        focusedLabelColor = p.accent, unfocusedLabelColor = p.secondary, cursorColor = p.accent)
}

/** Start or join: the two ways into a squad. */
@Composable
fun SquadChoiceScreen(current: String?, onStart: () -> Unit, onJoin: () -> Unit, onNotNow: () -> Unit) {
    val p = LocalPalette.current
    StepScreen("Your squad", "Your squad is your group of friends. Only your squad sees your messages and exactly where you are.",
        actions = {
            BigButton("Join my friends' squad", Icons.Filled.Search, onClick = onJoin)
            BigButton("Start a squad", Icons.Filled.Add, style = ButtonStyle.SECONDARY, onClick = onStart)
            QuietButton("Not now", onNotNow)
        }) {
        Hero(Icons.Filled.Person, p.accent)
        InfoCard {
            if (current != null) StatusLine(Kind.GOOD, "You're in the squad $current.")
            StatusLine(Kind.INFO, "One person starts the squad. Everyone else scans their code.")
        }
    }
}

/** Name the new squad. The key is made on the phone when they tap the button. */
@Composable
fun StartSquadScreen(name: String, onName: (String) -> Unit, onMake: (Squad) -> Unit, onBack: () -> Unit) {
    val p = LocalPalette.current
    val check = SquadRules.checkName(name)
    val bytes = name.trim().toByteArray(Charsets.UTF_8).size
    StepScreen("Start a squad", "Pick a short name your friends will recognise.",
        actions = {
            BigButton("Make my squad", Icons.Filled.Check, enabled = check.ok) { onMake(Squad(name.trim(), SquadRules.generateKey())) }
            QuietButton("Back", onBack)
        }) {
        OutlinedTextField(name, onName, label = { Text("Squad name") }, singleLine = true, textStyle = bigField(), colors = fieldColors(),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            supportingText = { Text(if (bytes > SquadRules.NAME_MAX_BYTES) "Too long: remove ${bytes - SquadRules.NAME_MAX_BYTES}" else "Up to 11 letters (emoji use more). ${SquadRules.NAME_MAX_BYTES - bytes} left", color = if (bytes > SquadRules.NAME_MAX_BYTES) p.bad else p.secondary, fontSize = 15.sp) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp))
        if (name.isNotBlank()) for (e in check.errors) StatusLine(Kind.BAD, e, live = true)
        for (w in check.warnings) StatusLine(Kind.WARN, w)
        InfoCard {
            StatusLine(Kind.INFO, "Your phone makes a new secret code for the squad. It stays on your radio and your friends' radios.")
        }
    }
}

/** Join: scan a friend's QR, or paste the link they sent. */
@Composable
fun JoinSquadScreen(link: String, onLink: (String) -> Unit, error: String?, cameraAllowed: Boolean, onScanned: (String) -> Unit,
                    onAskCamera: () -> Unit, onUseLink: () -> Unit, onBack: () -> Unit) {
    val p = LocalPalette.current
    StepScreen("Join a squad", "Point your camera at your friend's squad code.",
        actions = {
            if (link.isNotBlank()) BigButton("Use this link", Icons.AutoMirrored.Filled.ArrowForward, onClick = onUseLink)
            QuietButton("Back", onBack)
        }) {
        if (cameraAllowed) QrScanner(onScanned)
        else InfoCard {
            StatusLine(Kind.INFO, "Camera is off for EF Mesh, so it can't scan the code. It only looks for the code; no photos are kept.")
            BigButton("Use the camera", style = ButtonStyle.SECONDARY, onClick = onAskCamera)
        }
        if (error != null) StatusLine(Kind.BAD, error, live = true)
        Text("Or paste the link they sent you", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.semantics { heading() })
        OutlinedTextField(link, onLink, label = { Text("Squad link from your friend") }, singleLine = true, colors = fieldColors(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp))
    }
}

/** A link with more than one private channel: the person picks which one is the squad. */
@Composable
fun PickSquadScreen(squads: List<Squad>, onPick: (Squad) -> Unit, onBack: () -> Unit) {
    StepScreen("Which squad?", "This code has more than one squad in it. Pick yours.", actions = { QuietButton("Back", onBack) }) {
        squads.forEach { s -> BigButton(s.name, style = ButtonStyle.SECONDARY) { onPick(s) } }
    }
}

/**
 * Invite: the same two QR codes as the setup page. The warning comes first, right under the title, so it is
 * on screen before the code at every phone and font size (UX-2 F11). The code then takes the height left
 * in the window (measured in one pass, never below a scannable size) and is never covered: the buttons sit
 * outside the scrolling part. The screen stays awake and bright while it's open.
 */
@Composable
fun InviteScreen(squad: Squad, full: Boolean, onFull: (Boolean) -> Unit, onShare: (String) -> Unit, onDone: () -> Unit) {
    val p = LocalPalette.current
    val url = if (full) SquadRules.buildEfSetupUrl(squad) else SquadRules.buildInviteUrl(squad)
    KeepScreenBright()
    androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().background(p.background).statusBarsPadding().navigationBarsPadding()) {
        val scroll = androidx.compose.foundation.rememberScrollState()
        com.efmesh.app.ui.ScrollWithMoreBelow(scroll, Modifier.weight(1f).fillMaxWidth()) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val viewport = maxHeight
            val gap = 10.dp
            androidx.compose.ui.layout.Layout(
                content = {
                    // 0: title + warning, always the first thing on screen.
                    androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                        Text("Invite to ${squad.name}", fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.semantics { heading() })
                        InviteWarning()
                    }
                    // 1: the code.
                    QrImage(url, if (full) "QR code: Forest setup and the squad ${squad.name}" else "QR code: the squad ${squad.name}")
                    // 2: which code (kept on screen with the code when there is room).
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val colors = FilterChipDefaults.filterChipColors(selectedContainerColor = p.accent, selectedLabelColor = p.onAccent, labelColor = p.text, selectedLeadingIconColor = p.onAccent)
                            for ((value, label) in listOf(true to "New radio", false to "Already set up"))
                                FilterChip(full == value, { onFull(value) }, { Text(label, fontSize = 16.sp, maxLines = 2) }, Modifier.weight(1f).heightIn(min = 48.dp), colors = colors,
                                    shape = RoundedCornerShape(24.dp), leadingIcon = if (full == value) ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null)
                    }
                    // 3: how to use it.
                    androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                        Text(if (full) "Sets up everything, with your squad first." else "Adds just the squad to a radio already on the Forest settings.", fontSize = 16.sp, color = p.secondary)
                        Text("Show this to each friend. They open EF Mesh, tap Join, and point their camera here.", fontSize = 16.sp, color = p.text)
                    }
                },
                modifier = Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 12.dp),
            ) { ms, c ->
                val g = gap.roundToPx()
                val w = c.maxWidth
                val free = c.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity)
                val top = ms[0].measure(free)
                val toggle = ms[2].measure(free)
                // The code: what is left of the window under the warning (and above the toggle), at most the width
                // (and 340 dp), at least 200 dp.
                val left = viewport.roundToPx() - 24.dp.roundToPx() - top.height - g - g - toggle.height
                val side = left.coerceAtMost(minOf(w, 340.dp.roundToPx())).coerceAtLeast(minOf(w, 200.dp.roundToPx()))
                val qr = ms[1].measure(androidx.compose.ui.unit.Constraints.fixed(side, side))
                val rest = ms[3].measure(free)
                val yToggle = top.height + g + side + g
                layout(w, yToggle + toggle.height + g + rest.height) {
                    top.place(0, 0); qr.place((w - side) / 2, top.height + g); toggle.place(0, yToggle); rest.place(0, yToggle + toggle.height + g)
                }
            }
        }
        }
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BigButton("Send the link instead", Icons.Filled.Share, style = ButtonStyle.SECONDARY) { onShare(url) }
            BigButton("Done", Icons.Filled.Check, onClick = onDone)
        }
    }
}

/** The invite warning: who can read what, in one short sentence. */
@Composable
private fun InviteWarning() = StatusLine(Kind.WARN, "Only show this to friends. Anyone who scans it can read your squad's messages and see where you are.")

/** Keep the screen on and at full brightness while a code is shown (scanners need it). */
@Composable
fun KeepScreenBright() {
    if (androidx.compose.ui.platform.LocalInspectionMode.current) return
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        val window = (view.context as? android.app.Activity)?.window
        val before = window?.attributes?.screenBrightness
        view.keepScreenOn = true
        window?.attributes = window?.attributes?.also { it.screenBrightness = 1f }
        onDispose { view.keepScreenOn = false; if (window != null && before != null) window.attributes = window.attributes.also { it.screenBrightness = before } }
    }
}

/**
 * What to say when a save fails. The radio's own refusal (core WriteRefused) is already a whole plain sentence
 * naming what wasn't saved, so it is shown as it is; anything else gets the generic line.
 */
fun saveFailedWords(error: String?): String =
    // The radio's own sentence (what wasn't saved) when there is one; never a raw error (it goes to the log). PARITY-REVIEW S8.
    if (error != null && error.startsWith("Your radio ")) error else "Not saved. Keep your radio close and try again."

/**
 * What the Name step saves: the typed name and its short name, or null for an empty field (the radio keeps the name it
 * has). Never the suggestion unless the person picked it (UX-3 NEW-1: no random name saved by default).
 */
fun nameToSave(long: String, short: String): Pair<String, String>? {
    val l = long.trim()
    if (l.isEmpty()) return null
    return l to short.trim().ifEmpty { autoShortName(l) }
}

/**
 * The name step: "What should your squad call you?" with the field empty, so the name the squad sees is always one the
 * person chose (UX-3 NEW-1). On first run, while the field is empty, the main button is the suggestion itself ("Use
 * Sunny Owl": one tap names and saves) and "Keep my radio's name" is the quiet way out; the keyboard opens only when the
 * field is tapped, so nothing covers the buttons (UX-4 T1: one action and the keyboard dance fewer for a tired person).
 * Typing a name turns the main button into Continue. Renaming later starts from the current name, keyboard up.
 */
@Composable
fun NameScreen(long: String, short: String, onLong: (String) -> Unit, onShort: (String) -> Unit, saving: Boolean, onSave: () -> Unit, onSkip: () -> Unit,
               withSetup: Boolean = false, error: String? = null, suggestion: String? = null, firstRun: Boolean = withSetup, setupStep: Int = 0,
               onUseSuggestion: (String) -> Unit = {}) {
    // UX-2 N21: say the name is part of the save.
    if (saving && withSetup) return com.efmesh.app.ui.SettingUpScreen(if (long.isNotBlank()) "Saving your name and the Forest settings…" else "Setting up your radio…", setupStep)
    val p = LocalPalette.current
    val valid = nameValid(long, short)
    // First run: Continue is always there (empty = keep the radio's name). Renaming: Save needs a name.
    val ok = if (firstRun) long.isBlank() || valid else valid
    val focus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val offer = suggestion?.trim()?.takeIf { firstRun && long.isBlank() && nameValid(it, autoShortName(it)) }
    androidx.compose.runtime.LaunchedEffect(Unit) { if (!firstRun) runCatching { focus.requestFocus(); keyboard?.show() } }
    StepScreen("What should your squad call you?", "They see it next to your messages and on the map.",
        actions = {
            if (offer != null) {
                BigButton("Use $offer", Icons.Filled.Person, enabled = !saving) { onUseSuggestion(offer) }
                QuietButton("Keep my radio's name", onSkip)
            } else BigButton(if (firstRun) "Continue" else "Save", if (firstRun) Icons.AutoMirrored.Filled.ArrowForward else Icons.Filled.Check, enabled = ok && !saving, onClick = onSave)
            if (!firstRun) QuietButton("Not now", onSkip)
        }) {
        OutlinedTextField(long, onLong, label = { Text("Your name") }, placeholder = { Text("Your first name or a nickname", fontSize = 20.sp) }, singleLine = true,
            textStyle = bigField(), colors = fieldColors(),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (ok && !saving) onSave() }),
            supportingText = { Text(LONG_NAME_HINT) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).focusRequester(focus))
        if (offer == null && suggestion != null && suggestion.isNotBlank() && long.isBlank()) {
            androidx.compose.material3.SuggestionChip(onClick = { onLong(suggestion) }, label = { Text("Use $suggestion", fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
                icon = { Icon(Icons.Filled.Person, contentDescription = null, modifier = Modifier.size(20.dp)) },
                modifier = Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(24.dp),
                colors = androidx.compose.material3.SuggestionChipDefaults.suggestionChipColors(labelColor = p.accent, iconContentColor = p.accent),
                border = androidx.compose.foundation.BorderStroke(1.dp, p.accent))
        }
        if (firstRun && long.isBlank() && offer == null) Text("Or leave it empty: your radio keeps the name it has.", fontSize = 16.sp, lineHeight = 22.sp, color = p.secondary)
        if (offer != null) Text("Or tap the box and type your own.", fontSize = 16.sp, lineHeight = 22.sp, color = p.secondary)
        if (long.isNotBlank()) OutlinedTextField(short, onShort, label = { Text("Short name (shown on radio screens)") }, singleLine = true, textStyle = bigField(), colors = fieldColors(),
            supportingText = { Text(SHORT_NAME_HINT) }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp))
        InfoCard {
            when {
                saving -> StatusLine(Kind.INFO, if (withSetup) "Setting up… your radio restarts once." else "Saving… your radio may restart.")
                // First run: the Electric Forest settings wait for the name, so the radio saves both and restarts once.
                withSetup -> StatusLine(Kind.INFO, "Your radio saves your name and the Forest settings together, then restarts once, about 10 seconds.")
                else -> StatusLine(Kind.INFO, "Your radio restarts once to save it, about 10 seconds.")
            }
            if (error != null) StatusLine(Kind.BAD, saveFailedWords(error), live = true)
        }
    }
}

/** The invite's share sheet: subject "Join Glowworms" and a sentence before the link (PARITY-REVIEW S16, as iOS). */
fun inviteShare(squadName: String, url: String): Pair<String, String> = "Join $squadName" to "Join my squad on EF Mesh: $url"

/** The name step's limits, said under each field (PARITY-REVIEW S10; the firmware cuts a long name at 24 bytes). */
const val LONG_NAME_HINT = "Up to 24 letters."
const val SHORT_NAME_HINT = "Up to 4 letters."

/** A name the radio keeps as typed: long 1-24 bytes, short 1-4 bytes (TextLimits, same as the iPhone app). */
fun nameValid(long: String, short: String): Boolean = long.isNotBlank() && TextLimits.bytes(long.trim()) <= TextLimits.LONG_NAME_BYTES &&
    short.isNotBlank() && TextLimits.bytes(short.trim()) <= TextLimits.SHORT_NAME_BYTES

/** What the short-name field keeps of what was typed: at most 4 bytes, never half a letter (B4). */
fun shortNameInput(typed: String): String = TextLimits.clip(typed, TextLimits.SHORT_NAME_BYTES)

/**
 * The name the Name screen starts with (Lead decision after UX-2: a prefilled, editable suggestion). The radio's own
 * name when it looks like a person's; never a factory name or someone else's "X's radio" (UX-2 N12); otherwise a
 * made-up "Sunny Owl" that stays the same for the same radio.
 */
fun suggestName(current: String?, nodeNum: Int?): String {
    val c = current?.trim().orEmpty()
    val looksLikeRadio = c.isEmpty() || com.efmesh.app.model.PlainWords.isFactoryName(c) || c.lowercase().endsWith("'s radio") ||
        c.lowercase().endsWith("’s radio") || c.lowercase().startsWith("meshtastic")
    if (!looksLikeRadio) return c
    // The shared lists and rule (efmesh-app spec/name-suggestions.json): the node number as unsigned 32 bits.
    val first = com.efmesh.app.model.SharedTables.NAME_FIRST; val second = com.efmesh.app.model.SharedTables.NAME_SECOND
    val n = (nodeNum ?: 0).toLong() and 0xffffffffL
    return "${first[(n % first.size).toInt()]} ${second[((n / first.size) % second.size).toInt()]}"
}

/**
 * Short name from a long one: initials ("Sunny Owl" -> "SO"), else the first letters, clipped to 4 bytes and kept in the
 * case typed (Lead decision: short names show exactly as the radio has them; same rule as the iPhone app).
 */
fun autoShortName(long: String): String = TextLimits.autoShortName(long)

/** Which part of "Who can see where I am" was saved last, so the result shows right under it (UX-2 N07). */
enum class PrivacyPart { SQUAD, FOREST, REPORTS }

/** What the phone uplink row shows ("Share network health through my phone"). */
enum class UplinkRow {
    /** Build without the uplink (store "Data Not Collected"): no row at all. */
    HIDDEN,
    /** The radio is set up on Wi-Fi: it sends the reports itself, so no toggle, just a note. */
    RADIO_WIFI,
    SHOWN,
}

/** Which uplink row a radio gets. The Wi-Fi rule is efmesh-setup's (checker wifiSet), the same one that turns the radio's own "MQTT via phone" off. */
fun uplinkRow(available: Boolean, radio: com.efmesh.app.model.RadioView): UplinkRow = when {
    !available -> UplinkRow.HIDDEN
    radio.state.configComplete && com.efmesh.core.rules.Checker.wifiSet(radio.snapshot) -> UplinkRow.RADIO_WIFI
    else -> UplinkRow.SHOWN
}

const val UPLINK_TITLE = "Share network health through my phone"
const val UPLINK_WHAT = "Your phone passes these on for your radio while the app is connected, using a little phone data: battery and signal reports and your rough area (about 300 ft). " +
    com.efmesh.app.model.PlainWords.NEVER_SENT + " " + com.efmesh.app.model.PlainWords.FOREST_PUBLIC
const val UPLINK_RADIO_WIFI = "Your radio sends this over its own Wi-Fi."
const val UPLINK_REPORTS_OFF = "Reports are off, so there is nothing to pass on."

/**
 * Who can see where I am (UX F21; Lead decision after UX-4: three choices plus one sharing switch). The squad's three
 * choices and the one switch for EF Mesh, each saved to the radio right away; the result ("Saved to your radio.") shows
 * inside the card that was tapped. Forest-chat on its own and passing reports on through the phone are in Advanced.
 * With the radio away the cards stay, greyed, with the last values the radio had and a line saying why (UX-2 N09).
 */
@Composable
fun PrivacyScreen(radio: com.efmesh.app.model.RadioView, sharing: Boolean, working: Boolean, saved: String?, onSquad: (Int, Int) -> Unit,
                  onReports: (Boolean) -> Unit, savedIn: PrivacyPart? = null, onConnect: (() -> Unit)? = null, onAdvanced: () -> Unit = {}, onBack: () -> Unit) {
    val p = LocalPalette.current
    val snap = radio.snapshot
    val known = radio.state.configComplete
    val squad = radio.squad
    val can = radio.connected && known && !working
    val rough = com.efmesh.core.rules.SquadRules.FOREST_CHAT_PRECISION
    StepScreen("Who can see where I am", "Your messages always go only where you send them. This is about your spot on the map.",
        actions = { BigButton("Done", Icons.Filled.Check, onClick = onBack) }) {
        if (!radio.connected) InfoCard {
            StatusLine(Kind.INFO, if (known) "Your radio isn't connected. These are its settings from when it last was. Connect it to change them."
                else "Connect your radio to see and change these.")
            // No dead end (UX-3 NEW-5): the same Connect my radio as Chat and Why.
            if (onConnect != null) BigButton("Connect my radio", Icons.AutoMirrored.Filled.ArrowForward, style = ButtonStyle.SECONDARY, onClick = onConnect)
        }
        SectionTitle(if (squad != null) "My squad (${squad.second.name})" else "My squad")
        if (known && squad == null) Text("No squad yet.", fontSize = 17.sp, color = p.secondary)
        else {
            val cur = squad?.let { snap.channel(it.first)?.settings?.moduleSettings?.positionPrecision } ?: NONE
            ChoiceCard(listOf(32 to "Exact spot", rough to "Rough area (about 300 ft)", 0 to "Off: they don't see me"), cur, can && squad != null,
                note = "Exact spot: your squad sees where you are, updated every few minutes while your radio is on.",
                footer = { privacyResult(PrivacyPart.SQUAD, savedIn, working, saved) }) { v -> squad?.let { onSquad(it.first, v) } }
        }
        SectionTitle("EF Mesh and everyone at Forest")
        // Lead decision after UX-2: off = exactly what efmesh-setup does, which also hides your rough area from forest-chat.
        InfoCard {
            ToggleRow(SHARING_TITLE, sharing, enabled = can, onChange = onReports)
            Text(SHARING_WHAT, fontSize = 15.sp, color = p.secondary)
            privacyResult(PrivacyPart.REPORTS, savedIn, working, saved)
        }
        androidx.compose.material3.TextButton(onAdvanced, Modifier.heightIn(min = 48.dp)) {
            Text(PRIVACY_MORE, fontSize = 16.sp, color = p.accent, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** The one sharing switch on Who can see where I am, and what it covers. */
const val SHARING_TITLE = "Share my rough area and battery reports"
val SHARING_WHAT = "On: EF Mesh volunteers get battery and signal reports and your rough area (about 300 ft), and everyone at Forest sees your rough area. " +
    com.efmesh.app.model.PlainWords.NEVER_SENT + " " + com.efmesh.app.model.PlainWords.FOREST_PUBLIC + " Your radio restarts once to save this."
const val PRIVACY_MORE = "More choices in Help > Advanced"

/** "Saving to your radio…" / "Saved to your radio." under the part that was changed. */
@Composable
internal fun privacyResult(part: PrivacyPart, savedIn: PrivacyPart?, working: Boolean, saved: String?) {
    if (savedIn != part) return
    if (working) StatusLine(Kind.INFO, "Saving to your radio…", live = true)
    else if (saved != null) StatusLine(if (saved.startsWith("Saved")) Kind.GOOD else Kind.BAD, saved, live = true)
}

/** Advanced > Sharing: forest-chat on its own (rough area or off), moved from Who can see where I am (Lead decision after UX-4). */
@Composable
fun ForestChoice(radio: com.efmesh.app.model.RadioView, sharing: Boolean, working: Boolean, saved: String?, savedIn: PrivacyPart?, onForest: (Int, Int) -> Unit) {
    val p = LocalPalette.current
    val forest = radio.snapshot.liveChannels.firstOrNull { com.efmesh.core.rules.Checker.classify(it) == "forest-chat" }
    val rough = com.efmesh.core.rules.SquadRules.FOREST_CHAT_PRECISION
    val can = radio.connected && radio.state.configComplete && !working
    Text("Everyone at Forest (forest-chat)", fontSize = 18.sp, color = p.text)
    if (radio.state.configComplete && forest == null) { Text("You're not on forest-chat.", fontSize = 16.sp, color = p.secondary); return }
    val cur = forest?.settings?.moduleSettings?.positionPrecision?.let { if (it == 0) 0 else rough } ?: NONE
    ChoiceCard(listOf(rough to "Rough area (about 300 ft)", 0 to "Off"), cur, can && sharing && forest != null,
        note = if (!sharing) "Sharing is off, so everyone at Forest doesn't see you either." else null,
        footer = { privacyResult(PrivacyPart.FOREST, savedIn, working, saved) }) { v -> forest?.let { onForest(it.index, v) } }
}

/** No option shown as chosen (radio not read yet). */
private const val NONE = Int.MIN_VALUE

@Composable
internal fun ChoiceCard(options: List<Pair<Int, String>>, current: Int, enabled: Boolean, note: String? = null, footer: @Composable () -> Unit = {}, onPick: (Int) -> Unit) {
    val p = LocalPalette.current
    InfoCard(Modifier.selectableGroup()) {
        options.forEach { (v, label) ->
            androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .selectable(v == current, enabled = enabled, role = androidx.compose.ui.semantics.Role.RadioButton) { if (v != current) onPick(v) }, verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.RadioButton(v == current, null, enabled = enabled)
                Text(label, fontSize = 17.sp, color = if (enabled) p.text else p.secondary, modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (note != null) Text(note, fontSize = 15.sp, color = p.secondary)
        footer()
    }
}
