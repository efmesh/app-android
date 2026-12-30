// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.screens

import androidx.compose.foundation.verticalScroll

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.efmesh.core.radio.ChatMessage
import com.efmesh.app.ui.BigButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efmesh.app.model.Conversation
import com.efmesh.app.model.PlainWords
import com.efmesh.app.model.RadioView
import com.efmesh.app.ui.InfoCard
import com.efmesh.app.ui.Kind
import com.efmesh.app.ui.LocalPalette
import com.efmesh.app.ui.StatusLine
import com.efmesh.core.radio.Delivery
import com.efmesh.core.rules.Checker

/** What a demo message says instead of a delivery state (UX-2 N02). */
const val DEMO_NOT_SENT = "Demo: not really sent"

/** Conversations: squad first, forest-chat, everyone nearby, then people. */
@Composable
fun ChatListScreen(radio: RadioView, nowMs: Long, onOpen: (Conversation) -> Unit, onConnect: () -> Unit = {}, top: @Composable () -> Unit = {}) {
    val p = LocalPalette.current
    // Scrolls: with large text or many chats the rows would otherwise be squeezed off the bottom.
    Column(Modifier.fillMaxSize().background(p.background).statusBarsPadding().verticalScroll(androidx.compose.foundation.rememberScrollState())
        .padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        top()
        Text("Messages", fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.semantics { heading() })
        val list = radio.conversations()
        if (!radio.connected) InfoCard {
            StatusLine(Kind.INFO, "Connect your radio to send and get messages.")
            BigButton("Connect my radio", onClick = onConnect)
        }
        else if (list.isEmpty() || radio.squad == null) InfoCard { StatusLine(Kind.INFO, "Set up a squad to start chatting.") }
        // The radio's default chat is not a second "everyone" chat: it waits under "More chats" (UX F32).
        val isDefault = { c: Conversation -> c is Conversation.OnChannel && radio.snapshot.channel(c.index)?.let { Checker.classify(it) } == "primary" }
        val (more, main) = list.partition(isDefault)
        var showMore by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
        val shown = main + if (showMore) more else emptyList()
        for (c in shown) {
            val msgs = radio.messagesIn(c)
            val last = msgs.lastOrNull()
            val title = radio.conversationTitle(c)
            val preview = last?.let { (if (it.mine) "You: " else "${radio.name(it.from)}: ") + com.efmesh.app.model.Meet.shown(it, radio) } ?: "No messages yet"
            val age = last?.let { ". " + PlainWords.ago(it.timeMs, nowMs) }.orEmpty()
            Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(14.dp)).background(p.card).clickable(role = androidx.compose.ui.semantics.Role.Button) { onOpen(c) }
                .semantics(mergeDescendants = true) { contentDescription = "$title. $preview$age" }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = p.text)
                    Text(preview, fontSize = 16.sp, color = p.secondary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                if (last != null) Text(PlainWords.ago(last.timeMs, nowMs), fontSize = 14.sp, color = p.secondary)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = p.secondary)
            }
        }
        if (more.isNotEmpty()) androidx.compose.material3.TextButton({ showMore = !showMore }, Modifier.heightIn(min = 48.dp)) {
            Text(if (showMore) "Fewer chats" else "More chats (${more.size})", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = p.accent)
        }
    }
}

private const val MAX_TEXT = com.efmesh.core.radio.RadioSession.MAX_TEXT_BYTES

/** The counter under the send box: from 150 bytes (50 left; Lead decision, same as iOS), "Too long" past 200. */
fun composerCounter(bytes: Int): String? = when {
    bytes < 150 -> null
    bytes > MAX_TEXT -> "Too long: remove ${bytes - MAX_TEXT}"
    else -> "${MAX_TEXT - bytes} letters left"
}

/** Send works only once the radio is ready (not while it is still being read), with something to send that fits. */
fun canSend(radio: RadioView, draft: String): Boolean =
    (radio.demo || radio.link == com.efmesh.core.radio.Link.Ready) && draft.isNotBlank() && draft.toByteArray().size <= MAX_TEXT

/** The line above the bubbles when Send can't work yet: (is it a problem, words), or null when the radio is ready. */
fun composerNote(radio: RadioView): Pair<Boolean, String>? = when {
    radio.demo || radio.link == com.efmesh.core.radio.Link.Ready -> null
    radio.link == com.efmesh.core.radio.Link.Downloading -> false to "Reading your radio…"
    else -> true to "Radio not connected"
}

/** One conversation: bubbles with delivery words, and a send box. */
@Composable
fun ConversationScreen(radio: RadioView, c: Conversation, nowMs: Long, draft: String, onDraft: (String) -> Unit, onSend: () -> Unit, onBack: () -> Unit,
                       onResend: (ChatMessage) -> Unit = {}, onWhy: (WhyFocus) -> Unit = {}, hello: String? = null, autoFocus: Boolean = false,
                       /** Meeting points this phone marked Done; Find opens the map on the meeting point. */
                       meetDone: Set<String> = emptySet(), onFindMeet: () -> Unit = {}, onMeetDone: (String) -> Unit = {}) {
    val p = LocalPalette.current
    val msgs = radio.messagesIn(c)
    val public = c is Conversation.OnChannel && radio.snapshot.channel(c.index)?.let { Checker.classify(it) in setOf("primary", "forest-chat") } == true
    val state = rememberLazyListState()
    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) state.scrollToItem(msgs.size - 1) }
    val bytes = draft.toByteArray().size
    // Right after first-run setup the person lands here with the keyboard up (Lead decision after UX-2, N17).
    val focus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(autoFocus) { if (autoFocus) runCatching { focus.requestFocus(); keyboard?.show() } }
    Column(Modifier.fillMaxSize().background(p.background).statusBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to messages", tint = p.text) }
            Text(radio.conversationTitle(c), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.semantics { heading() })
        }
        if (public) Text("Everyone nearby can read this chat.", fontSize = 15.sp, color = p.warn, modifier = Modifier.padding(horizontal = 20.dp))
        if (hello != null) Text(hello, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        // Send needs a radio that is ready; nothing is queued, so nothing here promises it (PARITY-REVIEW S30, B36).
        composerNote(radio)?.let { (bad, words) -> Text(words, fontSize = 15.sp, color = if (bad) p.bad else p.secondary, modifier = Modifier.padding(horizontal = 20.dp)) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), state = state, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (msgs.isEmpty() && hello == null) item { Text("No messages yet. Say hi!", fontSize = 18.sp, color = p.secondary, modifier = Modifier.padding(20.dp)) }
            items(msgs, key = { it.packetId.toLong() * 31 + it.timeMs }) { m ->
                val meetState = com.efmesh.app.model.Meet.state(m, radio, nowMs, meetDone)
                val meetPoint = meetState?.let { com.efmesh.app.model.Meet.parse(m.text) }
                if (meetState != null && meetPoint != null) Box(Modifier.fillMaxWidth(), contentAlignment = if (m.mine) Alignment.CenterEnd else Alignment.CenterStart) {
                    val meta = listOfNotNull(PlainWords.ago(m.timeMs, nowMs), if (m.mine) (if (radio.demo) DEMO_NOT_SENT else PlainWords.delivery(m.delivery)) else null)
                        .filter { it.isNotEmpty() }.joinToString(" · ")
                    MeetBubble(m, meetPoint, meetState, radio.name(m.from), meta, onFind = onFindMeet, onDone = { onMeetDone(com.efmesh.app.model.Meet.key(m)) })
                } else
                Box(Modifier.fillMaxWidth(), contentAlignment = if (m.mine) Alignment.CenterEnd else Alignment.CenterStart) {
                    Column(Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(16.dp)).background(if (m.mine) p.accent else p.card).padding(12.dp)
                        .semantics(mergeDescendants = true) {}) {
                        if (!m.mine && !m.isDirect) Text(radio.name(m.from), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = p.secondary)
                        Text(m.text, fontSize = 18.sp, color = if (m.mine) p.onAccent else p.text)
                        val meta = listOfNotNull(PlainWords.ago(m.timeMs, nowMs), if (m.mine) (if (radio.demo) DEMO_NOT_SENT else PlainWords.delivery(m.delivery)) else null)
                            .filter { it.isNotEmpty() }.joinToString(" · ")
                        Text(meta, fontSize = if (m.mine) 15.sp else 14.sp, fontWeight = if (m.mine) FontWeight.SemiBold else FontWeight.Normal, color = if (m.mine) p.onAccent else p.secondary)
                        val quiet = if (m.mine && !radio.demo) PlainWords.quietNote(m.delivery) else null
                        // Quiet, not an error (UX-4 W4-4): small, normal weight, softer, under "sent"; friends nearby may have it.
                        if (quiet != null) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(quiet, fontSize = 14.sp, color = p.onAccent.copy(alpha = 0.85f), modifier = Modifier.weight(1f, fill = false))
                            Spacer(Modifier.width(8.dp))
                            androidx.compose.material3.TextButton({ onWhy(WhyFocus.NOT_REPEATED) }, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Why? Explains why no radio passed it on" },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp)) {
                                Text(PlainWords.WHY_LINK, fontSize = 14.sp, color = p.onAccent, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
                            }
                        }
                        if (m.mine && PlainWords.failed(m.delivery)) {
                            Text(PlainWords.notDelivered(if (radio.demo) null else m.failReason), fontSize = 13.sp, color = p.onAccent)
                            androidx.compose.material3.OutlinedButton({ onResend(m) }, Modifier.heightIn(min = 48.dp),
                                border = androidx.compose.foundation.BorderStroke(1.5.dp, p.onAccent)) { Text("Send again", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = p.onAccent) }
                        }
                    }
                }
            }
        }
        // Sent / delivered / not delivered for my latest message, said by TalkBack when it changes (not on opening the chat).
        val lastMine = msgs.lastOrNull { it.mine }
        val opened = androidx.compose.runtime.remember { lastMine?.let { it.packetId to it.delivery } }
        val said = lastMine?.takeIf { (it.packetId to it.delivery) != opened }?.let {
            "Your message: " + (if (radio.demo) DEMO_NOT_SENT else PlainWords.delivery(it.delivery)) }
        Box(Modifier.fillMaxWidth()) {
        com.efmesh.app.ui.LiveAnnouncer(said)
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(draft, onDraft, placeholder = { Text("Message") }, colors = fieldColors(), maxLines = 4,
                supportingText = composerCounter(bytes)?.let { words -> { Text(words, color = if (bytes > MAX_TEXT) p.bad else p.secondary) } },
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).focusRequester(focus))
            Spacer(Modifier.width(8.dp))
            IconButton(onSend, enabled = canSend(radio, draft),
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(28.dp)).background(p.accent)) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = p.onAccent)
            }
        }
        }
    }
}
