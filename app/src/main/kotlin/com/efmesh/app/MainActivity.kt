// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import com.efmesh.app.model.AppModel
import com.efmesh.app.model.PhoneLocation
import com.efmesh.app.ui.EfTheme
import com.efmesh.app.ui.SunClock
import com.efmesh.app.ui.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * A friend's squad link from the intent, only when it is one (L11): the activity is exported, so any app can send it any
 * intent; only a VIEW of https://meshtastic.org/e/... pre-fills the join field.
 */
internal fun squadLinkOf(intent: Intent?): String? {
    val d = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString ?: return null
    return d.takeIf { isSquadLink(it) }
}

internal fun isSquadLink(s: String): Boolean = s.startsWith("https://meshtastic.org/e/", ignoreCase = true) && s.length <= 2048

class MainActivity : ComponentActivity() {
    private val link = mutableStateOf<String?>(null)
    /** A message notification was tapped: open that conversation. */
    private val openChat = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as EfMeshApplication
        link.value = squadLinkOf(intent)
        openChat.value = intent?.getStringExtra(com.efmesh.app.model.MessageAlerts.EXTRA_OPEN)
        setContent {
            val theme by app.model.theme.collectAsState()
            val night = when (theme) { ThemeMode.DAY -> false; ThemeMode.NIGHT -> true; ThemeMode.AUTO -> SunClock.isNight() }
            EfTheme(night) { EfMeshApp(app.model, app.location, link.value, openChat.value) { openChat.value = null } }
        }
        @Suppress("unused") val keep = lifecycleScope
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        squadLinkOf(intent)?.let { link.value = it }
        intent.getStringExtra(com.efmesh.app.model.MessageAlerts.EXTRA_OPEN)?.let { openChat.value = it }
    }

    override fun onStop() {
        super.onStop()
        val app = application as EfMeshApplication
        if (!app.model.settings.backgroundLocation) app.location.stop()
    }
}

/** One radio session for the whole app, living as long as the process. */
class EfMeshApplication : android.app.Application() {
    lateinit var model: AppModel; private set
    lateinit var location: PhoneLocation; private set
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.EF_MQTT_PASSWORD.isNotEmpty()) com.efmesh.core.rules.EfMqtt.releasePassword = BuildConfig.EF_MQTT_PASSWORD
        model = AppModel(this, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), uplinkAvailable = BuildConfig.UPLINK_AVAILABLE)
        location = PhoneLocation(this)
        // Keep the radio link with the screen off, and show squad and direct messages that arrive meanwhile.
        model.onSessionStarted = { com.efmesh.app.background.RadioService.start(this) }
        com.efmesh.app.background.MessageNotifier(this, model).start()
    }
}
