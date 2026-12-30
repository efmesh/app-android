// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.background

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.efmesh.app.EfMeshApplication
import com.efmesh.app.MainActivity
import com.efmesh.app.R
import com.efmesh.app.model.MessageAlerts
import com.efmesh.core.radio.Link
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the Bluetooth link to the radio while the screen is off (STORE-READINESS 1.2): a `connectedDevice`
 * foreground service, started only when the person taps a radio to connect (the app is on screen then), running
 * while a radio session exists (connected, or trying to get the radio back), and stopped by Disconnect, in the app
 * or on its notification. It holds no radio code itself: the app's one RadioSession keeps running in this process.
 */
class RadioService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val model = (application as EfMeshApplication).model
        if (intent?.action == ACTION_DISCONNECT) { model.disconnect(); stop(); return START_NOT_STICKY }
        val started = runCatching {
            ServiceCompat.startForeground(this, MessageAlerts.CONNECTION_ID, notification(model.radio.value.radioName, model.radio.value.link),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        }.isSuccess
        // Refused (no Bluetooth permission yet, or started from the background): the app works as before, in front only.
        if (!started) { stop(); return START_NOT_STICKY }
        if (!watching) { watching = true; scope.launch {
            model.radio.map { it.radioName to it.link }.distinctUntilChanged().collect { (name, link) ->
                if (link == Link.Idle || link == Link.Closed || model.demo.value) { stop(); return@collect }
                runCatching { NotificationManagerCompat.from(this@RadioService).notify(MessageAlerts.CONNECTION_ID, notification(name, link)) }
            }
        } }
        // Not restarted by the system after it kills the process: the person reconnects from the app (no background start).
        return START_NOT_STICKY
    }

    private fun stop() { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf() }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun notification(radioName: String?, link: Link): Notification {
        val (title, text) = MessageAlerts.connectionWords(radioName, link)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val disconnect = PendingIntent.getService(this, 1, Intent(this, RadioService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, MessageAlerts.CHANNEL_CONNECTION)
            .setSmallIcon(R.drawable.ic_stat_efmesh).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true).setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE).setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, MessageAlerts.DISCONNECT, disconnect)
            .build()
    }

    companion object {
        const val ACTION_DISCONNECT = "com.efmesh.app.DISCONNECT"

        /** Call from a user action while the app is on screen (connecting to a radio). */
        fun start(context: Context) {
            // Android 14 refuses a connectedDevice service without the Bluetooth permission (and a service that never
            // reaches startForeground crashes the app), so without it the app simply works while on screen.
            if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_CONNECT) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, RadioService::class.java)) }
        }
    }
}
