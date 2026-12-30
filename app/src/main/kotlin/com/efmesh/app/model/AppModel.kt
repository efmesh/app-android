// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.model

import android.content.Context
import android.content.SharedPreferences
import com.efmesh.app.ui.ThemeMode
import com.efmesh.ble.BleScanner
import com.efmesh.ble.BleTransport
import com.efmesh.ble.FoundRadio
import com.efmesh.core.mqtt.OffReason
import com.efmesh.core.mqtt.PhoneUplink
import com.efmesh.core.mqtt.UplinkStatus
import com.efmesh.core.radio.ChatMessage
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.NodeEntry
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.RadioState
import com.efmesh.core.radio.TcpTransport
import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.EfPlan
import com.efmesh.core.rules.Finding
import com.efmesh.core.rules.Profile
import com.efmesh.core.rules.Severity
import com.efmesh.core.rules.Snapshot
import com.efmesh.core.rules.Squad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class Route { WELCOME, PERMISSIONS, SCAN, CONNECTING, EF_CHECK, SQUAD, NAME, MAIN }
enum class Tab(val words: String) { MAP("Map"), CHAT("Chat"), SQUAD("Squad"), HELP("Help") }

/** A conversation: a channel (squad, forest-chat, everyone) or one person. */
sealed interface Conversation {
    data class OnChannel(val index: Int) : Conversation
    data class Direct(val num: Int) : Conversation
}

/** Everything a screen needs to know about the radio, as one value (also what screenshot tests fake). */
data class RadioView(
    val link: Link = Link.Idle,
    val state: RadioState = RadioState(),
    val messages: List<ChatMessage> = emptyList(),
    val radioName: String? = null,
    /** "Try without a radio": nothing is really sent, so no message may ever say "delivered" (UX-2 N02). */
    val demo: Boolean = false,
    /** The saved roster of the current squad (friends heard on it before, across restarts). */
    val roster: Map<Int, SquadSighting> = emptyMap(),
    /** When the phone last lost the radio (it was connected, then the link dropped), or null. */
    val lostAtMs: Long? = null,
) {
    val connected get() = link == Link.Ready || link == Link.Downloading
    val snapshot: Snapshot get() = state.snapshot
    /** The person's squad: the first real private channel (never the sample squad). */
    val squad: Pair<Int, Squad>? get() = snapshot.liveChannels.firstOrNull { Checker.classify(it) == "squad" }
        ?.let { it.index to Squad(it.settings.name, it.settings.psk.toByteArray()) }
    /**
     * The slot a direct message goes out on: the squad's (Lead decision after PARITY-REVIEW B2, spec/PROTOCOL.md "Direct
     * messages"). The radio uses PKI when both radios have keys; if they haven't swapped them yet it falls back to this
     * channel's key, which is then the squad's secret, never the public default key everyone has (slot 0). No squad: no
     * direct messages (null).
     */
    val dmChannel: Int? get() = squad?.first
    fun findings(sharing: Boolean): List<Finding> = if (state.configComplete) Checker.check(snapshot, sharing) else emptyList()
    fun isEfReady(sharing: Boolean) = state.configComplete && findings(sharing).none { it.sev != Severity.INFO && !it.id.startsWith("fw-") || it.id == "fw-old" || it.id == "fw-3x" }
    fun plan(squad: Squad?, sharing: Boolean): EfPlan? = if (state.configComplete) Profile.planEfSetup(snapshot, squad, sharing) else null
    fun name(num: Int): String = (state.nodes[num]?.name?.let(SafeText::name)?.ifBlank { null }) ?: NodeEntry.idString(num)

    /**
     * Squad members: radios heard on the squad channel within the festival window (any packet, live or remembered),
     * not us; each with its last squad position (SquadRoster).
     */
    fun squadMembers(nowMs: Long): List<NodeEntry> {
        val idx = squad?.first ?: return emptyList()
        return SquadRoster.members(state.nodes, idx, state.myNodeNum, roster, nowMs)
    }

    fun conversationTitle(c: Conversation): String = when (c) {
        is Conversation.OnChannel -> snapshot.channel(c.index)?.let { ch ->
            when (Checker.classify(ch)) { "squad" -> "Squad: ${ch.settings.name}"; "forest-chat" -> "forest-chat (everyone)"; "primary" -> "Radio default chat (few people use it)"; else -> ch.settings.name.ifEmpty { "Chat ${c.index + 1}" } }
        } ?: "Chat ${c.index + 1}"
        is Conversation.Direct -> name(c.num)
    }

    fun messagesIn(c: Conversation): List<ChatMessage> = when (c) {
        is Conversation.OnChannel -> messages.filter { !it.isDirect && it.channel == c.index }
        is Conversation.Direct -> messages.filter { it.isDirect && (it.from == c.num || it.to == c.num) }
    }

    /**
     * Squad first, forest-chat second, then direct messages (PRODUCT flow 6). The radio's default chat shows
     * only once someone wrote there, last, so there is one obvious "everyone" chat (UX F32).
     */
    fun conversations(): List<Conversation> {
        val live = snapshot.liveChannels
        val order = listOf("squad", "forest-chat", "primary")
        val chans = live.filter { Checker.classify(it) in order }.sortedBy { order.indexOf(Checker.classify(it)) }.map { Conversation.OnChannel(it.index) }
            .filter { c -> snapshot.channel(c.index)?.let { Checker.classify(it) } != "primary" || messagesIn(c).isNotEmpty() }
        val me = state.myNodeNum
        val dms = messages.filter { it.isDirect }.map { if (it.mine) it.to else it.from }.filter { it != me }.distinct().map { Conversation.Direct(it) }
        return chans + dms
    }
}

/** App settings that survive restarts. */
class Settings(private val prefs: SharedPreferences?) {
    private val mem = mutableMapOf<String, Any>()
    private fun b(k: String, d: Boolean) = prefs?.getBoolean(k, d) ?: (mem[k] as? Boolean ?: d)
    private fun put(k: String, v: Any) { mem[k] = v; prefs?.edit()?.apply { when (v) { is Boolean -> putBoolean(k, v); is String -> putString(k, v) }; apply() } }
    var onboarded: Boolean get() = b("onboarded", false); set(v) = put("onboarded", v)
    /** Sharing network health with EF Mesh: on by default, opt-out (owner decision). */
    var sharing: Boolean get() = b("sharing", true); set(v) = put("sharing", v)
    /** "Sharing with EF Mesh" through the phone (MQTT client proxy): on, opt-out; off when the radio is on Wi-Fi. */
    var phoneUplink: Boolean get() = b("phoneUplink", true); set(v) = put("phoneUplink", v)
    var backgroundLocation: Boolean get() = b("bgLocation", false); set(v) = put("bgLocation", v)
    var theme: ThemeMode get() = ThemeMode.valueOf(prefs?.getString("theme", null) ?: (mem["theme"] as? String) ?: "AUTO"); set(v) = put("theme", v.name)
    /** Map layer groups the user hid (chip keys); null until they first toggle one, so the style's defaults apply. */
    var hiddenLayers: Set<String>?
        get() = (prefs?.getString("hiddenLayers", null) ?: mem["hiddenLayers"] as? String)?.split(',')?.filter { it.isNotEmpty() }?.toSet()
        set(v) = put("hiddenLayers", v.orEmpty().sorted().joinToString(","))
    /** The in-app notification ask was answered (allowed or "Not now"): never shown again. */
    var notifyAsked: Boolean get() = b("notifyAsked", false); set(v) = put("notifyAsked", v)
    /** Meeting points marked Done (keys), newest last; bounded by [MEET_DONE_KEPT]. */
    var meetDone: Set<String>
        get() = (prefs?.getString("meetDone", null) ?: mem["meetDone"] as? String)?.split('\n')?.filter { it.isNotEmpty() }?.toCollection(LinkedHashSet()) ?: emptySet()
        set(v) = put("meetDone", v.joinToString("\n"))
    var lastRadio: String? get() = prefs?.getString("lastRadio", null) ?: mem["lastRadio"] as? String; set(v) = put("lastRadio", v ?: "")
}

/** How many Done meeting points are remembered (a 6-hour meeting point needs only the last few). */
const val MEET_DONE_KEPT = 50

/**
 * Reopening the app reconnects to the remembered radio (PARITY-REVIEW B15, as iOS): only after onboarding, on the main
 * screen, with no session yet (Idle), not in the demo, with Bluetooth on and allowed, once per launch.
 */
fun shouldReconnectOnLaunch(onboarded: Boolean, route: Route, link: Link, demo: Boolean, bluetoothReady: Boolean, lastRadio: String?, alreadyTried: Boolean): Boolean =
    onboarded && route == Route.MAIN && link == Link.Idle && !demo && bluetoothReady && !lastRadio.isNullOrEmpty() && !alreadyTried

/** Why a direct message didn't go: there is no squad channel to carry it (B2). */
const val NO_SQUAD_FOR_DM = "Direct messages go through your squad's chat. Start or join a squad first."

/** Owns the radio session for the whole app (one radio at a time). */
@OptIn(ExperimentalCoroutinesApi::class)
class AppModel(private val context: Context?, val scope: CoroutineScope,
               /** BuildConfig.UPLINK_AVAILABLE: false builds have no phone uplink at all (store "Data Not Collected"). */
               val uplinkAvailable: Boolean = true) {
    val settings = Settings(context?.getSharedPreferences("efmesh", Context.MODE_PRIVATE))
    val route = MutableStateFlow(if (settings.onboarded) Route.MAIN else Route.WELCOME)
    val tab = MutableStateFlow(Tab.MAP)
    val theme = MutableStateFlow(settings.theme)
    val sharing = MutableStateFlow(settings.sharing)
    val phoneUplink = MutableStateFlow(settings.phoneUplink)
    /** The phone uplink runs only in builds that have it AND while the person leaves it on. */
    private val uplinkAllowed = MutableStateFlow(uplinkAvailable && settings.phoneUplink)
    private var uplink: PhoneUplink? = null
    private val uplinkNow = MutableStateFlow<PhoneUplink?>(null)
    /** For Advanced: what the phone uplink is doing (Off with a reason, Connecting, Connected, Waiting). */
    val uplinkStatus: StateFlow<UplinkStatus> = uplinkNow.flatMapLatest { it?.status ?: flowOf(UplinkStatus.Off(OffReason.NO_RADIO)) }
        .stateIn(scope, SharingStarted.Eagerly, UplinkStatus.Off(OffReason.NO_RADIO))
    val lastError = MutableStateFlow<String?>(null)
    val scanner: BleScanner? = context?.let { BleScanner(it) }
    private val session = MutableStateFlow<RadioSession?>(null)
    private val radioName = MutableStateFlow<String?>(null)
    val logLines = ArrayDeque<String>()

    /** "Try without a radio": a made-up squad on the real map. Not saved; the app starts normally next time. */
    val demo = MutableStateFlow(false)
    private var demoStartedAt = 0L
    private val demoSent = MutableStateFlow<List<ChatMessage>>(emptyList())

    private val rosters = RosterStore(context?.getSharedPreferences("efmesh-squad", Context.MODE_PRIVATE))
    /** The current squad's saved roster, kept up to date from the radio (squad id -> sightings). */
    private val roster = MutableStateFlow<Pair<String, Map<Int, SquadSighting>>?>(null)
    /** When the link last dropped after being up (for "Your phone lost your radio N min ago"). */
    private val lostAt = MutableStateFlow<Long?>(null)

    private val live: StateFlow<RadioView> = session.flatMapLatest { s ->
        if (s == null) flowOf(RadioView())
        else combine(combine(s.link, s.state, s.messages, radioName) { l, st, m, n -> RadioView(l, st, m, n) }, roster, lostAt) { v, r, lost ->
            val id = v.squad?.let { SquadRoster.squadId(it.second) }
            v.copy(roster = if (id != null && r?.first == id) r.second else emptyMap(), lostAtMs = if (v.connected) null else lost)
        }
    }.stateIn(scope, SharingStarted.Eagerly, RadioView())

    /** Remember squad friends as the radio hears them; saved when something changed. */
    private var rosterJob: kotlinx.coroutines.Job? = null
    private fun trackRoster(s: RadioSession) { rosterJob?.cancel(); rosterJob = scope.launch {
        var wasUp = false
        combine(s.state, s.link) { st, l -> st to l }.collect { (st, l) ->
            val up = l == Link.Ready || l == Link.Downloading
            if (wasUp && !up) lostAt.value = System.currentTimeMillis()
            if (up) lostAt.value = null
            wasUp = up
            if (!st.configComplete) return@collect
            val v = RadioView(state = st)
            val sq = v.squad ?: return@collect
            val id = SquadRoster.squadId(sq.second)
            val old = roster.value?.takeIf { it.first == id }?.second ?: rosters.load(id)
            val next = SquadRoster.update(old, st.nodes, sq.first, st.myNodeNum, System.currentTimeMillis())
            if (next != old) rosters.save(id, next)
            roster.value = id to next
        }
    } }

    val radio: StateFlow<RadioView> = combine(live, demo, demoSent) { l, d, sent -> if (d) Demo.radio(demoStartedAt, sent) else l }
        .stateIn(scope, SharingStarted.Eagerly, RadioView())

    fun startDemo() {
        disconnect(); demoStartedAt = System.currentTimeMillis(); demoSent.value = emptyList()
        demo.value = true; tab.value = Tab.MAP; route.value = Route.MAIN
    }
    fun endDemo() { demo.value = false; demoSent.value = emptyList(); route.value = if (settings.onboarded) Route.MAIN else Route.WELCOME }
    private fun demoRefusal(): Boolean { lastError.value = "this is the demo, connect a real radio to change settings"; return false }

    private fun addLog(line: String) = synchronized(logLines) { logLines.addLast(line); while (logLines.size > 500) logLines.removeFirst() }

    /** Called when a radio session starts from the person's tap (the app starts the radio service here). */
    var onSessionStarted: (() -> Unit)? = null
    /** Squad/direct messages that came in the background while notifications weren't allowed (for the in-app ask). */
    val missedAlerts = MutableStateFlow(0)

    /**
     * One owner for the radio session (CODE-REVIEW-ANDROID H2): every connect and disconnect is a step in one chain,
     * and each step first waits for the previous one, then closes the old session completely (its BLE link released,
     * its jobs joined) before a new one starts. Nothing ever clears a session it didn't close itself.
     */
    private var ownerStep: Job? = null
    private var logJob: Job? = null

    private fun handOver(next: RadioSession?, name: String?, bluetooth: Boolean): Job {
        val old = session.value
        val oldLog = logJob
        stopUplink(); rosterJob?.cancel(); lostAt.value = null
        if (next != null) { radioName.value = name; session.value = next } else session.value = null
        val prev = ownerStep
        val step = scope.launch {
            prev?.join()
            if (old != null && old !== next) { try { old.close() } catch (_: Exception) {} }
            oldLog?.cancel()
            if (next == null || session.value !== next) return@launch // replaced again meanwhile: the next step owns it
            logJob = scope.launch { next.log.collect { addLog(it) } }
            trackRoster(next)
            next.start()
            // Bluetooth radios only: never the demo radio or a simulated one (PROTOCOL "Phone uplink as built", M6).
            if (uplinkAvailable && bluetooth) PhoneUplink(next, scope, uplinkAllowed, log = ::addLog).also { uplink = it; uplinkNow.value = it }.start()
        }
        ownerStep = step
        return step
    }

    /** Start [s] as the app's radio session (after the old one is fully closed). Visible for tests. */
    internal fun startSession(s: RadioSession, name: String, bluetooth: Boolean): Job {
        onSessionStarted?.invoke()
        return handOver(s, name, bluetooth)
    }

    private fun stopUplink() { uplink?.stop(); uplink = null; uplinkNow.value = null }

    fun connect(found: FoundRadio) {
        val ctx = context ?: return; val dev = found.device ?: return
        lastError.value = null
        settings.lastRadio = found.address
        startSession(RadioSession({ BleTransport(ctx, dev) }, scope), found.name, bluetooth = true)
    }

    /** Debug builds: meshtasticd over TCP (sim/). Never in the release UI. */
    fun connectTcp(host: String, port: Int) { startSession(RadioSession({ TcpTransport(host, port) }, scope), "Simulator $host:$port", bluetooth = false) }

    fun disconnect() { handOver(null, null, bluetooth = false) }

    fun current(): RadioSession? = session.value

    fun finishOnboarding() { settings.onboarded = true; route.value = Route.MAIN }
    fun afterConnect() { if (route.value == Route.CONNECTING || route.value == Route.SCAN) route.value = Route.EF_CHECK }
    fun afterEfCheck() { route.value = if (radio.value.squad == null) Route.SQUAD else Route.NAME }

    fun setTheme(m: ThemeMode) { settings.theme = m; theme.value = m }
    fun setSharing(v: Boolean) { settings.sharing = v; sharing.value = v }
    fun setPhoneUplink(v: Boolean) { settings.phoneUplink = v; phoneUplink.value = v; uplinkAllowed.value = uplinkAvailable && v }

    /** Apply an EF plan (and the squad in it). Returns true when the radio took it. */
    suspend fun apply(plan: EfPlan): Boolean = if (demo.value) demoRefusal() else try { current()?.applyWrites(plan.writes); current() != null } catch (e: Exception) { lastError.value = e.message; false }

    /**
     * First run: the EF plan (if one is waiting) and the name in one edit transaction, so the radio restarts
     * once. A blank name applies just the plan. Returns true when the radio took it.
     */
    suspend fun finishSetup(plan: EfPlan?, long: String, short: String): Boolean = if (demo.value) demoRefusal() else try {
        current()?.applySetup(plan?.writes ?: emptyList(), long.trim().ifEmpty { null }, short.trim()); current() != null
    } catch (e: Exception) { lastError.value = e.message; false }

    /** Who can see where I am: one channel's position precision (32 exact, 19 about 90 m, 0 off). A lone channel write: no restart. */
    suspend fun setPrecision(index: Int, precision: Int): Boolean = if (demo.value) demoRefusal() else try {
        val s = current() ?: throw IllegalStateException("no radio")
        val c = radio.value.snapshot.channel(index) ?: throw IllegalStateException("no such chat")
        s.setChannel(c.toBuilder().setSettings(c.settings.toBuilder().setModuleSettings(c.settings.moduleSettings.toBuilder().setPositionPrecision(precision))).build())
        true
    } catch (e: Exception) { lastError.value = e.message; false }

    /**
     * Battery and signal reports to EF Mesh (the setup page's sharing opt-in), applied now: exactly what the setup sets
     * for that choice ([Profile.sharingWrites], as iOS). Off also stops forest-chat's rough position; On writes the whole
     * EF MQTT preset back (PARITY-REVIEW B1: Off then On used to leave MQTT off).
     */
    suspend fun setReports(on: Boolean): Boolean {
        setSharing(on)
        if (demo.value) return true
        return try {
            val s = current() ?: return true
            val snap = radio.value.snapshot
            s.applyWrites(Profile.sharingWrites(snap, on))
            true
        } catch (e: Exception) { lastError.value = e.message; false }
    }

    /** Meeting points this phone marked Done (hidden here only; nothing is sent). Saved across launches (PARITY-REVIEW B37, as iOS). */
    val meetDone = MutableStateFlow(settings.meetDone)
    fun markMeetDone(key: String) { val next = (meetDone.value + key).toList().takeLast(MEET_DONE_KEPT).toSet(); meetDone.value = next; settings.meetDone = next }

    /** "Meet here": one ordinary squad text (spec/PROTOCOL.md "Meet here"), through the radio's 2 s text queue, never resent by itself. */
    suspend fun sendMeet(p: MeetPoint): Boolean {
        if (!p.lat.isFinite() || !p.lon.isFinite()) return false // L4: Meet.format refuses these
        val sq = radio.value.squad ?: return false
        return send(Meet.format(p), Conversation.OnChannel(sq.first))
    }

    /** "Send again" on an undelivered message (UX F18): the same text to the same place. */
    suspend fun resend(m: ChatMessage): Boolean = send(m.text, if (m.isDirect) Conversation.Direct(m.to) else Conversation.OnChannel(m.channel))

    suspend fun setName(long: String, short: String): Boolean = if (demo.value) demoRefusal() else try { current()?.setOwner(long, short); current() != null } catch (e: Exception) { lastError.value = e.message; false }

    suspend fun send(text: String, c: Conversation): Boolean = if (demo.value) {
        val (ch, to) = when (c) { is Conversation.OnChannel -> c.index to -1; is Conversation.Direct -> (radio.value.dmChannel ?: 0) to c.num }
        demoSent.value = demoSent.value + ChatMessage(1000 + demoSent.value.size, Demo.ME, to, ch, text, System.currentTimeMillis(), mine = true,
            delivery = null)
        true
    } else try {
        val s = current() ?: return false
        when (c) {
            is Conversation.OnChannel -> s.sendText(text, c.index)
            // Never slot 0: without swapped keys that would go out under the public default key (B2).
            is Conversation.Direct -> s.sendText(text, radio.value.dmChannel ?: throw IllegalStateException(NO_SQUAD_FOR_DM), c.num)
        }
        true
    } catch (e: Exception) { lastError.value = e.message; false }
}
