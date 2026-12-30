// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.model

import com.efmesh.core.radio.ChatMessage
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.NodeEntry

/** One message notification: a whole conversation (squad chat or one person), newest lines last. */
data class MessageAlert(
    val conversation: Conversation,
    /** Stable per conversation, so a new message updates the same notification instead of adding one. */
    val notificationId: Int,
    val channelId: String,
    val title: String,
    /** (who, what) per message, oldest first, at most [MessageAlerts.MAX_LINES]. */
    val lines: List<Pair<String, String>>,
    /** All new messages in this conversation (may be more than the lines shown). */
    val count: Int,
    /** Opens this conversation when tapped (MainActivity extra). */
    val openKey: String,
    val timeMs: Long,
)

/**
 * What the phone shows for squad messages and direct messages while EF Mesh is in the background, and the words of
 * the connection notification (STORE-READINESS 1.2). Pure, so the words and grouping are tested on the JVM.
 * forest-chat and the radio default chat never notify: everyone at the festival is on them.
 */
object MessageAlerts {
    const val CHANNEL_SQUAD = "squad"
    const val CHANNEL_DIRECT = "direct"
    const val CHANNEL_CONNECTION = "connection"
    /** Every message notification is in one group, with a summary once there are two conversations. */
    const val GROUP = "com.efmesh.app.MESSAGES"
    const val SUMMARY_ID = 2
    const val CONNECTION_ID = 1
    const val MAX_LINES = 5
    const val EXTRA_OPEN = "com.efmesh.app.OPEN_CHAT"

    /** The conversation a message belongs to, if it should notify at all. */
    fun conversationOf(m: ChatMessage, radio: RadioView): Conversation? {
        if (m.mine || radio.demo) return null
        val me = radio.state.myNodeNum
        if (m.isDirect) return if (m.to == me || me == null) Conversation.Direct(m.from) else null
        val sq = radio.squad ?: return null
        return if (m.channel == sq.first) Conversation.OnChannel(m.channel) else null
    }

    fun openKey(c: Conversation): String = when (c) { is Conversation.OnChannel -> "ch:${c.index}"; is Conversation.Direct -> "dm:${c.num}" }
    fun parseOpenKey(k: String?): Conversation? {
        val (kind, v) = k?.split(':', limit = 2)?.takeIf { it.size == 2 } ?: return null
        val n = v.toIntOrNull() ?: return null
        return when (kind) { "ch" -> Conversation.OnChannel(n); "dm" -> Conversation.Direct(n); else -> null }
    }

    /** Squad chats 100+index; one person 1000 + their radio number folded into a positive range. */
    fun notificationId(c: Conversation): Int = when (c) {
        is Conversation.OnChannel -> 100 + c.index
        is Conversation.Direct -> 1000 + ((c.num.toLong() and 0xffffffffL) % 1_000_000L).toInt()
    }

    /**
     * Who a direct message is from, as the notification says it (M8): a radio that isn't in the squad is marked, with its
     * short id, so a stranger who named their radio like a squad friend can't pass as them.
     */
    fun dmSender(num: Int, radio: RadioView, nowMs: Long): String {
        val name = radio.name(num)
        val members = radio.squadMembers(nowMs).map { it.num }.toSet()
        if (num in members) return name
        return "$name (${NodeEntry.idString(num).takeLast(4)}, not in your squad)"
    }

    /** New messages -> one notification per conversation, newest conversation first. */
    fun plan(radio: RadioView, unseen: List<ChatMessage>, nowMs: Long = unseen.maxOfOrNull { it.timeMs } ?: 0L): List<MessageAlert> =
        unseen.mapNotNull { m -> conversationOf(m, radio)?.let { it to m } }.groupBy({ it.first }, { it.second }).map { (c, msgs) ->
            val sorted = msgs.sortedBy { it.timeMs }
            val squadName = (c as? Conversation.OnChannel)?.let { radio.snapshot.channel(it.index)?.settings?.name }
            MessageAlert(
                conversation = c, notificationId = notificationId(c),
                channelId = if (c is Conversation.Direct) CHANNEL_DIRECT else CHANNEL_SQUAD,
                title = if (c is Conversation.Direct) dmSender(c.num, radio, nowMs) else "Squad: ${squadName ?: "your squad"}",
                lines = sorted.takeLast(MAX_LINES).map { (if (c is Conversation.Direct) radio.name(c.num) else radio.name(it.from)) to Meet.shown(it, radio) },
                count = sorted.size, openKey = openKey(c), timeMs = sorted.last().timeMs,
            )
        }.sortedByDescending { it.timeMs }

    /**
     * Direct-message notifications are rate-limited (M8): at most one alert per sender per [perSenderMs] and [perHour]
     * in all; the rest stay in the conversation (they show with the next alert and in the app), they just don't ring.
     */
    class DmLimit(private val perSenderMs: Long = 60_000L, private val perHour: Int = 10) {
        private val lastBySender = HashMap<Int, Long>()
        private val recent = ArrayDeque<Long>()
        fun allow(from: Int, nowMs: Long): Boolean {
            while (recent.isNotEmpty() && nowMs - recent.first() >= 3_600_000L) recent.removeFirst()
            val last = lastBySender[from]
            if (last != null && nowMs - last < perSenderMs) return false
            if (recent.size >= perHour) return false
            lastBySender[from] = nowMs; recent.addLast(nowMs)
            if (lastBySender.size > 512) lastBySender.entries.removeIf { nowMs - it.value >= perSenderMs }
            return true
        }
    }

    /** The group summary's line ("3 new messages from 2 chats"), or null when one conversation needs no summary. */
    fun summary(alerts: List<MessageAlert>): String? {
        if (alerts.size < 2) return null
        val n = alerts.sumOf { it.count }
        return "$n new messages from ${alerts.size} chats"
    }

    /** "3 new messages" under a conversation with more than one. */
    fun countLine(a: MessageAlert): String? = if (a.count > 1) "${a.count} new messages" else null

    /** The connection notification while the service runs: (title, text). */
    fun connectionWords(radioName: String?, link: Link): Pair<String, String> {
        val radio = PlainWords.radioLabel(radioName).replaceFirstChar { it.lowercase() }
        return when (link) {
            is Link.Lost -> "EF Mesh" to "Looking for $radio. Squad messages will show here when it's back."
            is Link.Connecting -> "EF Mesh" to "Connecting to $radio…"
            else -> "EF Mesh" to "Connected to $radio. Squad messages will show here."
        }
    }

    const val DISCONNECT = "Disconnect"

    // The in-app ask for the notification permission (Android 13+), shown the first time someone comes back to
    // EF Mesh after squad or direct messages arrived while it was in the background.
    const val ASK_TITLE = "Get a ping when your squad writes?"
    fun askText(missed: Int): String =
        // One short sentence, so the ask doesn't fill the Chat tab at large text (UX-4 W4-16).
        (if (missed == 1) "1 came in" else "$missed came in") + " while EF Mesh was closed."
    const val ASK_ALLOW = "Turn on notifications"
    const val ASK_NOT_NOW = "Not now"
    const val ASK_FOR_GOOD = "Notifications are off for EF Mesh. Turn them on in Settings, Apps, EF Mesh, Notifications."
    const val ASK_SETTINGS = "Open Settings"
}
