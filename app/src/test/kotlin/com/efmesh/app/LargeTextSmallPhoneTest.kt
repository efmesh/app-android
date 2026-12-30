// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.efmesh.app.model.Tab
import com.efmesh.app.screens.ChatListScreen
import com.efmesh.app.screens.NotificationAskCard
import com.efmesh.app.screens.Permission
import com.efmesh.app.screens.PhoneSide
import com.efmesh.app.screens.RadioPill
import com.efmesh.app.screens.WhyCantITalkScreen
import com.efmesh.app.ui.EfTheme
import com.efmesh.ble.BluetoothStatus
import org.junit.Rule
import org.junit.Test

/**
 * The worst case for the W5 screens (Why can't I talk, the notification ask): the small phone (360 x 640 dp) at
 * Android's largest font size, 200%. Every shot also runs the A11yAudit checks (nothing cut off, 48 dp targets).
 * ScreenshotTest covers 200% only on the large phone.
 */
class LargeTextSmallPhoneTest {
    private val a11y = A11yAudit.Collector()
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.NEXUS_5.copy(fontScale = 2.0f), theme = "android:Theme.Material.Light.NoActionBar",
        showSystemUi = false, maxPercentDifference = 0.1, renderExtensions = setOf(a11y))

    private fun shot(name: String, content: @Composable () -> Unit) {
        a11y.last = null
        paparazzi.snapshot(name) { CompositionLocalProvider(LocalInspectionMode provides true) { EfTheme(false) { content() } } }
        val bad = A11yAudit.problems(checkNotNull(a11y.last))
        if (bad.isNotEmpty()) throw AssertionError("$name [small-day-text200] accessibility:\n  " + bad.distinct().joinToString("\n  "))
    }
    private fun why(name: String, r: com.efmesh.app.model.RadioView, phone: PhoneSide = PhoneSide(), checking: Boolean = false) =
        shot(name) { WhyCantITalkScreen(r, true, Samples.NOW, onBack = {}, phone = phone, checking = checking) }

    @Test fun w30_why() = why("30-why-cant-i-talk", Samples.readyRadio)
    @Test fun w31_whyNotConnected() = why("31-why-not-connected", Samples.none)
    @Test fun w31b_bluetoothOff() = why("31b-why-bluetooth-off", Samples.none, PhoneSide(bluetooth = BluetoothStatus.OFF))
    @Test fun w31c_permission() = why("31c-why-bluetooth-not-allowed", Samples.none, PhoneSide(bluetoothPermission = Permission.ASK))
    @Test fun w31d_permissionForGood() = why("31d-why-bluetooth-refused-for-good", Samples.none, PhoneSide(bluetoothPermission = Permission.DENIED_FOR_GOOD))
    @Test fun w31e_pairing() = why("31e-why-stale-pairing", Samples.pairingRadio)
    @Test fun w31f_lost() = why("31f-why-radio-lost", Samples.lostRadio)
    @Test fun w31g_notShowing() = why("31g-why-radio-not-showing-up", Samples.none, PhoneSide(radioNotFound = true))
    @Test fun w31h_looking() = why("31h-why-looking-for-radio", Samples.none, checking = true)
    @Test fun w30b_settings() = why("30b-why-settings-and-firmware", Samples.wrongSettingsRadio)
    @Test fun w30c_outOfRange() = why("30c-why-out-of-range", Samples.outOfRangeRadio)
    @Test fun w30d_wrongSquad() = why("30d-why-different-squad", Samples.wrongSquadRadio)
    @Test fun w30e_sampleSquad() = why("30e-why-sample-squad", Samples.sampleSquadRadio)
    @Test fun w30f_locationElsewhere() = why("30f-why-location-goes-elsewhere", Samples.positionElsewhereRadio)
    @Test fun w30g_squadLocationOff() = why("30g-why-squad-location-off", Samples.squadLocationOffRadio)
    @Test fun w30h_noGps() = why("30h-why-no-gps-no-phone-location", Samples.readyRadio.copy(messages = emptyList()), PhoneSide(location = Permission.ASK))
    @Test fun w40_notificationAsk() = shot("40-notification-ask") {
        MainTabs(Tab.CHAT, {}, banner = { NotificationAskCard(3, forGood = false, onAllow = {}, onNotNow = {}) }) { ChatListScreen(Samples.readyRadio, Samples.NOW, {}) { RadioPill(Samples.readyRadio) {} } }
    }
    @Test fun w40b_notificationAskSettings() = shot("40b-notification-ask-settings") {
        MainTabs(Tab.CHAT, {}, banner = { NotificationAskCard(1, forGood = true, onAllow = {}, onNotNow = {}) }) { ChatListScreen(Samples.readyRadio, Samples.NOW, {}) { RadioPill(Samples.readyRadio) {} } }
    }
}
