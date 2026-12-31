// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.NightMode
import com.efmesh.app.model.Conversation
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
import com.efmesh.app.screens.MapInputs
import com.efmesh.app.screens.MapPeople
import com.efmesh.app.screens.MapTab
import com.efmesh.app.screens.NameScreen
import com.efmesh.app.screens.LicenceScreen
import com.efmesh.app.screens.PrivacyScreen
import com.efmesh.app.screens.UplinkRow
import com.efmesh.app.screens.PermissionsScreen
import com.efmesh.app.screens.RadioPill
import com.efmesh.app.screens.RadioSheet
import com.efmesh.app.screens.ScanScreen
import com.efmesh.app.screens.SquadChoiceScreen
import com.efmesh.app.screens.SquadTab
import com.efmesh.app.screens.StartSquadScreen
import com.efmesh.app.screens.TipsScreen
import com.efmesh.app.screens.WelcomeScreen
import com.efmesh.app.screens.WhyCantITalkScreen
import com.efmesh.app.screens.Permission
import com.efmesh.app.screens.PhoneSide
import com.efmesh.app.ui.EfTheme
import com.efmesh.app.ui.ThemeMode
import com.efmesh.ble.BluetoothStatus
import com.efmesh.ble.FoundRadio
import com.efmesh.core.radio.Link
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Every screen, day and night, small and large phone, rendered on the JVM (Paparazzi, no emulator).
 * Record with `./gradlew :app:recordPaparazziDebug`; PNGs land in app/src/test/snapshots and are copied to screenshots/.
 */
@RunWith(Parameterized::class)
class ScreenshotTest(private val variant: String, private val night: Boolean, device: DeviceConfig) {
    companion object {
        private val SMALL = DeviceConfig.NEXUS_5  // 360 x 640 dp
        private val LARGE = DeviceConfig.PIXEL_6_PRO // 412 x 892 dp
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun params() = listOf(
            arrayOf("small-day", false, SMALL), arrayOf("small-night", true, SMALL),
            arrayOf("large-day", false, LARGE), arrayOf("large-night", true, LARGE),
            // Large text (Android font size 150% and 200%): nothing may be cut off or hidden (UX F41).
            arrayOf("small-day-text150", false, SMALL.copy(fontScale = 1.5f)), arrayOf("large-day-text200", false, LARGE.copy(fontScale = 2.0f)),
        )
        val R = Samples.readyRadio
        val N = Samples.NOW
        // The real package's places and shapes; the style is left out so the flat stand-in draws (no GPU here).
        val map = MapInputs.of(Samples.mapPackage, false).copy(styleJson = null)
        val tripolee = Samples.mapPackage.places.first { it.name == "Tripolee" }
        val approx = Samples.mapPackage.places.first { it.approximate }
        val people = MapPeople(43.5208 to -86.3668, R.squadMembers(N), N)
        /** A made-up crowd round the 2026 stages: one of each level, the rest too few to tell. */
        private val crowd = BusyTest.busyCrowd(Samples.mapPackage.busy!!, mapOf("2026-tripolee" to 30, "2026-ranch-arena" to 12, "2026-good-life-stage" to 60,
            "2026-sherwood-court" to 6, "2026-silent-disco" to 3), N)
        val busyLevels: () -> com.efmesh.app.model.BusyView = { com.efmesh.app.model.BusyView.of(map.busy, crowd + R.state.nodes.values, true, N) }
    }

    // Every shot is also an accessibility check (A11yAudit): labels, 48 dp targets, a heading, no cut-off text.
    private val a11y = A11yAudit.Collector()
    @get:Rule val paparazzi = Paparazzi(deviceConfig = device.copy(nightMode = if (night) NightMode.NIGHT else NightMode.NOTNIGHT),
        theme = "android:Theme.Material.Light.NoActionBar", showSystemUi = false, maxPercentDifference = 0.1, renderExtensions = setOf(a11y))

    private fun shot(name: String, content: @Composable () -> Unit) {
        a11y.last = null
        paparazzi.snapshot(name) { CompositionLocalProvider(LocalInspectionMode provides true) { EfTheme(night) { content() } } }
        val report = checkNotNull(a11y.last) { "$name: no semantics collected" }
        val bad = A11yAudit.problems(report)
        if (bad.isNotEmpty()) throw AssertionError("$name [$variant] accessibility:\n  " + bad.distinct().joinToString("\n  "))
    }
    @Composable private fun ScrolledToEnd(content: @Composable () -> Unit) =
        CompositionLocalProvider(com.efmesh.app.ui.LocalScrolledToEnd provides true) { content() }
    private fun tabs(tab: Tab, content: @Composable () -> Unit) = shot("main-${tab.name.lowercase()}") { MainTabs(tab, {}) { content() } }

    @Test fun s01_welcome() = shot("01-welcome") { WelcomeScreen({}, {}) }
    @Test fun s02_permissions() = shot("02-permissions") { PermissionsScreen {} }
    @Test fun s04_scanEmpty() = shot("04-scan-looking") { ScanScreen(emptyList(), BluetoothStatus.ON, false, {}, {}) }
    @Test fun s05_scanFound() = shot("05-scan-found") {
        ScanScreen(listOf(FoundRadio("Alex's radio", "00:00:00:00:77:31", -48, null), FoundRadio("Meshtastic 9f2a", "00:00:00:00:9f:2a", -52, null),
            FoundRadio("T-Echo 51c0", "00:00:00:00:51:c0", -81, null)), BluetoothStatus.ON, false, {}, {})
    }
    @Test fun s05b_confirmRadio() = shot("05b-is-this-your-radio") {
        ScanScreen(emptyList(), BluetoothStatus.ON, false, {}, {}, initialAsk = FoundRadio("Alex's radio", "00:00:00:00:77:31", -48, null))
    }
    @Test fun s05c_noScreen() = shot("05c-scan-no-screen") {
        ScanScreen(listOf(FoundRadio("Meshtastic 9f2a", "00:00:00:00:9f:2a", -42, null), FoundRadio("T-Echo 51c0", "00:00:00:00:51:c0", -81, null)),
            BluetoothStatus.ON, false, {}, {}, initialNoScreen = true)
    }
    @Test fun s06_connecting() = shot("06-connecting") { ConnectingScreen("Keep your radio close.", null, {}, "Meshtastic 9f2a") }
    @Test fun s07_connectFailed() = shot("07-connect-failed") { ConnectingScreen("Trying again…", "GATT error 133", {}, "Meshtastic 9f2a", onRetry = {}) }
    @Test fun s08_efCheckLoading() = shot("08-ef-check-reading") { EfCheckScreen(Samples.loading, true, {}, {}, {}) }
    @Test fun s09_efCheckNeeds() = shot("09-ef-check-needs-changes") { EfCheckScreen(Samples.freshRadio, true, {}, {}, {}, onScanCode = {}) }
    @Test fun s10_efCheckReady() = shot("10-ef-check-ready") { EfCheckScreen(R, true, {}, {}, {}) }
    @Test fun s11_changes() = shot("11-what-will-change") { ChangesScreen(Samples.freshRadio.plan(Samples.squad, true), true, false, null, onApply = {}, onCancel = {}) }
    @Test fun s11b_joinSquad() = shot("11b-join-squad-confirm") {
        ChangesScreen(Samples.freshRadio.plan(Samples.squad, true), true, false, null, onApply = {}, joining = Samples.squad.name, onCancel = {})
    }
    @Test fun s12_changesWorking() = shot("12-setting-up") { ChangesScreen(Samples.freshRadio.plan(null, true), true, true, null, onApply = {}, onCancel = {}) }
    @Test fun s12b_nameSavingWithSetup() = shot("12b-setting-up-with-name") { NameScreen("Sunny Owl", "SO", {}, {}, true, {}, {}, withSetup = true) }
    @Test fun s13_squadChoice() = shot("13-squad-choice") { SquadChoiceScreen(null, {}, {}, {}) }
    @Test fun s14_startSquad() = shot("14-start-squad") { StartSquadScreen("Glowworms", {}, {}, {}) }
    @Test fun s15_joinSquad() = shot("15-join-squad") { JoinSquadScreen("", {}, null, true, {}, {}, {}, {}) }
    @Test fun s16_joinNoCamera() = shot("16-join-squad-no-camera") { JoinSquadScreen("https://meshtastic.org/e/#Cg0SAQEaBkdsb3cxMg", {}, null, false, {}, {}, {}, {}) }
    @Test fun s17_inviteFull() = shot("17-invite-full") { InviteScreen(Samples.squad, true, {}, {}, {}) }
    @Test fun s18_inviteSquadOnly() = shot("18-invite-squad-only") { InviteScreen(Samples.squad, false, {}, {}, {}) }
    @Test fun s19_name() = shot("19-name") { NameScreen("Alex", "ALEX", {}, {}, false, {}, {}) }
    // Radio fine: a green dot in the search bar; the full pill only when something is wrong (UX-4 W4-3).
    @Test fun s20_map() = tabs(Tab.MAP) { MapTab(map, people.copy(accuracyM = 40.0), emptySet(), {}, {}, pill = { com.efmesh.app.screens.RadioPill(R) {} },
        radioDot = com.efmesh.app.screens.RadioDot("Connected to your radio (9f2a)") {}, busyOf = busyLevels) }
    @Test fun s35b_mapRadioLost() = shot("35b-map-radio-out-of-reach") {
        val lost = R.copy(link = Link.Lost("out of reach", 2, 4000))
        MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, pill = { com.efmesh.app.screens.RadioPill(lost) {} }) }
    }
    @Test fun s21_mapLayers() = shot("21-map-layers") { MainTabs(Tab.MAP, {}) { MapTab(map, people, setOf("camping", "squad"), {}, {}, initialLayersOpen = true) } }
    @Test fun s22_mapSearch() = shot("22-map-search") { MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, initialQuery = "water") } }
    @Test fun s23_mapPlace() = shot("23-map-place-card") { MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, initialSelected = tripolee) } }
    @Test fun s23c_mapNearestWater() = shot("23c-map-nearest-water") {
        MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, initialSelected = com.efmesh.app.model.nearestPlace(map.places, setOf("water"), people.you!!), heading = 300.0) }
    }
    @Test fun s23d_mapNearestNoLocation() = shot("23d-map-nearest-no-location") {
        MainTabs(Tab.MAP, {}) { MapTab(map, people.copy(you = null), emptySet(), {}, {}, locationAllowed = false, initialNoFix = true) }
    }
    @Test fun s23f_mapNearestDeniedForGood() = shot("23f-map-nearest-location-denied") {
        MainTabs(Tab.MAP, {}) { MapTab(map, people.copy(you = null), emptySet(), {}, {}, locationAllowed = false, initialNoFix = true, locationDeniedForGood = true) }
    }
    @Test fun s22b_mapSearchRepeats() = shot("22b-map-search-repeats") { MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, initialQuery = "restr") } }
    @Test fun s23e_mapFriendCard() = shot("23e-map-friend-card") {
        MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, initialFriend = people.squad.first { it.latitude != null }, heading = 45.0) }
    }
    // "How busy are the stages?" (efmesh-app spec/BUSY.md): levels worked out on the phone from the radios it hears.
    @Test fun s44_mapBusy() = shot("44-map-busy") { MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, busyOf = busyLevels, initialBusyOpen = true) } }
    @Test fun s44b_mapBusyNothingHeard() = shot("44b-map-busy-nothing-heard") {
        MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, busyOf = { com.efmesh.app.model.BusyView.of(map.busy, emptyList(), true, N) }, initialBusyOpen = true) }
    }
    @Test fun s44c_mapBusyNotConnected() = shot("44c-map-busy-not-connected") {
        MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, busyOf = { com.efmesh.app.model.BusyView.of(map.busy, emptyList(), false, N) }, initialBusyOpen = true) }
    }
    // 2027 until its venue map is out: the 2026 stage areas, with the caveat on the card.
    @Test fun s44e_mapBusyCarried() = shot("44e-map-busy-2026-layout") {
        val y27 = map.busy!!.copy(year = 2027, stagesFrom = 2026)
        MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, busyOf = { com.efmesh.app.model.BusyView.of(y27, crowd + R.state.nodes.values, true, N) }, initialBusyOpen = true) }
    }
    @Test fun s44d_mapStageBusy() = shot("44d-map-stage-busy") { MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, busyOf = busyLevels, initialSelected = tripolee) } }
    @Test fun s23b_mapPlaceApprox() = shot("23b-map-place-approximate") { MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, initialSelected = approx) } }
    @Test fun s36_demoMap() = shot("36-demo-map") {
        val d = com.efmesh.app.model.Demo.radio(N - 60_000)
        MainTabs(Tab.MAP, {}, onEndDemo = {}) { MapTab(map.copy(demo = true), MapPeople(com.efmesh.app.model.Demo.YOU, d.squadMembers(N), N,
            meet = com.efmesh.app.model.Meet.active(d, N)), emptySet(), {}, {}) }
    }
    @Test fun s37_demoChat() = shot("37-demo-chat") {
        val d = com.efmesh.app.model.Demo.radio(N - 60_000)
        MainTabs(Tab.CHAT, {}, onEndDemo = {}) { ChatListScreen(d, N, {}) { RadioPill(d) {} } }
    }
    @Test fun s37b_demoConversation() = shot("37b-demo-conversation") {
        val d = com.efmesh.app.model.Demo.radio(N - 60_000, listOf(com.efmesh.core.radio.ChatMessage(1000, com.efmesh.app.model.Demo.ME, -1, com.efmesh.app.model.Demo.squadIndex,
            "Be there in 5", N - 30_000, mine = true)))
        Column { com.efmesh.app.DemoBanner {}; ConversationScreen(d, Conversation.OnChannel(com.efmesh.app.model.Demo.squadIndex), N, "", {}, {}, {}) }
    }
    @Test fun s38_licence() = shot("38-source-code-and-licence") {
        LicenceScreen(java.io.File("../LICENSE").let { if (it.isFile) it.readText() else "GNU GENERAL PUBLIC LICENSE\nVersion 3, 29 June 2007" }.take(1500), "", {}) {}
    }
    // Lead decision after UX-4: the squad's three choices and one sharing switch; the rest is in Advanced.
    @Test fun s39_privacy() = shot("39-who-can-see-where-i-am") {
        PrivacyScreen(R, true, false, "Saved to your radio.", { _, _ -> }, {}, savedIn = com.efmesh.app.screens.PrivacyPart.SQUAD) {}
    }
    @Test fun s39b_privacyDisconnected() = shot("39b-who-can-see-radio-away") {
        PrivacyScreen(R.copy(link = Link.Lost("out of reach", 2, 4000)), true, false, null, { _, _ -> }, {}, onConnect = {}) {}
    }
    @Test fun s39c_privacyNoRadio() = shot("39c-who-can-see-no-radio") { PrivacyScreen(Samples.none, true, false, null, { _, _ -> }, {}, onConnect = {}) {} }
    @Test fun s39e_privacySharingOff() = shot("39e-who-can-see-sharing-off") { PrivacyScreen(R, false, false, null, { _, _ -> }, {}) {} }
    // Advanced > Sharing: forest-chat on its own and the phone's pass-on switch (moved from Who can see where I am).
    @Composable private fun advanced(radio: com.efmesh.app.model.RadioView, sharing: Boolean, uplink: UplinkRow, on: Boolean) =
        AdvancedScreen(radio, ThemeMode.AUTO, {}, sharing, {}, on, {}, false, {}, "© OpenStreetMap contributors (ODbL).", false, {}, {}, {}, {}, {},
            uplinkStatus = if (uplink == UplinkRow.SHOWN) (if (on && sharing) "connected" else "off (your setting)") else null, uplink = uplink) {
            com.efmesh.app.screens.ForestChoice(radio, sharing, false, null, null) { _, _ -> }
        }
    @Test fun s33b_advancedPhoneSharingOn() = shot("33b-advanced-phone-sharing-on") { advanced(R, true, UplinkRow.SHOWN, true) }
    @Test fun s33c_advancedPhoneSharingOff() = shot("33c-advanced-phone-sharing-off") { advanced(R, true, UplinkRow.SHOWN, false) }
    @Test fun s33d_advancedRadioWifi() = shot("33d-advanced-radio-on-wifi") { advanced(Samples.wifiRadio, true, UplinkRow.RADIO_WIFI, true) }
    @Test fun s33e_advancedSharingOff() = shot("33e-advanced-sharing-off") { advanced(R, false, UplinkRow.SHOWN, true) }
    // First run: empty field, keyboard down, "Use Sunny Owl" as the main button and "Keep my radio's name" (UX-3 NEW-1, UX-4 T1).
    @Test fun s19b_nameWithSetup() = shot("19b-name-first-run") { NameScreen("", "", {}, {}, false, {}, {}, withSetup = true, suggestion = "Sunny Owl") }
    @Test fun s24_chatList() = tabs(Tab.CHAT) { ChatListScreen(R, N, {}) { RadioPill(R) {} } }
    @Test fun s25_chatEmpty() = shot("25-chat-not-connected") { MainTabs(Tab.CHAT, {}) { ChatListScreen(Samples.none, N, {}) { RadioPill(Samples.none) {} } } }
    @Test fun s26_thread() = shot("26-conversation") { ConversationScreen(R, Conversation.OnChannel(Samples.squadIndex), N, "", {}, {}, {}) }
    /** W9-BCAST + UX-4: heard by another radio, sent with the quiet "no radio nearby repeated this" + Why?, not sent (with the reason), sent, sending…. */
    @Test fun s26e_broadcastStates() = shot("26e-squad-text-states") { ConversationScreen(Samples.broadcastStatesRadio, Conversation.OnChannel(Samples.squadIndex), N, "", {}, {}, {}) }
    // Opened from the bubble's "Why?": its own card first (UX-4 W4-1).
    /** The newest texts: "sent" and "sending…" (W9-SENT) on screen (26e's list starts at the top; Paparazzi doesn't scroll). */
    @Test fun s26f_sending() = shot("26f-squad-text-sending") {
        val r = Samples.broadcastStatesRadio; ConversationScreen(r.copy(messages = r.messages.takeLast(3)), Conversation.OnChannel(Samples.squadIndex), N, "", {}, {}, {})
    }
    @Test fun s30i_whyNotRepeated() = shot("30i-why-nobody-repeated") {
        WhyCantITalkScreen(Samples.broadcastStatesRadio, true, N, onBack = {}, focus = com.efmesh.app.screens.WhyFocus.NOT_REPEATED)
    }
    @Test fun s30j_whyFineOpen() = shot("30j-why-everything-fine-open") { WhyCantITalkScreen(Samples.squadLocationOffRadio, true, N, onBack = {}, initialFineOpen = true) }
    @Test fun s26b_firstSquadChat() = shot("26b-first-squad-chat") {
        ConversationScreen(R.copy(messages = emptyList()), Conversation.OnChannel(Samples.squadIndex), N, "", {}, {}, {}, hello = "You're in Glowworms. Say hi", autoFocus = true)
    }
    @Test fun s19c_nameSuggested() = shot("19c-name-suggested") {
        val n = com.efmesh.app.screens.suggestName("Meshtastic 9f2a", Samples.ME)
        // After tapping "Use Sunny Owl": the chip goes, the short name shows.
        NameScreen(n, com.efmesh.app.screens.autoShortName(n), {}, {}, false, {}, {}, withSetup = true, suggestion = n)
    }
    @Test fun s27_squadTab() = tabs(Tab.SQUAD) { SquadTab(R, N, {}, {}, {}, {}, {}, {}) }
    @Test fun s28_squadTabNone() = shot("28-squad-tab-no-squad") { MainTabs(Tab.SQUAD, {}) { SquadTab(Samples.freshRadio, N, {}, {}, {}, {}, {}, {}) } }
    @Test fun s29_help() = tabs(Tab.HELP) { HelpTab(R, true, {}, {}, {}, {}, {}, {}) }
    @Test fun s30_why() = shot("30-why-cant-i-talk") { WhyCantITalkScreen(R, true, N, onBack = {}) }
    @Test fun s31_whyDisconnected() = shot("31-why-not-connected") { WhyCantITalkScreen(Samples.none, true, N, onBack = {}) }
    // "Why can't I talk?" answers (TROUBLESHOOT-AUDIT P2-P5): phone side, settings, range vs squad, can't see me.
    private fun why(name: String, r: com.efmesh.app.model.RadioView, phone: PhoneSide = PhoneSide(), checking: Boolean = false) =
        shot(name) { WhyCantITalkScreen(r, true, N, onBack = {}, phone = phone, checking = checking) }
    @Test fun s31b_whyBluetoothOff() = why("31b-why-bluetooth-off", Samples.none, PhoneSide(bluetooth = BluetoothStatus.OFF))
    @Test fun s31c_whyPermission() = why("31c-why-bluetooth-not-allowed", Samples.none, PhoneSide(bluetoothPermission = Permission.ASK))
    @Test fun s31d_whyPermissionForGood() = why("31d-why-bluetooth-refused-for-good", Samples.none, PhoneSide(bluetoothPermission = Permission.DENIED_FOR_GOOD))
    @Test fun s31e_whyPairing() = why("31e-why-stale-pairing", Samples.pairingRadio)
    @Test fun s31f_whyLost() = why("31f-why-radio-lost", Samples.lostRadio)
    @Test fun s31g_whyNotShowing() = why("31g-why-radio-not-showing-up", Samples.none, PhoneSide(radioNotFound = true))
    @Test fun s31h_whyLooking() = why("31h-why-looking-for-radio", Samples.none, checking = true)
    @Test fun s30b_whySettings() = why("30b-why-settings-and-firmware", Samples.wrongSettingsRadio)
    @Test fun s30c_whyOutOfRange() = why("30c-why-out-of-range", Samples.outOfRangeRadio)
    @Test fun s30d_whyWrongSquad() = why("30d-why-different-squad", Samples.wrongSquadRadio)
    @Test fun s30e_whySampleSquad() = why("30e-why-sample-squad", Samples.sampleSquadRadio)
    @Test fun s30f_whyLocationElsewhere() = why("30f-why-location-goes-elsewhere", Samples.positionElsewhereRadio)
    @Test fun s30g_whySquadLocationOff() = why("30g-why-squad-location-off", Samples.squadLocationOffRadio)
    @Test fun s30h_whyNoGpsNoLocation() = why("30h-why-no-gps-no-phone-location", Samples.readyRadio.copy(messages = emptyList()), PhoneSide(location = Permission.ASK))
    // The notification ask, in context: back in the app after messages came in while it was in the background.
    @Test fun s40_notificationAsk() = shot("40-notification-ask") {
        MainTabs(Tab.CHAT, {}, banner = { com.efmesh.app.screens.NotificationAskCard(3, forGood = false, onAllow = {}, onNotNow = {}) }) { ChatListScreen(R, N, {}) { RadioPill(R) {} } }
    }
    @Test fun s40b_notificationAskSettings() = shot("40b-notification-ask-settings") {
        MainTabs(Tab.CHAT, {}, banner = { com.efmesh.app.screens.NotificationAskCard(1, forGood = true, onAllow = {}, onNotNow = {}) }) { ChatListScreen(R, N, {}) { RadioPill(R) {} } }
    }
    // Meet here: confirm sheet (named place with a note; "this spot" with the radio away), Meet here on a place card and
    // on your own dot, the pin, its Find card, and the chat bubbles (the current one with Find/Done, an older one replaced).
    private val meet = com.efmesh.app.model.Meet.active(Samples.meetRadio, N)!!
    private val ranch = Samples.mapPackage.places.first { it.name == "Ranch Arena" }
    private fun meetMap(name: String, people: MapPeople = ScreenshotTest.people.copy(meet = meet), ask: com.efmesh.app.screens.MeetAsk? = null, note: String = "",
                        canSend: Boolean = true, selected: com.efmesh.app.model.Place? = null, open: Boolean = false, you: Boolean = false, heading: Double? = null) = shot(name) {
        MainTabs(Tab.MAP, {}) { MapTab(map, people, emptySet(), {}, {}, initialSelected = selected, heading = heading, squadName = Samples.squad.name, canSendMeet = canSend,
            initialMeetAsk = ask, initialMeetNote = note, initialMeetOpen = open, initialYouOpen = you) }
    }
    @Test fun s41_meetConfirm() = meetMap("41-meet-confirm-place", ScreenshotTest.people, com.efmesh.app.screens.MeetAsk(ranch.lat, ranch.lon, ranch.name), "at 9")
    @Test fun s41b_meetConfirmThisSpot() = meetMap("41b-meet-confirm-this-spot-radio-away", ScreenshotTest.people,
        com.efmesh.app.screens.MeetAsk(43.5226, -86.3702, null), canSend = false)
    @Test fun s41c_placeCardMeetHere() = meetMap("41c-meet-here-on-place-card", ScreenshotTest.people, selected = ranch)
    @Test fun s41d_youCardMeetHere() = meetMap("41d-meet-here-on-your-dot", ScreenshotTest.people.copy(accuracyM = 25.0), you = true)
    @Test fun s42_meetPin() = meetMap("42-meet-pin-on-map")
    @Test fun s42b_meetFind() = meetMap("42b-meet-find", open = true, heading = 300.0)
    @Test fun s43_meetChat() = shot("43-meet-chat-bubbles") {
        ConversationScreen(Samples.meetRadio, Conversation.OnChannel(Samples.squadIndex), N, "", {}, {}, {})
    }
    @Test fun s32_tips() = shot("32-tips") { TipsScreen {} }
    @Test fun s33_advanced() = shot("33-advanced") {
        AdvancedScreen(R, ThemeMode.AUTO, {}, true, {}, true, {}, false, {}, "© OpenStreetMap contributors (ODbL). Fonts: Noto Sans (SIL OFL 1.1).", false, {}, {}, {}, {}, {}, uplinkStatus = "connected")
    }
    @Test fun s34_radioSheet() = shot("34-radio-sheet") { RadioSheet(R, true, {}, {}, {}) }
    @Test fun s35_radioLost() = shot("35-radio-pill-lost") { MainTabs(Tab.HELP, {}) { HelpTab(R.copy(link = Link.Lost("out of reach", 2, 4000)), true, {}, {}, {}, {}, {}, {}) } }
}
