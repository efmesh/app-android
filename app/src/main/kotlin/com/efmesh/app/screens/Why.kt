// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.screens

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import com.efmesh.app.ui.StatusLine
import com.efmesh.ble.BluetoothStatus
import com.efmesh.core.radio.Delivery
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.LinkProblems
import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.Squad
import org.meshtastic.proto.ConfigProtos.Config
import java.security.MessageDigest

/** The one button under a "Why can't I talk?" answer. */
enum class WhyAction(val words: String) {
    CONNECT("Connect my radio"),
    TURN_ON_BLUETOOTH("Turn on Bluetooth"),
    ALLOW_BLUETOOTH("Allow Bluetooth"),
    OPEN_APP_SETTINGS("Open Settings"),
    OPEN_BLUETOOTH_SETTINGS("Open Bluetooth settings"),
    SET_UP("Set up for Electric Forest"),
    UPDATE_FIRMWARE("Open efmesh.com/flash"),
    SCAN_SQUAD_CODE("Scan a friend's squad code"),
    SQUAD("Squad"),
    WHO_CAN_SEE("Who can see where I am"),
    ALLOW_LOCATION("Allow location"),
    TIPS("Battery and range tips"),
    RESEND("Send my undelivered message again"),
}

/** What a link into the page is about: "Why?" under a chat bubble opens with its own card first (UX-4 W4-1). */
enum class WhyFocus { NOT_REPEATED, NOT_DELIVERED }

/** One answer: a plain line, what to do, and at most one button (TROUBLESHOOT-AUDIT section 3). */
data class HelpStep(val kind: Kind, val text: String, val fix: String? = null, val action: WhyAction? = null, val focus: WhyFocus? = null)

/** The page title and its Help row: people ask "why can't Robin see me?" as often as "why can't I talk?" (UX-4 W4-1). */
const val WHY_TITLE = "Why can't my squad hear or see me?"

/**
 * The page's order (Lead decision after UX-4): the thing to fix first (problems, then worth fixing, then information;
 * cards with a button first within each),
 * and every passed check folded into one "Everything else looks fine (N)" row. A link with a [focus] puts that card on top.
 * [whySteps] keeps the step-by-step order (the same as the iPhone app); this is only how the page shows it.
 */
fun whyLayout(steps: List<HelpStep>, focus: WhyFocus? = null): Pair<List<HelpStep>, List<HelpStep>> {
    val rank = { k: Kind -> when (k) { Kind.BAD -> 0; Kind.WARN -> 1; Kind.INFO -> 2; Kind.GOOD -> 3 } }
    val (fine, open) = steps.partition { it.kind == Kind.GOOD }
    // Within a kind, a card with a fix button before one that only informs ("Robin: last heard 40 min ago").
    val ordered = open.sortedWith(compareBy({ rank(it.kind) }, { if (it.action != null) 0 else 1 }))
    val first = focus?.let { f -> ordered.firstOrNull { it.focus == f } }
    return (if (first != null) listOf(first) + (ordered - first) else ordered) to fine
}

/** The folded row: "Everything else looks fine (4)", or without "else" when nothing needs fixing. */
fun fineWords(fine: Int, anythingToFix: Boolean) = (if (anythingToFix) "Everything else looks fine" else "Everything looks fine") + " ($fine)"

/** A runtime permission as the phone has it: allowed, can still be asked, or refused for good (only Settings can change it). */
enum class Permission { GRANTED, ASK, DENIED_FOR_GOOD }

/** What the phone itself knows (not the radio): Bluetooth, permissions, and whether a quick scan found the radio. */
data class PhoneSide(
    val bluetooth: BluetoothStatus = BluetoothStatus.ON,
    val bluetoothPermission: Permission = Permission.GRANTED,
    /** Android 12+ calls the Bluetooth permission "Nearby devices"; before that, scanning needs Location. */
    val nearbyDevices: Boolean = true,
    val location: Permission = Permission.GRANTED,
    /** A quick scan (20 s) for the remembered radio found nothing. */
    val radioNotFound: Boolean = false,
)

const val FLASH_URL = "https://efmesh.com/flash"

/** Checker findings that stop a radio sending or hearing on the Forest mesh, with what's wrong in a few words (audit P3). */
val SETTING_PHRASES = linkedMapOf(
    "preset" to "wrong radio channel (preset)",
    "region" to "region not set to US",
    "primary" to "the first chat was renamed",
    "role" to "it's set up as a relay, not a personal radio",
)
/** Firmware findings: Set up can't fix these, so they get their own answer. */
val FIRMWARE_PHRASES = linkedMapOf(
    "fw-3x" to "firmware too new for the Forest mesh",
    "fw-old" to "firmware older than 2.7",
)
private val POSITION_ORDER = setOf("pos-first", "pos-squad-order", "pos-squad-after-forest")

/** "a", "a and b", "a, b and c". */
fun joinPhrases(p: List<String>): String = if (p.size <= 1) p.joinToString("") else p.dropLast(1).joinToString(", ") + " and " + p.last()

/**
 * A short code to compare squads by eye: two phones in the same squad show the same name and code. It is a hash
 * of the name (capitals count) and the key, so it gives nothing away. Same formula on iPhone: the first 2 bytes of
 * SHA-256(UTF-8 name bytes + key bytes), upper-case hex.
 */
fun squadCheckCode(sq: Squad): String =
    MessageDigest.getInstance("SHA-256").digest(sq.name.toByteArray(Charsets.UTF_8) + sq.keyBytes).take(2).joinToString("") { "%02X".format(it) }

const val RANGE_WINDOW_MS = 15 * 60_000L
const val SQUAD_RECENT_MS = 30 * 60_000L

private fun disconnectedStep(radio: RadioView, phone: PhoneSide, nowMs: Long): HelpStep {
    if (phone.bluetooth == BluetoothStatus.OFF)
        return HelpStep(Kind.BAD, "Bluetooth is off on your phone.", "Turn it on in Quick Settings.", WhyAction.TURN_ON_BLUETOOTH)
    if (phone.bluetoothPermission != Permission.GRANTED) {
        val where = if (phone.nearbyDevices) "Nearby devices" else "Location"
        return if (phone.bluetoothPermission == Permission.DENIED_FOR_GOOD)
            HelpStep(Kind.BAD, "EF Mesh isn't allowed to use Bluetooth.", "Allow $where in Settings, Apps, EF Mesh, Permissions.", WhyAction.OPEN_APP_SETTINGS)
        else HelpStep(Kind.BAD, "EF Mesh isn't allowed to use Bluetooth.", "Tap Allow Bluetooth, then allow $where when your phone asks.", WhyAction.ALLOW_BLUETOOTH)
    }
    val reason = (radio.link as? Link.Lost)?.reason
    if (LinkProblems.isPairing(reason))
        return HelpStep(Kind.BAD, "Your phone and radio don't recognise each other any more.",
            "This happens after a radio is reset or updated. In your phone's Bluetooth settings, forget the radio, then connect again. Your phone will ask for the code.",
            WhyAction.OPEN_BLUETOOTH_SETTINGS)
    val lost = radio.lostAtMs
    if (lost != null) {
        val b = radio.state.batteryLevel?.takeIf { it in 0..100 }
        return HelpStep(Kind.BAD, "Your phone lost your radio ${PlainWords.ago(lost, nowMs)}." + (b?.let { " Its battery was $it%." } ?: ""),
            "Turn the radio on and keep it close. If it's flat, charge it.", WhyAction.CONNECT)
    }
    val failing = (radio.link as? Link.Lost)?.let { it.attempt >= 2 } == true
    if (phone.radioNotFound || failing)
        return HelpStep(Kind.BAD, "Your radio isn't showing up.",
            "Is it on? Is another radio app connected to it, on this phone or a friend's? Close that app: a radio talks to one app at a time.", WhyAction.CONNECT)
    return HelpStep(Kind.BAD, "Your phone isn't connected to your radio.", "Turn the radio on, keep it close, and tap Connect my radio.", WhyAction.CONNECT)
}

/** Which chat the radio sends its automatic position to first, in plain words. */
private fun firstPositionChat(radio: RadioView): String {
    val c = radio.snapshot.liveChannels.filter { it.settings.moduleSettings.positionPrecision != 0 }.minByOrNull { it.index } ?: return "another chat"
    return when (Checker.classify(c)) {
        "primary" -> "the radio default chat"; "forest-chat" -> "forest-chat"
        else -> c.settings.name.ifEmpty { "another chat" }
    }
}

/** The radio can't place itself: no GPS (or it's off) and no fixed position. */
fun radioHasNoGps(radio: RadioView): Boolean = radio.snapshot.position.let { it.gpsMode != Config.PositionConfig.GpsMode.ENABLED && !it.fixedPosition }

/**
 * The step-by-step "why can't I talk", from the live radio and the phone, first problem first (TROUBLESHOOT-AUDIT
 * P1-P5; same steps and words as the iPhone app). Every problem carries the one button that fixes it.
 */
fun whySteps(radio: RadioView, sharing: Boolean, nowMs: Long, phone: PhoneSide = PhoneSide()): List<HelpStep> {
    if (!radio.connected) return listOf(disconnectedStep(radio, phone, nowMs))
    val s = mutableListOf(HelpStep(Kind.GOOD, "Your phone is connected to your radio."))
    val f = radio.findings(sharing)
    val ids = f.map { it.id }.toSet()

    // P3: every setting that stops talking, named.
    val settings = SETTING_PHRASES.filterKeys { it in ids }.values.toList()
    val firmware = FIRMWARE_PHRASES.filterKeys { it in ids }.values.toList()
    val line = "Your radio isn't on the Forest settings, so it can't hear anyone there: "
    if (settings.isEmpty() && firmware.isEmpty()) s += HelpStep(Kind.GOOD, "Your radio is on the Forest settings.")
    if (settings.isNotEmpty()) s += HelpStep(Kind.BAD, line + joinPhrases(settings) + ".",
        "Tap Set up for Electric Forest. It fixes this in one go and your radio restarts once.", WhyAction.SET_UP)
    if (firmware.isNotEmpty()) s += HelpStep(Kind.BAD, line + joinPhrases(firmware) + ".",
        "Update your radio at efmesh.com/flash with a computer, or ask an EF Mesh volunteer.", WhyAction.UPDATE_FIRMWARE)
    val canHear = settings.isEmpty() && firmware.isEmpty()

    val sq = radio.squad
    val sample = "placeholder" in ids || ids.any { it.startsWith("pos-placeholder-") }
    // P5 first row: the sample squad isn't a squad (everyone has its code).
    if (sample) s += HelpStep(Kind.BAD, "You're on the sample squad. Everyone has its code, so it isn't private.", "Start your own squad or scan a friend's.", WhyAction.SQUAD)
    if (sq == null) {
        if (!sample) s += HelpStep(Kind.BAD, "You're not in a squad yet.", "Squad tab: start one, or scan your friends' code.", WhyAction.SQUAD)
    } else {
        s += HelpStep(Kind.GOOD, "You're in the squad ${sq.second.name}.")
        // P4: range or a different squad, from the radios heard lately (no 2-hour wait).
        if (canHear) {
            val me = radio.state.myNodeNum
            val others = radio.state.nodes.values.count { it.num != me && it.lastHeardMs?.let { t -> nowMs - t <= RANGE_WINDOW_MS } == true }
            val members = radio.squadMembers(nowMs)
            val heardOn = { n: com.efmesh.core.radio.NodeEntry -> n.heardOnChannelMs[sq.first] }
            val recent = members.filter { heardOn(it)?.let { t -> nowMs - t <= SQUAD_RECENT_MS } == true }
            when {
                others == 0 -> s += HelpStep(Kind.WARN, "Your radio hasn't heard any other radio for 15 minutes.",
                    "You may be out of range. Hold your radio above your head, step out of the trees or the thick of the crowd, or move towards a stage.", WhyAction.TIPS)
                recent.isEmpty() -> s += HelpStep(Kind.WARN,
                    if (others == 1) "Your radio hears 1 radio nearby, but it isn't in your squad." else "Your radio hears $others radios nearby, but none of them is in your squad.",
                    "Your friends may be in a different squad. The squad name and code must match exactly, capitals too: 'Owls' and 'owls' are two different squads. " +
                        "Scan a friend's squad code again to be sure. Here it's ${sq.second.name}, check code ${squadCheckCode(sq.second)}: a friend's phone must show the same.",
                    WhyAction.SCAN_SQUAD_CODE)
                else -> {
                    s += HelpStep(Kind.GOOD, "${recent.size} from your squad heard recently.")
                    for (m in (members - recent.toSet()).sortedBy { heardOn(it) ?: 0L }.take(3)) {
                        val b = radio.state.nodes[m.num]?.batteryLevel?.takeIf { it in 0..100 }
                        s += HelpStep(Kind.INFO, "${m.name}: last heard ${PlainWords.ago(heardOn(m), nowMs)}." + (b?.let { " Battery was $it%." } ?: ""),
                            "Their radio may be off, flat or out of range.")
                    }
                }
            }
        }
        // P5: they can hear me but can't see me on the map.
        val prec = radio.snapshot.channel(sq.first)?.settings?.moduleSettings?.positionPrecision ?: 0
        if (ids.any { it in POSITION_ORDER }) s += HelpStep(Kind.WARN, "Your location goes to ${firstPositionChat(radio)} instead of your squad.",
            "Tap Set up for Electric Forest to put your squad first.", WhyAction.SET_UP)
        else if (prec == 0) s += HelpStep(Kind.INFO, "You've turned off sharing your location with your squad.", "Squad tab, Who can see where I am.", WhyAction.WHO_CAN_SEE)
        if (prec != 0 && radioHasNoGps(radio) && phone.location != Permission.GRANTED) s += HelpStep(Kind.WARN,
            "Your squad can't see where you are: your radio has no GPS and EF Mesh can't use your phone's location.",
            if (phone.location == Permission.DENIED_FOR_GOOD) "Allow location in Settings, Apps, EF Mesh, Permissions, Location: Allow only while using the app."
            else "Tap Allow location, then choose While using the app.",
            if (phone.location == Permission.DENIED_FOR_GOOD) WhyAction.OPEN_APP_SETTINGS else WhyAction.ALLOW_LOCATION)
    }

    val failed = radio.messages.count { it.mine && it.delivery == Delivery.NOT_DELIVERED }
    if (failed > 0) s += HelpStep(Kind.WARN, if (failed == 1) "1 message wasn't delivered." else "$failed messages weren't delivered.",
        "You may be too far away or behind a hill or crowd. Try again from higher up or closer to a stage. Messages often get through a minute later.", WhyAction.RESEND,
        focus = WhyFocus.NOT_DELIVERED)
    // Squad and forest-chat texts no other radio repeated (spec/PROTOCOL.md "Delivery states"): not a failure, friends
    // close by may have heard it straight from this radio. Same words as the iPhone app.
    val unrepeated = radio.messages.count { it.mine && it.delivery == Delivery.NOT_REPEATED }
    if (unrepeated > 0) s += HelpStep(Kind.INFO, "No radio nearby repeated $unrepeated of your messages.",
        "Friends close by may still have got it straight from your radio. If nobody answers, try again from higher up or closer to a stage.",
        focus = WhyFocus.NOT_REPEATED)
    val b = radio.state.batteryLevel
    if (b != null && b in 1..20) s += HelpStep(Kind.WARN, "Your radio's battery is low ($b%).", "Charge it. A dying radio stops sending first.")
    return s
}

@Composable
fun WhyCantITalkScreen(radio: RadioView, sharing: Boolean, nowMs: Long, onBack: () -> Unit, phone: PhoneSide = PhoneSide(),
                       checking: Boolean = false, focus: WhyFocus? = null, initialFineOpen: Boolean = false, onAction: (WhyAction) -> Unit = {}) {
    val p = LocalPalette.current
    val (shown, fine) = whyLayout(whySteps(radio, sharing, nowMs, phone), focus)
    var fineOpen by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(initialFineOpen) }
    // The answer replaces "Looking for your radio…" in place: TalkBack says the first finding when it does, but only
    // after a look this screen saw (not on opening it, where the first card is read anyway).
    var looked by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    if (checking) looked = true
    TabPage(announce = if (checking) "Looking for your radio" else if (looked) (shown.firstOrNull() ?: fine.firstOrNull())?.text.orEmpty() else "") {
        BackRow(onBack)
        PageTitle(WHY_TITLE)
        if (checking) InfoCard { StatusLine(Kind.INFO, "Looking for your radio…") }
        for (st in shown) InfoCard {
            StatusLine(st.kind, st.text)
            if (st.fix != null) Text(st.fix, fontSize = 17.sp, color = p.text, modifier = Modifier.padding(start = 38.dp))
            // Every problem comes with the action that fixes it (UX F16, F18).
            if (st.action != null) BigButton(st.action.words, style = if (st.kind == Kind.BAD) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY) { onAction(st.action) }
        }
        // Passed checks: one folded row, so the thing to fix is never pushed below the fold (UX-4 W4-1).
        if (fine.isNotEmpty()) InfoCard {
            androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = androidx.compose.ui.semantics.Role.Button) { fineOpen = !fineOpen }
                .semantics(mergeDescendants = true) { contentDescription = fineWords(fine.size, shown.isNotEmpty()); stateDescription = if (fineOpen) "shown" else "folded" },
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { StatusLine(Kind.GOOD, fineWords(fine.size, shown.isNotEmpty())) }
                androidx.compose.material3.Icon(if (fineOpen) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null, tint = p.secondary)
            }
            if (fineOpen) for (st in fine) Text(st.text, fontSize = 17.sp, color = p.text, modifier = Modifier.padding(start = 38.dp))
        }
        InfoCard {
            Text("Still stuck?", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.semantics { heading() })
            Text("Find an EF Mesh volunteer at a help point, or show this screen to a friend whose radio works.", fontSize = 17.sp, color = p.text)
        }
    }
}
