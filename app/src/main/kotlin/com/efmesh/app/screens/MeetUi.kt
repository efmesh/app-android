// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efmesh.app.model.ActiveMeet
import com.efmesh.app.model.Meet
import com.efmesh.app.model.MeetPoint
import com.efmesh.app.model.MeetState
import com.efmesh.app.model.PlainWords
import com.efmesh.app.ui.BigButton
import com.efmesh.app.ui.ButtonStyle
import com.efmesh.app.ui.LocalPalette
import com.efmesh.app.ui.Palette
import com.efmesh.core.radio.ChatMessage
import org.json.JSONArray
import org.json.JSONObject

/** A meeting point waiting for the person's yes: where, and the place name it would go out with (null = "this spot"). */
data class MeetAsk(val lat: Double, val lon: Double, val place: String?)

/** The pin: dark on the day map, light on the night map, so it stands apart from the coloured squad dots and blue you. */
fun meetPinColors(night: Boolean): Pair<Color, Color> = if (night) Color(0xFFF2EDE0) to Color(0xFF0A0D0D) else Color(0xFF1A1A1A) to Color.White

/** The pin's label on the map: "Meet: Sherwood Court" or "Meet here". */
fun meetLabel(p: MeetPoint) = p.place?.let { "Meet: $it" } ?: "Meet here"

/** The pins to draw with their labels: the squad's meeting point, and the one waiting on the confirm sheet ("…?"). */
fun meetPins(people: MapPeople): List<Pair<MeetPoint, String>> = listOfNotNull(
    people.meet?.takeIf { people.pendingMeet == null }?.let { it.point to meetLabel(it.point) },
    people.pendingMeet?.let { it to meetLabel(it) + "?" })

/** GeoJSON for the app's own "meet" source. */
fun meetGeoJson(pins: List<Pair<MeetPoint, String>>): String {
    val fs = JSONArray()
    for ((pt, text) in pins) fs.put(JSONObject().put("type", "Feature")
        .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(pt.lon).put(pt.lat)))
        .put("properties", JSONObject().put("label", text)))
    return JSONObject().put("type", "FeatureCollection").put("features", fs).toString()
}

/** A teardrop pin with its tip at [tip], [h] tall. Shared by the screenshot map, the cards and the MapLibre icon. */
fun pinPath(tip: Offset, h: Float): Path {
    val r = h * 0.36f; val cy = tip.y - h + r
    return Path().apply {
        moveTo(tip.x, tip.y)
        cubicTo(tip.x - r * 0.35f, tip.y - h * 0.3f, tip.x - r, cy + r * 0.6f, tip.x - r, cy)
        arcTo(androidx.compose.ui.geometry.Rect(tip.x - r, cy - r, tip.x + r, cy + r), 180f, 180f, false)
        cubicTo(tip.x + r, cy + r * 0.6f, tip.x + r * 0.35f, tip.y - h * 0.3f, tip.x, tip.y)
        close()
    }
}

fun DrawScope.drawMeetPin(tip: Offset, h: Float, night: Boolean) {
    val (fill, edge) = meetPinColors(night)
    val path = pinPath(tip, h)
    drawPath(path, fill); drawPath(path, edge, style = Stroke(h * 0.06f))
    val r = h * 0.36f
    drawCircle(edge, radius = r * 0.42f, center = Offset(tip.x, tip.y - h + r))
}

/** The same pin as a bitmap for MapLibre (style image "efm-meet-pin"). */
fun meetPinBitmap(density: Float, night: Boolean): android.graphics.Bitmap {
    val w = (34 * density).toInt(); val h = (46 * density).toInt()
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    val (fill, edge) = meetPinColors(night)
    val ph = h - 3 * density; val tipX = w / 2f; val tipY = h - 1.5f * density; val r = ph * 0.36f; val cy = tipY - ph + r
    val path = android.graphics.Path().apply {
        moveTo(tipX, tipY)
        cubicTo(tipX - r * 0.35f, tipY - ph * 0.3f, tipX - r, cy + r * 0.6f, tipX - r, cy)
        arcTo(tipX - r, cy - r, tipX + r, cy + r, 180f, 180f, false)
        cubicTo(tipX + r, cy + r * 0.6f, tipX + r * 0.35f, tipY - ph * 0.3f, tipX, tipY)
        close()
    }
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    paint.color = fill.toArgbInt(); c.drawPath(path, paint)
    paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = ph * 0.06f; paint.color = edge.toArgbInt(); c.drawPath(path, paint)
    paint.style = android.graphics.Paint.Style.FILL; c.drawCircle(tipX, cy, r * 0.42f, paint)
    return bmp
}

private fun Color.toArgbInt() = android.graphics.Color.argb((alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())

/** The pin as a small picture in cards and chat bubbles (decorative: the words say it). */
@Composable
fun PinGlyph(size: Int = 32) {
    val night = LocalPalette.current.night
    Canvas(Modifier.size(width = (size * 0.75f).dp, height = size.dp)) { drawMeetPin(Offset(this.size.width / 2, this.size.height - 1.dp.toPx()), this.size.height - 2.dp.toPx(), night) }
}

/**
 * "Send to Glowworms: Meet at Sherwood Court?" with an optional short note ("at 9") and one button. Nothing goes out
 * until Send; the text then waits its turn in the radio's 2 s text queue like any message.
 */
@Composable
fun MeetSheet(squad: String, ask: MeetAsk, note: String, onNote: (String) -> Unit, canSend: Boolean, onSend: () -> Unit, onClose: () -> Unit) {
    val p = LocalPalette.current
    val bytes = note.trim().toByteArray().size
    val tooLong = bytes > Meet.MAX_NOTE_BYTES
    Column(Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(p.background).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PinGlyph(); Spacer(Modifier.width(12.dp))
            Text(Meet.question(squad, ask.place), fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, color = p.text,
                modifier = Modifier.weight(1f).semantics { heading() })
            IconButton(onClose, Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = "Close, don't send", tint = p.text) }
        }
        OutlinedTextField(note, onNote, singleLine = true, colors = fieldColors(), modifier = Modifier.fillMaxWidth(),
            label = { Text("When (optional)", fontSize = 16.sp) }, placeholder = { Text("at 9", fontSize = 18.sp) },
            supportingText = if (bytes > Meet.MAX_NOTE_BYTES - 8) ({
                Text(if (tooLong) "Too long: remove ${bytes - Meet.MAX_NOTE_BYTES}" else "${Meet.MAX_NOTE_BYTES - bytes} letters left", color = if (tooLong) p.bad else p.secondary)
            }) else null)
        if (!canSend) Text("Connect your radio to send.", fontSize = 16.sp, color = p.secondary)
        BigButton("Send", enabled = canSend && !tooLong, description = "Send the meeting point to $squad", onClick = onSend)
    }
}

/** Distance and the arrow to the meeting point, who set it and when; Done hides it on this phone. */
/** What "Done" was: it hides the meeting point on this phone; X only closes the card (UX-4 W4-10). */
const val MEET_HIDE = "Hide this meeting point"

@Composable
fun MeetCard(meet: ActiveMeet, you: Pair<Double, Double>?, nowMs: Long, heading: Double?, onDone: () -> Unit, onClose: () -> Unit) {
    val p = LocalPalette.current
    val db = you?.let { distanceAndBearing(it, meet.point.lat to meet.point.lon) }
    val from = "From ${meet.fromName}, ${PlainWords.ago(meet.message.timeMs, nowMs)}"
    val way = db?.let { wayWords(it.first, it.second, heading) } ?: "Turn on location to see how far."
    Column(Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(p.background).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "Meeting point. ${meet.words}. $from. ${way.replace(" · ", ", ")}" },
                verticalAlignment = Alignment.CenterVertically) {
                PinGlyph(); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(meet.words, fontSize = 21.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, color = p.text)
                    Text(from, fontSize = 15.sp, color = p.secondary)
                    Text(way, fontSize = 17.sp, color = if (db != null) p.text else p.secondary)
                }
                if (db != null) WayArrow(db.second, heading)
            }
            IconButton(onClose, Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = "Close", tint = p.text) }
        }
        BigButton(MEET_HIDE, style = ButtonStyle.SECONDARY, description = "$MEET_HIDE. Only on your phone", onClick = onDone)
    }
}

/** Your own dot, tapped: where you are and "Meet here" for the squad. */
@Composable
fun YouCard(accuracyM: Double?, onMeet: (() -> Unit)?, onClose: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(p.background).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                Box(Modifier.size(20.dp).clip(androidx.compose.foundation.shape.CircleShape).background(p.you))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text("You are here", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = p.text)
                if (accuracyM != null && accuracyM > ACCURACY_MIN_M) Text(accuracyCaption(accuracyM), fontSize = 16.sp, color = p.secondary)
            }
            IconButton(onClose, Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = "Close", tint = p.text) }
        }
        if (onMeet != null) BigButton("Meet here", style = ButtonStyle.SECONDARY, description = "Meet here: send your squad where you are", onClick = onMeet)
    }
}

/**
 * A meet text in the squad chat: the pin and the words in a bubble with an accent edge, Find and Done while it is
 * the one on the map, or one line saying why it isn't any more.
 */
@Composable
fun MeetBubble(m: ChatMessage, point: MeetPoint, state: MeetState, sender: String?, meta: String, onFind: () -> Unit, onDone: () -> Unit) {
    val p: Palette = LocalPalette.current
    val words = Meet.words(point)
    Column(Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(16.dp)).background(p.card).border(if (state == MeetState.ACTIVE) BorderStroke(2.dp, p.accent) else BorderStroke(1.dp, p.secondary), RoundedCornerShape(16.dp))
        .padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(Modifier.semantics(mergeDescendants = true) {
            contentDescription = listOfNotNull(if (m.mine) "You" else sender, "Meeting point. $words", Meet.stateWords(state), meta.ifEmpty { null }).joinToString(". ")
        }) {
            if (sender != null && !m.mine) Text(sender, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = p.secondary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                PinGlyph(26); Spacer(Modifier.width(8.dp))
                Text(words, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = p.text)
            }
            Meet.stateWords(state)?.let { Text(it, fontSize = 15.sp, color = p.secondary) }
            Text(meta, fontSize = 14.sp, color = p.secondary)
        }
        if (state == MeetState.ACTIVE) {
            val find: @Composable () -> Unit = { BigButton("Find", description = "Find the meeting point on the map", onClick = onFind) }
            val done: @Composable () -> Unit = { BigButton(MEET_HIDE, style = ButtonStyle.SECONDARY, description = "$MEET_HIDE. Only on your phone", onClick = onDone) }
            if (LocalDensity.current.fontScale >= 1.3f) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { find(); done() }
            else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Box(Modifier.weight(1f)) { find() }; Box(Modifier.weight(1f)) { done() } }
        }
    }
}
