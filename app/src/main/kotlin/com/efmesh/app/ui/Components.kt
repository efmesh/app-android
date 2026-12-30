// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.ui

import androidx.compose.foundation.background
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Every step screen: a big title, one sentence, content that scrolls, and the actions at the bottom (one-hand reach). */
/** Screenshot tests only: step screens open scrolled to the end, to show their last section. Never set in the app. */
val LocalScrolledToEnd = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
fun StepScreen(title: String, subtitle: String? = null, actions: @Composable ColumnScope.() -> Unit = {}, liveTitle: Boolean = false,
               announce: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    val scroll = rememberScrollState(if (LocalScrolledToEnd.current) Int.MAX_VALUE else 0)
    // [announce]: a LiveAnnouncer laid over the screen, so it takes no room in the layout.
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(p.background).statusBarsPadding().navigationBarsPadding()) {
        ScrollWithMoreBelow(scroll, Modifier.weight(1f)) {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // liveTitle: the title is a status that changes in place ("Connecting…" -> "Couldn't connect"), so TalkBack says it.
                Text(title, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, color = p.text,
                    modifier = Modifier.semantics { heading(); if (liveTitle) liveRegion = LiveRegionMode.Polite })
                if (subtitle != null) Text(subtitle, fontSize = 19.sp, lineHeight = 26.sp, color = p.secondary,
                    modifier = if (liveTitle) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
                content()
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally, content = actions)
    }
    if (announce != null) LiveAnnouncer(announce)
    }
}

/**
 * A scrolling area with "More below" on its own row under it (UX-2 F42, F06; UX-3 NEW-2): the label never draws over
 * the words. The row's space is kept for it in one layout pass and it shows only while there is more to scroll to,
 * decided from the scroll state the content just measured, so it is right on the first frame. Tapping it scrolls on.
 */
@Composable
fun ScrollWithMoreBelow(scroll: androidx.compose.foundation.ScrollState, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val still = rememberReducedMotion()
    androidx.compose.ui.layout.Layout(
        content = {
            Box { content() }
            Row(Modifier.fillMaxWidth().background(p.background).clickable(onClickLabel = "Scroll down") {
                    scope.launch { val to = scroll.value + scroll.viewportSize * 3 / 4; if (still) scroll.scrollTo(to) else scroll.animateScrollTo(to) } }
                .padding(vertical = 4.dp).semantics { hideFromAccessibility() }, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Text("More below \u2193", fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = p.accent, maxLines = 1)
            }
            // A hairline that separates the label row from the words above it.
            Box(Modifier.fillMaxWidth().height(1.dp).background(p.secondary.copy(alpha = 0.35f)))
        },
        modifier = modifier,
    ) { ms, c ->
        val w = c.maxWidth
        val loose = c.copy(minHeight = 0, minWidth = 0)
        val label = ms[1].measure(loose.copy(maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
        val line = ms[2].measure(loose.copy(maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
        val reserve = label.height + line.height
        val h = if (c.hasBoundedHeight) c.maxHeight else Int.MAX_VALUE
        val body = ms[0].measure(loose.copy(maxHeight = if (c.hasBoundedHeight) (h - reserve).coerceAtLeast(0) else androidx.compose.ui.unit.Constraints.Infinity))
        // Read after measuring: the scroll modifier has just set maxValue for this size.
        val more = scroll.value < scroll.maxValue
        // Bounded: the whole height when there is more (or the parent fixes it), else only what the words need
        // (a capped banner shrinks to its content).
        val total = if (!c.hasBoundedHeight) body.height + reserve else if (more) h else maxOf(c.minHeight, body.height)
        layout(w, total) {
            body.place(0, 0)
            if (more) { line.place(0, total - reserve); label.place(0, total - label.height) }
        }
    }
}

enum class ButtonStyle { PRIMARY, SECONDARY }

/** The one obvious next action: full width, 56 dp tall. */
@Composable
fun BigButton(title: String, icon: ImageVector? = null, style: ButtonStyle = ButtonStyle.PRIMARY, enabled: Boolean = true,
              /** What TalkBack says instead of [title] when the title alone is ambiguous ("Find" -> "Find the meeting point"). */
              description: String? = null, onClick: () -> Unit) {
    val p = LocalPalette.current
    val said = if (description != null) Modifier.semantics { contentDescription = description } else Modifier
    val content: @Composable () -> Unit = {
        if (icon != null) { Icon(icon, contentDescription = null); Spacer(Modifier.width(10.dp)) }
        Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold)
    }
    if (style == ButtonStyle.PRIMARY)
        Button(onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).then(said), shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.onAccent)) { content() }
    else
        // The edge in the accent colour (3:1 and more on both themes, WCAG 1.4.11): Material's default outline is too faint in sun.
        OutlinedButton(onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).then(said), shape = RoundedCornerShape(14.dp),
            border = androidx.compose.foundation.BorderStroke(1.5.dp, if (enabled) p.accent else p.secondary.copy(alpha = 0.38f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = p.accent)) { content() }
}

/** A quieter second choice ("Not now"), still 48 dp. */
@Composable
fun QuietButton(title: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    TextButton(onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = p.accent) }
}

/** A quiet button with a line under it saying what it does ("Try without a radio" / "See the app with a made-up squad..."). */
@Composable
fun QuietButton(title: String, subtitle: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    TextButton(onClick, modifier = Modifier.heightIn(min = 48.dp)) {
        androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = p.accent)
            Text(subtitle, fontSize = 15.sp, color = p.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
fun InfoCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

enum class Kind { GOOD, WARN, BAD, INFO }

/** One line of status: an icon shape per kind (colour is never the only cue) and plain words. */
@Composable
fun StatusLine(kind: Kind, text: String, live: Boolean = false) {
    val p = LocalPalette.current
    val (icon, color, word) = when (kind) {
        Kind.GOOD -> Triple(Icons.Filled.CheckCircle, p.good, "Done")
        Kind.WARN -> Triple(Icons.Filled.Warning, p.warn, "Worth fixing")
        Kind.BAD -> Triple(Icons.Filled.Warning, p.bad, "Problem")
        Kind.INFO -> Triple(Icons.Filled.Info, p.secondary, "Note")
    }
    // live: a result that appears or changes after a tap ("Saved to your radio.", an error), read out by TalkBack.
    // One TalkBack stop that says the kind first ("Problem. Bluetooth is off…"): spelled out, because a merged icon
    // description can take the place of the text.
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "$word. $text"; if (live) liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(26.dp).padding(top = 1.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, fontSize = 18.sp, lineHeight = 24.sp, color = p.text)
    }
}

@Composable
fun SectionTitle(text: String) {
    val p = LocalPalette.current
    Text(text, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.semantics { heading() })
}

/** A big centred picture for a step (decorative: hidden from TalkBack). */
@Composable
fun Hero(icon: ImageVector, tint: androidx.compose.ui.graphics.Color) {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(80.dp))
    }
}

@Suppress("unused") private val keep = Role.Button

/**
 * Says [text] with TalkBack when it changes, for status that has no on-screen line of its own (a message's delivery,
 * how many radios were found). A 1 dp polite live region: Compose leaves out nodes with no size. Null or empty: silent.
 * Lay it over something (a Box), never in a spaced Column, where it would add a gap.
 */
@Composable
fun LiveAnnouncer(text: String?) {
    Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; if (!text.isNullOrEmpty()) contentDescription = text })
}

/**
 * "Setting up your radio…": a whole screen while the radio saves and restarts, so nobody thinks it froze
 * and walks away (UX F10). Same words as the iPhone app.
 */
@Composable
fun SettingUpScreen(title: String = "Setting up your radio…", step: Int = 0) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().background(p.background).statusBarsPadding().navigationBarsPadding().padding(28.dp)
        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        androidx.compose.material3.CircularProgressIndicator(color = p.accent, strokeWidth = 6.dp, modifier = Modifier.size(72.dp))
        Text(title, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, color = p.text, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.semantics { heading() })
        // The steps, so the 10 s restart doesn't look frozen (PARITY-REVIEW S7, the iPhone app's words).
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SETUP_STEPS.forEachIndexed { i, words ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (i < step) "✓" else if (i == step) "•" else "", fontSize = 19.sp, color = if (i <= step) p.accent else p.secondary,
                        modifier = Modifier.width(28.dp))
                    Text(if (i == 1 && step == 1) "Waiting for the radio to restart…" else words, fontSize = 19.sp, lineHeight = 26.sp,
                        fontWeight = if (i == step) FontWeight.SemiBold else FontWeight.Normal, color = if (i <= step) p.text else p.secondary)
                }
            }
        }
        Text("Keep the radio close and the app open.", fontSize = 19.sp, lineHeight = 26.sp, color = p.secondary,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** "Setting up your radio" steps (the iPhone app's): which one is on comes from the link ([setupStep]). */
val SETUP_STEPS = listOf("Sending the settings", "Radio restarting (about 10 seconds)", "Reading the settings back")

/** 0 while the settings go out, 1 while the radio restarts (link lost or reconnecting), 2 while it is read back. */
fun setupStep(link: com.efmesh.core.radio.Link?): Int = when (link) {
    is com.efmesh.core.radio.Link.Lost, is com.efmesh.core.radio.Link.Connecting -> 1
    com.efmesh.core.radio.Link.Downloading -> 2
    else -> 0
}
