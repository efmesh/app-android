// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.background

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.efmesh.app.MainActivity
import com.efmesh.app.R
import com.efmesh.app.model.AppModel
import com.efmesh.app.model.MessageAlert
import com.efmesh.app.model.MessageAlerts
import com.efmesh.core.radio.ChatMessage
import kotlinx.coroutines.launch

/**
 * Local notifications for squad messages and direct messages that arrive while EF Mesh is in the background (the
 * radio service keeps the link). Nothing is posted while the app is on screen; coming back clears them. Without
 * the notification permission (Android 13+) it counts what it couldn't show, for the in-app ask.
 */
class MessageNotifier(private val app: Application, private val model: AppModel) {
    private var started = 0
    val inFront: Boolean get() = started > 0
    private val seen = HashSet<Triple<Int, Int, Long>>()
    private val unseen = mutableListOf<ChatMessage>()
    private var primed = false
    private val dmLimit = MessageAlerts.DmLimit()

    fun start() {
        createChannels(app)
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { started++; if (started == 1) clear() }
            override fun onActivityStopped(a: Activity) { started = maxOf(0, started - 1) }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        model.scope.launch {
            model.radio.collect { r ->
                val fresh = r.messages.filter { seen.add(Triple(it.from, it.packetId, it.timeMs)) }
                if (!primed) { primed = true; return@collect } // what was there before we started listening
                val alerting = fresh.filter { MessageAlerts.conversationOf(it, r) != null }
                if (alerting.isEmpty() || inFront) return@collect
                if (!allowed()) { model.missedAlerts.value += alerting.size; return@collect }
                unseen += alerting
                // Squad messages always ring; direct messages only within the rate limit (the rest wait for the next alert).
                val now = System.currentTimeMillis()
                val ring = alerting.filter { !it.isDirect || dmLimit.allow(it.from, now) }
                if (ring.isEmpty()) return@collect
                post(MessageAlerts.plan(r, unseen, now))
            }
        }
    }

    private fun allowed(): Boolean = NotificationManagerCompat.from(app).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    private fun clear() {
        if (unseen.isEmpty()) return
        val nm = NotificationManagerCompat.from(app)
        for (a in MessageAlerts.plan(model.radio.value, unseen)) nm.cancel(a.notificationId)
        nm.cancel(MessageAlerts.SUMMARY_ID)
        unseen.clear()
    }

    @android.annotation.SuppressLint("MissingPermission") // allowed() checked just before
    private fun post(alerts: List<MessageAlert>) {
        val nm = NotificationManagerCompat.from(app)
        val me = Person.Builder().setName("You").build()
        for (a in alerts) {
            val style = NotificationCompat.MessagingStyle(me).setConversationTitle(if (a.conversation is com.efmesh.app.model.Conversation.OnChannel) a.title else null)
                .setGroupConversation(a.conversation is com.efmesh.app.model.Conversation.OnChannel)
            for ((who, text) in a.lines) style.addMessage(text, a.timeMs, Person.Builder().setName(who).build())
            val n = NotificationCompat.Builder(app, a.channelId).setSmallIcon(R.drawable.ic_stat_efmesh)
                .setContentTitle(a.title).setContentText(a.lines.last().let { (who, text) -> if (a.conversation is com.efmesh.app.model.Conversation.Direct) text else "$who: $text" })
                .setSubText(MessageAlerts.countLine(a)).setStyle(style).setWhen(a.timeMs).setShowWhen(true)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE).setGroup(MessageAlerts.GROUP).setAutoCancel(true).setOnlyAlertOnce(false)
                .setContentIntent(openIntent(app, a.openKey, a.notificationId)).build()
            runCatching { nm.notify(a.notificationId, n) }
        }
        MessageAlerts.summary(alerts)?.let { line ->
            val s = NotificationCompat.Builder(app, MessageAlerts.CHANNEL_SQUAD).setSmallIcon(R.drawable.ic_stat_efmesh).setContentTitle("EF Mesh").setContentText(line)
                .setGroup(MessageAlerts.GROUP).setGroupSummary(true).setAutoCancel(true).setContentIntent(openIntent(app, null, MessageAlerts.SUMMARY_ID)).build()
            runCatching { nm.notify(MessageAlerts.SUMMARY_ID, s) }
        }
    }

    companion object {
        fun openIntent(ctx: Context, openKey: String?, requestCode: Int): PendingIntent = PendingIntent.getActivity(ctx, requestCode,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).apply { if (openKey != null) putExtra(MessageAlerts.EXTRA_OPEN, openKey) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        fun createChannels(ctx: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(NotificationChannel(MessageAlerts.CHANNEL_SQUAD, "Squad messages", NotificationManager.IMPORTANCE_DEFAULT))
            nm.createNotificationChannel(NotificationChannel(MessageAlerts.CHANNEL_DIRECT, "Direct messages", NotificationManager.IMPORTANCE_HIGH))
            nm.createNotificationChannel(NotificationChannel(MessageAlerts.CHANNEL_CONNECTION, "Connected to your radio", NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) })
        }
    }
}
