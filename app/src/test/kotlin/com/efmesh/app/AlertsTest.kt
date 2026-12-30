// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.Conversation
import com.efmesh.app.model.MessageAlerts
import com.efmesh.core.radio.ChatMessage
import com.efmesh.core.radio.Link
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Message notifications and the connection notification: content, grouping, what never notifies. */
class AlertsTest {
    private val r = Samples.readyRadio
    private val N = Samples.NOW
    private val sq = Samples.squadIndex
    private fun msg(id: Int, from: Int, text: String, ch: Int = sq, to: Int = -1, t: Long = N - 60_000L * (10 - id), mine: Boolean = false) =
        ChatMessage(id, from, to, ch, text, t, mine = mine)

    @Test fun squadMessagesAreOneNotificationWithSenders() {
        val a = MessageAlerts.plan(r, listOf(msg(1, 0x22, "At Tripolee"), msg(2, 0x33, "Grabbing water"))).single()
        assertEquals("Squad: Glowworms", a.title)
        assertEquals(listOf("Alex" to "At Tripolee", "Robin" to "Grabbing water"), a.lines)
        assertEquals(MessageAlerts.CHANNEL_SQUAD, a.channelId); assertEquals(2, a.count); assertEquals("2 new messages", MessageAlerts.countLine(a))
        assertEquals(Conversation.OnChannel(sq), MessageAlerts.parseOpenKey(a.openKey))
    }

    @Test fun directMessageIsItsOwnNotificationTitledWithTheName() {
        val a = MessageAlerts.plan(r, listOf(msg(1, 0x44, "Where are you?", ch = 0, to = Samples.ME))).single()
        assertEquals("Kai", a.title); assertEquals(MessageAlerts.CHANNEL_DIRECT, a.channelId)
        assertEquals(Conversation.Direct(0x44), a.conversation); assertNull(MessageAlerts.countLine(a))
    }

    @Test fun forestChatDefaultChatMineAndDemoNeverNotify() {
        val forest = Samples.forestIndex
        val none = listOf(msg(1, 0x50, "anyone have tape?", ch = forest), msg(2, 0x51, "hello", ch = 0), msg(3, Samples.ME, "On my way", mine = true),
            msg(4, 0x22, "dm to someone else", ch = 0, to = 0x33))
        assertTrue(MessageAlerts.plan(r, none).isEmpty())
        assertTrue(MessageAlerts.plan(r.copy(demo = true), listOf(msg(5, 0x22, "hi"))).isEmpty())
    }

    @Test fun groupedNewestFirstWithASummary() {
        val alerts = MessageAlerts.plan(r, listOf(msg(1, 0x22, "squad 1"), msg(2, 0x44, "dm", ch = 0, to = Samples.ME), msg(3, 0x33, "squad 2")))
        assertEquals(listOf("Squad: Glowworms", "Kai"), alerts.map { it.title }) // squad's newest message is newer
        assertEquals("3 new messages from 2 chats", MessageAlerts.summary(alerts))
        assertNull(MessageAlerts.summary(alerts.take(1)))
        assertEquals(alerts.map { it.notificationId }.toSet().size, 2)
        assertFalse(alerts.any { it.notificationId == MessageAlerts.SUMMARY_ID || it.notificationId == MessageAlerts.CONNECTION_ID })
    }

    @Test fun longConversationsShowTheLastFiveLines() {
        val a = MessageAlerts.plan(r, (1..8).map { msg(it, 0x22, "m$it") }).single()
        assertEquals(8, a.count); assertEquals(listOf("m4", "m5", "m6", "m7", "m8"), a.lines.map { it.second })
    }

    @Test fun idsAreStablePerConversation() {
        assertEquals(MessageAlerts.notificationId(Conversation.Direct(-5)), MessageAlerts.notificationId(Conversation.Direct(-5)))
        assertTrue(MessageAlerts.notificationId(Conversation.Direct(-5)) >= 1000) // negative radio numbers fold into range
        assertEquals(100 + sq, MessageAlerts.notificationId(Conversation.OnChannel(sq)))
        assertEquals(Conversation.Direct(0x44), MessageAlerts.parseOpenKey(MessageAlerts.openKey(Conversation.Direct(0x44))))
        assertNull(MessageAlerts.parseOpenKey("nonsense")); assertNull(MessageAlerts.parseOpenKey(null))
    }

    @Test fun connectionNotificationWords() {
        assertEquals("Connected to your radio (9f2a). Squad messages will show here.", MessageAlerts.connectionWords("Meshtastic 9f2a", Link.Ready).second)
        assertEquals("Looking for your radio (9f2a). Squad messages will show here when it's back.",
            MessageAlerts.connectionWords("Meshtastic 9f2a", Link.Lost("x", 1, 1000)).second)
        assertEquals("Connected to your radio. Squad messages will show here.", MessageAlerts.connectionWords(null, Link.Ready).second)
        assertEquals("Disconnect", MessageAlerts.DISCONNECT)
    }

    @Test fun askWords() {
        assertEquals("1 came in while EF Mesh was closed.", MessageAlerts.askText(1))
        assertEquals("3 came in while EF Mesh was closed.", MessageAlerts.askText(3))
    }

    /** STORE-READINESS 1.2: one connectedDevice service, its two permissions, notifications; never background location. */
    @Test fun manifestDeclaresTheForegroundServiceRight() {
        val m = java.io.File("src/main/AndroidManifest.xml").readText()
        assertTrue(m.contains("android.permission.FOREGROUND_SERVICE\""))
        assertTrue(m.contains("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE"))
        assertTrue(m.contains("android.permission.POST_NOTIFICATIONS"))
        assertTrue(Regex("""<service\s+android:name="\.background\.RadioService"\s+android:exported="false"\s+android:foregroundServiceType="connectedDevice"\s*/>""").containsMatchIn(m))
        assertFalse(m.contains("ACCESS_BACKGROUND_LOCATION")); assertFalse(m.contains("FOREGROUND_SERVICE_LOCATION"))
    }
}
