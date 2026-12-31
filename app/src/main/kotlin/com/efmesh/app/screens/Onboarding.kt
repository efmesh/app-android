// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.screens

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.efmesh.app.ui.SectionTitle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efmesh.app.model.PlainWords
import com.efmesh.app.ui.BigButton
import com.efmesh.app.ui.ButtonStyle
import com.efmesh.app.ui.Hero
import com.efmesh.app.ui.InfoCard
import com.efmesh.app.ui.Kind
import com.efmesh.app.ui.LocalPalette
import com.efmesh.app.ui.QuietButton
import com.efmesh.app.ui.StatusLine
import com.efmesh.app.ui.StepScreen
import com.efmesh.ble.BluetoothStatus
import com.efmesh.ble.FoundRadio

/** Radio waves, drawn (no icon font needed). Decorative. */
@Composable
fun RadioWaves(color: Color, size: Int = 88) {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size.dp)) {
            val c = Offset(this.size.width / 2, this.size.height / 2)
            drawCircle(color, radius = this.size.minDimension * 0.08f, center = c)
            for (k in 1..3) {
                val r = this.size.minDimension * (0.14f + 0.12f * k)
                val st = Stroke(width = this.size.minDimension * 0.06f, cap = StrokeCap.Round)
                drawArc(color, -40f, 80f, false, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r), style = st)
                drawArc(color, 140f, 80f, false, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r), style = st)
            }
        }
    }
}

/** Under "Try without a radio" (PARITY-REVIEW S4, UX-3 section 4): what the demo is, before the tap. */
const val DEMO_SUBTITLE = "See the app with a made-up squad. Nothing is sent."

/** Permissions bullets, both platforms' facts merged (PARITY-REVIEW S2, S3). */
const val PERM_LOCATION = "Location puts you on the festival map, and tells your squad where you are if your radio has no GPS. Only while EF Mesh is open."
const val PERM_PRIVACY = "Your exact spot goes only to your squad. Everyone else at Forest sees at most roughly where you are (about 300 feet). Change it in Squad > Who can see where I am."

/** What leaves the phone, in one honest sentence (no "nothing leaves your phone"). */
const val WELCOME_WHAT_LEAVES = "Messages and your location go out through your radio. Mesh-health data for EF Mesh can use a little phone data; no messages, no exact location, and you can turn it off."

@Composable
fun WelcomeScreen(onConnect: () -> Unit, onJustMap: () -> Unit, onDemo: () -> Unit = {}) {
    val p = LocalPalette.current
    StepScreen("Talk to your squad at Electric Forest", "Your radio sends messages and shows where your friends are, even with no phone signal.",
        actions = { BigButton("Connect my radio", Icons.AutoMirrored.Filled.ArrowForward, onClick = onConnect)
            QuietButton("Try without a radio", DEMO_SUBTITLE, onDemo); QuietButton("Just look at the map", onJustMap) }) {
        // UX-2 N14, Lead decision: say what does leave the phone, not "nothing". Above the picture, so the small phone
        // shows it without scrolling (UX-4 W4-18).
        InfoCard {
            StatusLine(Kind.INFO, "No account, no sign-in. $WELCOME_WHAT_LEAVES")
            StatusLine(Kind.INFO, "Turn your radio on and keep it close to your phone.")
        }
        RadioWaves(p.accent, size = 64)
    }
}

/**
 * Bluetooth and location, explained together on one screen before the phone asks (PRODUCT flow 1; Lead decision
 * after UX-2: one combined explanation, then the system prompts one after the other).
 */
@Composable
fun PermissionsScreen(onContinue: () -> Unit) {
    val p = LocalPalette.current
    StepScreen("Your phone will ask twice", "Tap Allow both times.",
        actions = { BigButton("Continue", Icons.AutoMirrored.Filled.ArrowForward, onClick = onContinue) }) {
        RadioWaves(p.accent, size = 56)
        InfoCard {
            StatusLine(Kind.INFO, "Bluetooth (Android may call it \"Nearby devices\") talks to your radio. It's only used for your own radio.")
            StatusLine(Kind.INFO, PERM_LOCATION)
            StatusLine(Kind.INFO, PERM_PRIVACY)
        }
    }
}

/**
 * Pick your radio by the code on its screen (UX-2 N10): one big button per radio found, closest first. Picking the
 * code is the check, so a tired tap can't skip comparing it. "My radio has no screen" lists them by how close they
 * are instead. Radios with a person's name are probably friends': listed apart, and they still ask first.
 */
@Composable
fun ScanScreen(radios: List<FoundRadio>, bluetooth: BluetoothStatus, permissionMissing: Boolean, onPick: (FoundRadio) -> Unit, onNotNow: () -> Unit,
               onSimulator: (() -> Unit)? = null, initialAsk: FoundRadio? = null, initialNoScreen: Boolean = false) {
    var asking by remember { mutableStateOf(initialAsk) }
    var noScreen by remember { mutableStateOf(initialNoScreen) }
    asking?.let { r -> ConfirmRadioScreen(r, onYes = { asking = null; onPick(r) }, onNo = { asking = null }); return }
    val p = LocalPalette.current
    val (own, friends) = radios.partition { PlainWords.isFactoryName(it.name) }
    // Named radios show their name on screen, factory ones a code: the question fits both (UX-3 NEW-3).
    StepScreen(if (noScreen) "Which one is yours?" else "Which one does your radio's screen show?",
        if (noScreen) "Hold your radio right next to your phone, away from friends' radios. Yours is the one marked \"${PlainWords.signal(-40)}\"."
        else "Radios nearby, closest first. Tap the name or code you see on your radio.",
        // Said when radios turn up while the list is open.
        announce = when (radios.size) { 0 -> ""; 1 -> "1 radio found"; else -> "${radios.size} radios found" },
        actions = {
            if (own.isNotEmpty()) QuietButton(if (noScreen) "My radio has a screen" else "My radio has no screen") { noScreen = !noScreen }
            QuietButton("Not now", onNotNow)
            // Debug builds only (never in a release build): meshtasticd over TCP.
            if (onSimulator != null) TextButton(onSimulator) { Text("Simulator (debug build)", fontSize = 14.sp, color = p.secondary) }
        }) {
        when {
            bluetooth == BluetoothStatus.OFF -> InfoCard { StatusLine(Kind.BAD, "Bluetooth is off. Turn it on in Quick Settings.") }
            bluetooth == BluetoothStatus.MISSING -> InfoCard { StatusLine(Kind.BAD, "This phone has no Bluetooth, so it can't talk to a radio. The map still works.") }
            permissionMissing -> InfoCard { StatusLine(Kind.BAD, "EF Mesh isn't allowed to find your radio. Turn on \"Nearby devices\" in Settings, Apps, EF Mesh.") }
        }
        if (radios.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 16.dp)) {
                CircularProgressIndicator(color = p.accent, modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(14.dp))
                Text("Looking for radios…", fontSize = 20.sp, color = p.secondary)
            }
            InfoCard {
                StatusLine(Kind.INFO, "Is it switched on? Most radios show a light or a screen.")
                StatusLine(Kind.INFO, "Is another radio app open on this phone or a friend's? Close it: a radio talks to one app at a time.")
            }
        }
        val codes: @Composable () -> Unit = { if (noScreen) for (r in own) RadioRow(r) { onPick(r) } else for (r in own) CodeButton(r) { onPick(r) } }
        val names: @Composable () -> Unit = { if (friends.isNotEmpty()) {
            SectionTitle("Radios with a name")
            Text("Often a friend's. Borrowed one? Tap it, we'll check first.", fontSize = 16.sp, lineHeight = 22.sp, color = p.secondary)
            for (r in friends) if (noScreen) RadioRow(r) { asking = r } else NamedButton(r) { asking = r }
        } }
        // A borrowed radio usually has a name: when a named one is the closest and very close, it comes first (UX-4 W4-11).
        if (namedFirst(own, friends)) { names(); codes() } else { codes(); names() }
    }
}

/** Named radios go first when the closest radio is a named one held right by the phone ("Very close"). */
fun namedFirst(own: List<FoundRadio>, named: List<FoundRadio>): Boolean {
    val best = named.maxOfOrNull { it.rssi } ?: return false
    return best > -60 && best > (own.maxOfOrNull { it.rssi } ?: Int.MIN_VALUE)
}

/** One radio as its code, big enough to compare with the radio's screen at a glance. */
@Composable
private fun CodeButton(r: FoundRadio, onClick: () -> Unit) {
    val p = LocalPalette.current
    val code = PlainWords.radioCode(r.name, r.address) ?: r.name
    Column(Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(14.dp)).background(p.card).clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) { contentDescription = "Code ${code.toCharArray().joinToString(" ")}, ${PlainWords.signal(r.rssi)}. Connects to it" }
        .padding(horizontal = 16.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(code, fontSize = 40.sp, lineHeight = 46.sp, fontWeight = FontWeight.Bold, color = p.text, letterSpacing = 4.sp)
        Text(PlainWords.signal(r.rssi), fontSize = 16.sp, color = p.secondary)
    }
}

/** A radio someone named: its name in big type (what its screen shows) and its 4-character code under it. */
@Composable
private fun NamedButton(r: FoundRadio, onClick: () -> Unit) {
    val p = LocalPalette.current
    val code = PlainWords.radioCode(r.name, r.address)
    Column(Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(14.dp)).background(p.card).clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) { contentDescription = "${r.name}${code?.let { ", code " + it.toCharArray().joinToString(" ") } ?: ""}, ${PlainWords.signal(r.rssi)}. Asks if it's yours" }
        .padding(horizontal = 16.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(r.name, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, color = p.text, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(listOfNotNull(code?.let { "Code $it" }, PlainWords.signal(r.rssi)).joinToString(" · "), fontSize = 16.sp, color = p.secondary)
    }
}

@Composable
private fun RadioRow(r: FoundRadio, onClick: () -> Unit) {
    val p = LocalPalette.current
    val words = PlainWords.signal(r.rssi)
    val code = PlainWords.radioCode(r.name, r.address)
    val title = if (PlainWords.isFactoryName(r.name) && code != null) "Radio $code" else r.name
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(14.dp)).background(p.card).clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) { contentDescription = "$title, $words. Asks if it's yours" }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp)) { RadioWavesSmall(p.accent) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = p.text)
            Text(words, fontSize = 16.sp, color = p.secondary)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = p.secondary)
    }
}

/** Before connecting: is this really the radio in your hand? (Picking a friend's would rewrite their radio.) */
@Composable
fun ConfirmRadioScreen(r: FoundRadio, onYes: () -> Unit, onNo: () -> Unit) {
    val p = LocalPalette.current
    val code = PlainWords.radioCode(r.name, r.address)
    val named = !PlainWords.isFactoryName(r.name)
    StepScreen("Is this your radio?", when {
            named && code != null -> "Its screen shows the name \"${r.name}\" or the code $code."
            named -> "Its screen shows the name \"${r.name}\"."
            code != null -> "Your radio's screen shows $code."
            else -> "It's called \"${r.name}\"."
        },
        actions = {
            BigButton("Yes, that's mine", Icons.Filled.Check, onClick = onYes)
            QuietButton("No, show the list", onNo)
        }) {
        // A named radio: its name as big as a code would be, and the code under it (radio screens show both).
        if (named) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.card).padding(vertical = 18.dp, horizontal = 12.dp)
            .semantics(mergeDescendants = true) { contentDescription = "${r.name}${code?.let { ", code " + it.toCharArray().joinToString(" ") } ?: ""}" },
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(r.name, fontSize = 36.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, color = p.text, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (code != null) Text("Code $code", fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = p.secondary, letterSpacing = 3.sp)
        }
        else if (code != null) Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.card).padding(vertical = 20.dp)
            .semantics { contentDescription = "Code ${code.toCharArray().joinToString(" ")}" }, contentAlignment = Alignment.Center) {
            Text(code, fontSize = 56.sp, fontWeight = FontWeight.Bold, color = p.text, letterSpacing = 6.sp)
        }
        InfoCard {
            StatusLine(Kind.INFO, if (named) "Look at your radio's screen: its name or code is at the top, or shows after pressing its button."
                else "Look at your radio's screen: the code is in its name, often at the top or after pressing its button.")
            StatusLine(Kind.INFO, "No screen? Hold your radio right next to your phone, away from friends' radios. Yours is then the one marked \"${PlainWords.signal(-40)}\".")
            if (!PlainWords.isFactoryName(r.name)) StatusLine(Kind.WARN, "This radio has a person's name. If it's a friend's, setting it up would change their radio.")
        }
    }
}

@Composable
private fun RadioWavesSmall(color: Color) = Canvas(Modifier.size(34.dp)) {
    val c = Offset(size.width / 2, size.height / 2)
    drawCircle(color, radius = size.minDimension * 0.1f, center = c)
    for (k in 1..2) {
        val r = size.minDimension * (0.16f + 0.16f * k); val st = Stroke(width = size.minDimension * 0.08f, cap = StrokeCap.Round)
        drawArc(color, -45f, 90f, false, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r), style = st)
        drawArc(color, 135f, 90f, false, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r), style = st)
    }
}

/** While connecting: the pairing code explanation (Android asks for it itself). After a failure: plain words and Try again. */
@Composable
fun ConnectingScreen(status: String, error: String?, onBack: () -> Unit, radioName: String? = null, onRetry: (() -> Unit)? = null) {
    val p = LocalPalette.current
    val code = PlainWords.radioCode(radioName)
    // Technical reasons (GATT codes) go to the connection log (Advanced), never on this screen.
    val failed = error != null
    StepScreen(if (failed) "Couldn't connect" else if (code != null) "Connecting to $code…" else "Connecting…",
        if (failed) "Keep the radio close to your phone and try again." else status,
        liveTitle = true, actions = {
            if (failed && onRetry != null) BigButton("Try again", Icons.Filled.Refresh, onClick = onRetry)
            BigButton("Back to the radio list", style = ButtonStyle.SECONDARY, onClick = onBack)
        }) {
        if (!failed) Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = p.accent, modifier = Modifier.size(48.dp)) }
        if (failed) InfoCard {
            StatusLine(Kind.INFO, "Asked for a code and it failed? Open your phone's Bluetooth settings, tap the radio, tap Forget, then try again.")
            StatusLine(Kind.INFO, "Is another radio app connected to it? Close that app first.")
        }
        InfoCard {
            Text("If your phone asks for a code", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.semantics { heading() })
            Text("Type the 6 digits on your radio's screen.", fontSize = 20.sp, color = p.text)
            Text("No screen? Type 123456.", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = p.text,
                modifier = Modifier.semantics { contentDescription = "No screen? Type 1 2 3 4 5 6." })
        }
    }
}

@Suppress("unused") private val unusedArrangement = Arrangement.Top
@Suppress("unused") private fun Modifier.unusedClick() = semantics { onClick { true } }
