// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.efmesh.app.model.AppModel
import com.efmesh.app.model.Conversation
import com.efmesh.app.model.MapPackage
import com.efmesh.app.model.PhoneLocation
import com.efmesh.app.model.RadioView
import com.efmesh.app.model.Route
import com.efmesh.app.model.Tab
import com.efmesh.app.screens.AdvancedScreen
import com.efmesh.app.screens.ChangesScreen
import com.efmesh.app.screens.ChatListScreen
import com.efmesh.app.screens.ConnectingScreen
import com.efmesh.app.screens.ConversationScreen
import com.efmesh.app.screens.EfCheckScreen
import com.efmesh.app.screens.HelpTab
import com.efmesh.app.screens.InviteScreen
import com.efmesh.app.screens.JoinSquadScreen
import com.efmesh.app.screens.LicenceScreen
import com.efmesh.app.screens.SOURCE_URL
import com.efmesh.app.screens.MapInputs
import com.efmesh.app.screens.MapPeople
import com.efmesh.app.screens.MapTab
import com.efmesh.app.screens.NameScreen
import com.efmesh.app.screens.PermissionsScreen
import com.efmesh.app.screens.PickSquadScreen
import com.efmesh.app.screens.PrivacyScreen
import com.efmesh.app.screens.RadioPill
import com.efmesh.app.screens.RadioSheet
import com.efmesh.app.screens.ScanScreen
import com.efmesh.app.screens.SquadChoiceScreen
import com.efmesh.app.screens.SquadTab
import com.efmesh.app.screens.StartSquadScreen
import com.efmesh.app.screens.TipsScreen
import com.efmesh.app.screens.WelcomeScreen
import com.efmesh.app.screens.WhyCantITalkScreen
import com.efmesh.app.screens.NotificationAskCard
import com.efmesh.app.screens.FLASH_URL
import com.efmesh.app.screens.Permission
import com.efmesh.app.screens.PhoneSide
import com.efmesh.app.screens.WhyAction
import kotlinx.coroutines.flow.first
import com.efmesh.app.screens.autoShortName
import com.efmesh.app.ui.LocalPalette
import com.efmesh.ble.BluetoothStatus
import com.efmesh.ble.FoundRadio
import com.efmesh.core.radio.Link
import com.efmesh.core.rules.Squad
import com.efmesh.core.rules.SquadRules
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Sub-pages shown over the tabs (one level deep, Back returns). */
sealed interface Overlay {
    data object Radio : Overlay
    /** [focus]: opened from a bubble's "Why?", so that card comes first (UX-4 W4-1). */
    data class Why(val focus: com.efmesh.app.screens.WhyFocus? = null) : Overlay
    data object Tips : Overlay
    data object Advanced : Overlay
    data object Licence : Overlay
    data object Privacy : Overlay
    data object EfCheck : Overlay
    /** [joining]: a friend's squad from a scan or link, so the title asks "Join Glowworms?" (UX F15). */
    data class Changes(val squad: Squad?, val joining: Boolean = false) : Overlay
    data object StartSquad : Overlay
    data object JoinSquad : Overlay
    data class PickSquad(val squads: List<Squad>) : Overlay
    data class Invite(val squad: Squad) : Overlay
    data object Name : Overlay
    data class Thread(val c: Conversation) : Overlay
}

private fun blePermissions() = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

@Composable
fun EfMeshApp(model: AppModel, location: PhoneLocation, pendingLink: String?, openChat: String? = null, onOpenChatDone: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val route by model.route.collectAsState()
    val tab by model.tab.collectAsState()
    val radio by model.radio.collectAsState()
    val sharing by model.sharing.collectAsState()
    val phoneUplink by model.phoneUplink.collectAsState()
    val uplinkStatus by model.uplinkStatus.collectAsState()
    val theme by model.theme.collectAsState()
    val fix by location.fix.collectAsState()
    val demo by model.demo.collectAsState()
    val mapPkg = remember { runCatching { MapPackage.load(ctx) }.getOrNull() }
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    /** Where Back from Why can't I talk returns: the chat whose "Why?" link opened it, else nothing. */
    var whyFrom by remember { mutableStateOf<Overlay?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var hidden by remember { mutableStateOf(model.settings.hiddenLayers ?: mapPkg?.defaultHidden ?: emptySet()) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var squadName by remember { mutableStateOf("") }
    var joinLink by remember { mutableStateOf(pendingLink ?: "") }
    var joinError by remember { mutableStateOf<String?>(null) }
    var inviteFull by remember { mutableStateOf(true) }
    var longName by remember { mutableStateOf("") }
    var shortName by remember { mutableStateOf("") }
    // First run: "Set up" waits here and goes to the radio with the name, in one transaction (one restart).
    var pendingSetup by remember { mutableStateOf(false) }
    var pendingSquad by remember { mutableStateOf<Squad?>(null) }
    // First run, "No code" with no squad yet: What will change waits until the squad is chosen, so it shows once, with
    // the squad in it (UX-4 W4-7). Set while it hasn't been shown.
    var changesPending by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var showRaw by remember { mutableStateOf(false) }
    var radios by remember { mutableStateOf(listOf<FoundRadio>()) }
    var findFriend by remember { mutableStateOf<com.efmesh.core.radio.NodeEntry?>(null) }
    // "Find" on a meet bubble: bumped to open the meeting point on the map.
    var findMeet by remember { mutableStateOf(0) }
    val meetDone by model.meetDone.collectAsState()
    var privacySaved by remember { mutableStateOf<String?>(null) }
    var privacyPart by remember { mutableStateOf<com.efmesh.app.screens.PrivacyPart?>(null) }
    var lastPicked by remember { mutableStateOf<FoundRadio?>(null) }
    var bgLocation by remember { mutableStateOf(model.settings.backgroundLocation) }
    fun has(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    var cameraOk by remember { mutableStateOf(has(Manifest.permission.CAMERA)) }
    var bleOk by remember { mutableStateOf(blePermissions().all { has(it) }) }
    var locOk by remember { mutableStateOf(has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION)) }
    // After first-run setup: open the squad chat once, keyboard up, "You're in Glowworms. Say hi" (N17).
    var helloSquad by remember { mutableStateOf<String?>(null) }
    var helloThread by remember { mutableStateOf<Conversation?>(null) }
    val compass = remember { com.efmesh.app.model.Compass(ctx) }
    val heading by compass.heading.collectAsState()

    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(15_000) } }
    // A message notification was tapped: that conversation, on the Chat tab.
    LaunchedEffect(openChat, route) {
        val c = com.efmesh.app.model.MessageAlerts.parseOpenKey(openChat) ?: return@LaunchedEffect
        if (route != Route.MAIN) return@LaunchedEffect
        model.tab.value = Tab.CHAT; overlay = Overlay.Thread(c); onOpenChatDone()
    }
    // Notification permission, asked in context (Android 13+): see NotificationAskCard.
    val missedAlerts by model.missedAlerts.collectAsState()
    var notifyAsked by remember { mutableStateOf(model.settings.notifyAsked) }
    fun notifyAnswered() { notifyAsked = true; model.settings.notifyAsked = true; model.missedAlerts.value = 0 }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifyAnswered() }
    val needsNotifyPermission = Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)
    val showNotifyAsk = missedAlerts > 0 && !notifyAsked && !demo &&
        (needsNotifyPermission || !androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled())
    LaunchedEffect(pendingLink) { if (pendingLink != null) { joinLink = pendingLink; overlay = Overlay.JoinSquad } }

    // One explanation screen, then Bluetooth and location asked together (the phone shows its prompts one after the other).
    val askAll = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        bleOk = blePermissions().all { r[it] == true || has(it) }
        locOk = r[Manifest.permission.ACCESS_FINE_LOCATION] == true || r[Manifest.permission.ACCESS_COARSE_LOCATION] == true || locOk
        if (locOk) location.start()
        model.route.value = Route.SCAN
    }
    // "Turn on location" from the map's Nearest card.
    var locDeniedForGood by remember { mutableStateOf(false) }
    val askLocMap = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        locOk = r.values.any { it } || locOk
        if (locOk) location.start()
        // Refused and the phone won't ask again: the Nearest card then sends to Settings (UX-3 NEW-8).
        val act = ctx as? android.app.Activity
        locDeniedForGood = !locOk && act != null && !androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(act, Manifest.permission.ACCESS_FINE_LOCATION)
    }
    val askCam = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { cameraOk = it }
    // "Allow Bluetooth" on Why can't I talk: asked again; refused and not asked again = for good, Settings only.
    var bleDeniedForGood by remember { mutableStateOf(false) }
    val askBle = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        bleOk = blePermissions().all { r[it] == true || has(it) }
        val act = ctx as? android.app.Activity
        bleDeniedForGood = !bleOk && act != null && blePermissions().none { androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(act, it) }
    }
    // Why can't I talk: Bluetooth on/off as the phone has it now, and a quick look for the remembered radio.
    var btStatus by remember { mutableStateOf(model.scanner?.status() ?: BluetoothStatus.MISSING) }
    var whyScanning by remember { mutableStateOf(false) }
    var radioNotFound by remember { mutableStateOf(false) }

    if (locOk) LaunchedEffect(Unit) { location.start() }
    // The compass runs only while the Map tab is on screen and the app is in front.
    val mapShowing = route == Route.MAIN && tab == Tab.MAP && overlay == null
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(mapShowing, owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, ev ->
            if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME && mapShowing) compass.start()
            if (ev == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) compass.stop()
            // Back from Settings: location may be on now.
            if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME && !locOk && (has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION))) {
                locOk = true; locDeniedForGood = false; location.start() }
        }
        if (mapShowing && owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) compass.start()
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs); compass.stop() }
    }
    // Name step: the field starts empty; the suggestion is a one-tap chip, never saved unless picked (UX-3 NEW-1).
    val nameSuggestion = remember(radio.state.me?.name, radio.state.myNodeNum) { com.efmesh.app.screens.suggestName(radio.state.me?.name, radio.state.myNodeNum) }
    // First-run landing: once the radio shows the squad (after its restart, or right away), open its chat.
    LaunchedEffect(helloSquad, radio.squad) {
        val want = helloSquad ?: return@LaunchedEffect
        val sq = radio.squad ?: return@LaunchedEffect
        if (sq.second.name == want) { val c = Conversation.OnChannel(sq.first); helloThread = c; helloSquad = null; model.tab.value = Tab.CHAT; overlay = Overlay.Thread(c) }
    }
    // Phone position to the radio: only radios without their own GPS on, precise fixes, at most every 30 s or 50 m (B21, B22).
    val fixGate = remember { com.efmesh.app.model.PhoneFixGate() }
    LaunchedEffect(fix, radio.link) {
        val f = fix ?: return@LaunchedEffect
        if (radio.link != Link.Ready || !com.efmesh.app.model.PhoneFixGate.radioWantsPhoneFix(radio.snapshot)) return@LaunchedEffect
        if (!fixGate.take(f.latitude, f.longitude, if (f.hasAccuracy()) f.accuracy else null, f.time)) return@LaunchedEffect
        runCatching { model.current()?.sendPhonePosition(f.latitude, f.longitude, if (f.hasAltitude()) f.altitude.toInt() else null, (f.time / 1000).toInt()) }
    }
    // Back from Settings or the Bluetooth dialog: permissions and Bluetooth may have changed.
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, ev ->
            if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                bleOk = blePermissions().all { has(it) }; if (bleOk) bleDeniedForGood = false
                btStatus = model.scanner?.status() ?: BluetoothStatus.MISSING
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val whyOpen = overlay is Overlay.Why
    LaunchedEffect(whyOpen) { while (whyOpen) { btStatus = model.scanner?.status() ?: BluetoothStatus.MISSING; delay(2_000) } }
    // No radio session: look for the remembered radio for 20 s. Not found = off, far, or busy with another app (audit P2).
    LaunchedEffect(whyOpen, radio.link, btStatus, bleOk) {
        radioNotFound = false
        val last = model.settings.lastRadio?.ifEmpty { null }
        val idle = radio.link == Link.Idle || radio.link == Link.Closed
        if (!whyOpen || !idle || btStatus != BluetoothStatus.ON || !bleOk || last == null || demo) return@LaunchedEffect
        whyScanning = true
        val seen = runCatching { kotlinx.coroutines.withTimeoutOrNull(20_000) { model.scanner?.scan()?.first { l -> l.any { it.address == last } } } }.getOrNull()
        radioNotFound = seen == null
        whyScanning = false
    }
    // Scan while on the scan screen.
    LaunchedEffect(route, bleOk) {
        if (route == Route.SCAN && bleOk && model.scanner?.status() == BluetoothStatus.ON)
            runCatching { model.scanner?.scan()?.collect { radios = it } }
    }
    // Reopening the app: connect to the remembered radio again by itself (B15), once per launch, if it shows up within 20 s.
    var reconnectTried by remember { mutableStateOf(false) }
    LaunchedEffect(route, radio.link, btStatus, bleOk, demo) {
        val last = model.settings.lastRadio
        if (!com.efmesh.app.model.shouldReconnectOnLaunch(model.settings.onboarded, route, radio.link, demo, bleOk && btStatus == BluetoothStatus.ON, last, reconnectTried)) return@LaunchedEffect
        reconnectTried = true
        val found = runCatching { kotlinx.coroutines.withTimeoutOrNull(20_000) { model.scanner?.scan()?.first { l -> l.any { it.address == last } } }?.firstOrNull { it.address == last } }.getOrNull()
        if (found != null && model.radio.value.link == Link.Idle && !model.demo.value) model.connect(found)
    }
    LaunchedEffect(radio.link, route) {
        if (route == Route.CONNECTING && (radio.link == Link.Ready || radio.link == Link.Downloading)) model.afterConnect()
    }

    fun open(url: String) = runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    fun openAppSettings() = runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))) }
    fun share(text: String, subject: String? = null) = runCatching {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        if (subject != null) i.putExtra(Intent.EXTRA_SUBJECT, subject)
        ctx.startActivity(Intent.createChooser(i, null))
    }
    /**
     * Join a squad. "Scan a friend's code" goes straight to the camera (the phone's own prompt explains it, UX-2 N18);
     * "Join a squad" opens the screen first, so someone with a link can paste it without a camera prompt (UX-4 W4-8).
     */
    fun openJoin(scan: Boolean = false) {
        joinError = null; overlay = Overlay.JoinSquad
        if (scan && !cameraOk) askCam.launch(Manifest.permission.CAMERA)
    }
    fun useLink(text: String) {
        val r = com.efmesh.app.model.SafeText.squadsFromLink(text)
        when {
            !r.ok || r.squads.isEmpty() -> joinError = r.errors.firstOrNull() ?: "That isn't a squad code. Ask your friend to show it again."
            r.squads.size > 1 -> overlay = Overlay.PickSquad(r.squads)
            else -> overlay = Overlay.Changes(r.squads[0], joining = true)
        }
    }
    fun applyPlan(squad: Squad?) {
        if (route != Route.MAIN) {
            if (radio.plan(squad, sharing) == null) return
            val squadSkipped = changesPending
            pendingSetup = true; changesPending = false; if (squad != null) pendingSquad = squad
            overlay = null; error = null
            model.route.value = if (pendingSquad == null && radio.squad == null && !squadSkipped) Route.SQUAD else Route.NAME
            return
        }
        val plan = radio.plan(squad, sharing) ?: return
        working = true; error = null
        scope.launch {
            val ok = model.apply(plan)
            working = false
            if (!ok) { error = model.lastError.value ?: "failed"; return@launch }
            overlay = squad?.let { Overlay.Invite(it) }
        }
    }

    fun finishSetup(long: String, short: String) {
        val plan = if (pendingSetup) radio.plan(pendingSquad, sharing) else null
        if (pendingSetup && plan == null) { error = "your radio is still connecting"; return }
        working = true; error = null
        val squadName = pendingSquad?.name ?: radio.squad?.second?.name
        scope.launch {
            val ok = model.finishSetup(plan, long, short)
            working = false
            if (!ok) { error = model.lastError.value ?: "no radio"; return@launch }
            pendingSetup = false; pendingSquad = null
            model.finishOnboarding()
            if (squadName != null) { model.tab.value = Tab.CHAT; helloSquad = squadName }
        }
    }

    BackHandler(overlay != null) { overlay = if (overlay is Overlay.Why) whyFrom else null; whyFrom = null }

    Box(Modifier.fillMaxSize().background(LocalPalette.current.background)) {
        val o = overlay
        when {
            o != null -> Column(Modifier.fillMaxSize()) {
                if (demo) DemoBanner { overlay = null; model.endDemo() }
                Box(Modifier.weight(1f)) { when (o) {
                Overlay.Radio -> RadioSheet(radio, sharing, onDisconnect = { model.disconnect() }, onConnect = { model.disconnect(); overlay = null; model.route.value = Route.PERMISSIONS }) { overlay = null }
                is Overlay.Why -> WhyCantITalkScreen(radio, sharing, now, onBack = { overlay = whyFrom; whyFrom = null }, focus = o.focus,
                    phone = PhoneSide(btStatus,
                        when { bleOk -> Permission.GRANTED; bleDeniedForGood -> Permission.DENIED_FOR_GOOD; else -> Permission.ASK },
                        nearbyDevices = Build.VERSION.SDK_INT >= 31,
                        location = when { locOk -> Permission.GRANTED; locDeniedForGood -> Permission.DENIED_FOR_GOOD; else -> Permission.ASK },
                        radioNotFound = radioNotFound),
                    checking = whyScanning) { a -> when (a) {
                        WhyAction.CONNECT -> { overlay = null; model.route.value = Route.PERMISSIONS }
                        WhyAction.TURN_ON_BLUETOOTH -> runCatching { ctx.startActivity(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                            .onFailure { runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) } }
                        WhyAction.ALLOW_BLUETOOTH -> askBle.launch(blePermissions())
                        WhyAction.OPEN_APP_SETTINGS -> openAppSettings()
                        WhyAction.OPEN_BLUETOOTH_SETTINGS -> runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
                        WhyAction.SET_UP -> overlay = Overlay.Changes(null)
                        WhyAction.UPDATE_FIRMWARE -> open(FLASH_URL)
                        WhyAction.SCAN_SQUAD_CODE -> openJoin(scan = true)
                        WhyAction.SQUAD -> { overlay = null; model.tab.value = Tab.SQUAD }
                        WhyAction.WHO_CAN_SEE -> { privacySaved = null; privacyPart = null; overlay = Overlay.Privacy }
                        WhyAction.ALLOW_LOCATION -> askLocMap.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        WhyAction.TIPS -> overlay = Overlay.Tips
                        WhyAction.RESEND -> radio.messages.lastOrNull { it.mine && com.efmesh.app.model.PlainWords.failed(it.delivery) }?.let { m -> scope.launch { model.resend(m) } }
                    } }
                Overlay.Tips -> TipsScreen { overlay = null }
                Overlay.Advanced -> AdvancedScreen(radio, theme, model::setTheme, sharing, { v -> scope.launch { model.setReports(v) } }, phoneUplink, model::setPhoneUplink,
                    bgLocation, { bgLocation = it; model.settings.backgroundLocation = it }, mapPkg?.attribution ?: "", showRaw, { showRaw = !showRaw },
                    onExportLog = { share(synchronized(model.logLines) { model.logLines.joinToString("\n") }.ifEmpty { "No log yet." }) },
                    onOfficialApp = { open("https://play.google.com/store/apps/details?id=com.geeksville.mesh") },
                    onForget = { model.settings.lastRadio = null; model.disconnect() }, onBack = { overlay = null }, onLicence = { overlay = Overlay.Licence },
                    uplinkStatus = if (model.uplinkAvailable) com.efmesh.app.screens.uplinkWords(uplinkStatus) else null,
                    uplink = com.efmesh.app.screens.uplinkRow(model.uplinkAvailable, radio)) {
                    com.efmesh.app.screens.ForestChoice(radio, sharing, working, privacySaved, privacyPart) { i, v ->
                        working = true; privacySaved = null; privacyPart = com.efmesh.app.screens.PrivacyPart.FOREST
                        scope.launch { val ok = model.setPrecision(i, v); working = false
                            privacySaved = if (ok) "Saved to your radio." else "Not saved. Keep your radio close and try again." } }
                }
                Overlay.Privacy -> {
                    fun save(part: com.efmesh.app.screens.PrivacyPart, block: suspend () -> Boolean) { working = true; privacySaved = null; privacyPart = part
                        scope.launch { val ok = block(); working = false
                            privacySaved = if (ok) "Saved to your radio." else "Not saved. Keep your radio close and try again." } }
                    PrivacyScreen(radio, sharing, working, privacySaved, onSquad = { i, v -> save(com.efmesh.app.screens.PrivacyPart.SQUAD) { model.setPrecision(i, v) } },
                        onReports = { on -> save(com.efmesh.app.screens.PrivacyPart.REPORTS) { model.setReports(on) } }, savedIn = privacyPart,
                        onConnect = if (demo) null else ({ overlay = null; model.route.value = Route.PERMISSIONS }),
                        onAdvanced = { privacySaved = null; privacyPart = null; overlay = Overlay.Advanced }) { overlay = null }
                }
                Overlay.Licence -> LicenceScreen(remember { listOf("licence/NOTICE.txt", "licence/LICENSE.txt").joinToString("\n\n") { f -> runCatching { ctx.assets.open(f).bufferedReader().use { it.readText() } }.getOrDefault("") }.trim() },
                    SOURCE_URL, ::open) { overlay = Overlay.Advanced }
                Overlay.EfCheck -> EfCheckScreen(radio, sharing, onSetUp = { overlay = Overlay.Changes(null) }, onContinue = { overlay = null }, onOpenLink = ::open)
                is Overlay.Changes -> ChangesScreen(radio.plan(o.squad, sharing), sharing, working, error, onApply = { applyPlan(o.squad) }, joining = if (o.joining) o.squad?.name else null, setupStep = com.efmesh.app.ui.setupStep(radio.link)) { overlay = null }
                Overlay.StartSquad -> StartSquadScreen(squadName, { squadName = it }, onMake = { overlay = Overlay.Changes(it) }) { overlay = null }
                Overlay.JoinSquad -> JoinSquadScreen(joinLink, { joinLink = it; joinError = null }, joinError, cameraOk, onScanned = { joinLink = it; useLink(it) },
                    onAskCamera = { askCam.launch(Manifest.permission.CAMERA) }, onUseLink = { useLink(joinLink) }) { overlay = null }
                is Overlay.PickSquad -> PickSquadScreen(o.squads, onPick = { overlay = Overlay.Changes(it, joining = true) }) { overlay = null }
                is Overlay.Invite -> InviteScreen(o.squad, inviteFull, { inviteFull = it }, onShare = { url ->
                    // A sentence with the link, never a bare link (S16, as iOS): a bare link reads like spam in a group chat.
                    val (subject, text) = com.efmesh.app.screens.inviteShare(o.squad.name, url); share(text, subject) }) { overlay = null }
                Overlay.Name -> NameScreen(longName, shortName, { longName = it; shortName = autoShortName(it) }, { shortName = com.efmesh.app.screens.shortNameInput(it) }, working,
                    onSave = { working = true; scope.launch { model.setName(longName.trim(), shortName.trim()); working = false; overlay = null } }, onSkip = { overlay = null })
                is Overlay.Thread -> ConversationScreen(radio, o.c, now, draft, { draft = it }, onSend = {
                    val t = draft.trim(); draft = ""; helloThread = null; scope.launch { model.send(t, o.c) } }, onBack = { helloThread = null; overlay = null },
                    onResend = { m -> scope.launch { model.resend(m) } }, onWhy = { f -> whyFrom = o; overlay = Overlay.Why(f) },
                    hello = if (helloThread == o.c) radio.squad?.second?.name?.let { "You're in $it. Say hi" } else null, autoFocus = helloThread == o.c,
                    meetDone = meetDone, onFindMeet = { overlay = null; model.tab.value = Tab.MAP; findMeet++ }, onMeetDone = model::markMeetDone)
            } }
            }
            route == Route.WELCOME -> WelcomeScreen(onConnect = { model.route.value = Route.PERMISSIONS }, onJustMap = { model.finishOnboarding() }, onDemo = { model.startDemo() })
            route == Route.PERMISSIONS -> PermissionsScreen {
                askAll.launch((blePermissions().toList() + listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)).distinct().toTypedArray())
            }
            route == Route.SCAN -> ScanScreen(radios, model.scanner?.status() ?: BluetoothStatus.MISSING, !bleOk,
                onPick = { lastPicked = it; model.connect(it); model.route.value = Route.CONNECTING }, onNotNow = { model.finishOnboarding() },
                onSimulator = if (BuildConfig.DEBUG) ({ model.connectTcp(SIM_HOST, 4403); model.route.value = Route.CONNECTING }) else null)
            route == Route.CONNECTING -> ConnectingScreen(
                when (radio.link) { is Link.Lost -> "Trying again…"; Link.Downloading -> "Almost there…"; else -> "Keep your radio close." },
                (radio.link as? Link.Lost)?.reason, onBack = { model.disconnect(); model.route.value = Route.SCAN }, radioName = radio.radioName,
                onRetry = { lastPicked?.let { model.connect(it) } })
            route == Route.EF_CHECK -> EfCheckScreen(radio, sharing, onSetUp = {
                    // No squad yet: choose it first, then one What will change with everything (W4-7).
                    if (radio.squad == null && radio.plan(null, sharing) != null) { pendingSetup = true; changesPending = true; model.route.value = Route.SQUAD }
                    else overlay = Overlay.Changes(null) },
                onContinue = { model.afterEfCheck() }, onOpenLink = ::open, onScanCode = { openJoin(scan = true) })
            route == Route.SQUAD -> SquadChoiceScreen(radio.squad?.second?.name, onStart = { overlay = Overlay.StartSquad }, onJoin = { openJoin() },
                // No squad after all: the Forest settings alone, still shown before anything is written.
                onNotNow = { if (changesPending) overlay = Overlay.Changes(null) else model.route.value = Route.NAME })
            route == Route.NAME -> NameScreen(longName, shortName, { longName = it; shortName = autoShortName(it) }, { shortName = com.efmesh.app.screens.shortNameInput(it) }, working,
                onSave = { val n = com.efmesh.app.screens.nameToSave(longName, shortName)
                    if (n != null) finishSetup(n.first, n.second) else if (pendingSetup) finishSetup("", "") else model.finishOnboarding() },
                onSkip = { if (pendingSetup) finishSetup("", "") else model.finishOnboarding() },
                withSetup = pendingSetup, error = error, suggestion = nameSuggestion, firstRun = true, setupStep = com.efmesh.app.ui.setupStep(radio.link),
                onUseSuggestion = { n -> longName = n; shortName = autoShortName(n); finishSetup(n, autoShortName(n)) })
            else -> MainTabs(tab, { model.tab.value = it }, onEndDemo = if (demo) ({ overlay = null; model.endDemo() }) else null,
                banner = if (showNotifyAsk) ({
                    // Allowed already but switched off in Settings: the phone won't ask, so Settings it is.
                    val forGood = !needsNotifyPermission
                    NotificationAskCard(missedAlerts, forGood, onAllow = {
                        if (forGood) { runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)) }; notifyAnswered() }
                        else askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }, onNotNow = ::notifyAnswered)
                }) else null) {
                when (tab) {
                    Tab.MAP -> { val mapInputs = MapInputs.of(mapPkg, LocalPalette.current.night, demo)
                        MapTab(
                        mapInputs,
                        MapPeople(if (demo) com.efmesh.app.model.Demo.YOU else fix?.let { it.latitude to it.longitude }, radio.squadMembers(now), now,
                            accuracyM = if (demo) null else fix?.takeIf { it.hasAccuracy() }?.accuracy?.toDouble(),
                            meet = com.efmesh.app.model.Meet.active(radio, now, meetDone)), hidden,
                        onToggle = { k -> hidden = if (k in hidden) hidden - k else hidden + k; model.settings.hiddenLayers = hidden },
                        onFriend = { overlay = Overlay.Thread(Conversation.Direct(it.num)) }, findFriend = findFriend,
                        heading = heading, locationAllowed = locOk || demo, pill = { RadioPill(radio) { overlay = Overlay.Radio } },
                        radioDot = if (!demo && radio.link == Link.Ready) com.efmesh.app.screens.RadioDot(
                            "Connected to " + com.efmesh.app.model.PlainWords.radioLabel(radio.radioName).replaceFirstChar { it.lowercase() }) { overlay = Overlay.Radio } else null,
                        onAskLocation = { askLocMap.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) },
                        locationDeniedForGood = locDeniedForGood,
                        onOpenSettings = { runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))) } },
                        squadName = radio.squad?.second?.name, canSendMeet = radio.connected, onSendMeet = { pt -> scope.launch { model.sendMeet(pt) } },
                        onMeetDone = model::markMeetDone, findMeet = findMeet,
                        // Worked out on the phone from the node list it already holds (spec/BUSY.md); nothing is sent.
                        busyOf = { com.efmesh.app.model.BusyView.of(mapInputs.busy, radio.state.nodes.values, radio.connected || demo, System.currentTimeMillis()) }) }
                    Tab.CHAT -> ChatListScreen(radio, now, onOpen = { overlay = Overlay.Thread(it) }, onConnect = { model.route.value = Route.PERMISSIONS }) { RadioPill(radio) { overlay = Overlay.Radio } }
                    Tab.SQUAD -> SquadTab(radio, now, onRadio = { overlay = Overlay.Radio }, onInvite = { radio.squad?.let { overlay = Overlay.Invite(it.second) } },
                        onStart = { overlay = Overlay.StartSquad }, onJoin = { openJoin() },
                        onMessage = { overlay = Overlay.Thread(Conversation.Direct(it.num)) }, onRename = { longName = radio.state.me?.name ?: ""; shortName = radio.state.me?.user?.shortName?.ifEmpty { null } ?: autoShortName(longName); overlay = Overlay.Name },
                        onPrivacy = { privacySaved = null; privacyPart = null; overlay = Overlay.Privacy }, onFind = { findFriend = it; model.tab.value = Tab.MAP })
                    Tab.HELP -> HelpTab(radio, sharing, onRadio = { overlay = Overlay.Radio }, onWhy = { whyFrom = null; overlay = Overlay.Why() }, onCheck = { overlay = Overlay.EfCheck },
                        onTips = { overlay = Overlay.Tips }, onWeb = { open("https://efmesh.com/docs/troubleshooting.html") }, onAdvanced = { overlay = Overlay.Advanced })
                }
            }
        }
    }
}

/** Debug only: the host running sim/ (an emulator reaches the Mac as 10.0.2.2). */
const val SIM_HOST = "10.0.2.2"

@Composable
fun MainTabs(tab: Tab, onTab: (Tab) -> Unit, onEndDemo: (() -> Unit)? = null, banner: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    // The banner (notification ask) takes at most three quarters of the screen and scrolls inside it ("More below"),
    // so at the largest font size on a small phone the tab bar is never squeezed away.
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) { val cap = maxHeight * 0.75f
    Column(Modifier.fillMaxSize()) {
        if (onEndDemo != null) DemoBanner(onEndDemo)
        if (banner != null) Box(Modifier.background(p.background).statusBarsPadding()) {
            val scroll = androidx.compose.foundation.rememberScrollState()
            com.efmesh.app.ui.ScrollWithMoreBelow(scroll, Modifier.heightIn(max = cap)) { Box(Modifier.verticalScroll(scroll)) { banner() } }
        }
        Box(Modifier.weight(1f)) { content() }
        NavigationBar(containerColor = p.card) {
            for (t in Tab.entries) NavigationBarItem(t == tab, { onTab(t) },
                icon = { Icon(when (t) { Tab.MAP -> Icons.Filled.LocationOn; Tab.CHAT -> Icons.Filled.Email; Tab.SQUAD -> Icons.Filled.Person; Tab.HELP -> Icons.Filled.Info }, contentDescription = null) },
                label = { Text(t.words, fontSize = 14.sp) },
                colors = NavigationBarItemDefaults.colors(selectedIconColor = p.onAccent, indicatorColor = p.accent, selectedTextColor = p.text,
                    unselectedIconColor = p.secondary, unselectedTextColor = p.secondary))
        }
    }
    }
}

@Suppress("unused") private val keepUnused = listOf(Modifier.padding(0.dp).height(0.dp)) + RadioView()

/** Shown on every tab while the demo runs, so made-up people are never mistaken for real ones. */
@Composable
fun DemoBanner(onEnd: () -> Unit) {
    val p = LocalPalette.current
    androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().background(p.accent).statusBarsPadding().padding(start = 16.dp, end = 4.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text("Demo: no radio. The squad and messages are made up.", fontSize = 15.sp, color = p.onAccent, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
        androidx.compose.material3.TextButton(onEnd, Modifier.heightIn(min = 48.dp)) { Text("End demo", fontSize = 15.sp, color = p.onAccent, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) }
    }
}
