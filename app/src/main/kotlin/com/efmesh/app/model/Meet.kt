// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.model

import com.efmesh.core.radio.ChatMessage
import java.math.BigDecimal
import java.math.RoundingMode

/** A meeting point: where, and optionally the place's name and a short note ("at 9"). */
data class MeetPoint(val lat: Double, val lon: Double, val place: String? = null, val note: String? = null)

/** The squad's current meeting point: the point, the message it came in, and the key "Done" remembers. */
data class ActiveMeet(val point: MeetPoint, val message: ChatMessage, val fromName: String) {
    val key: String get() = Meet.key(message)
    val words: String get() = Meet.words(point)
}

/** What became of a meet message in the chat: the active one, or why it isn't on the map any more. */
enum class MeetState { ACTIVE, REPLACED, EXPIRED, DONE }

/**
 * "Meet here" (efmesh-app spec/PROTOCOL.md, addendum "Meet here"): a meeting point sent as an ordinary squad
 * text, so the official app shows "📍 Meet at Sherwood Court (at 9) efm:43.52775,-86.36333". Pure, so the
 * grammar, the channel rule and expiry are tested on the JVM and match the iPhone app byte for byte.
 */
object Meet {
    const val PIN = "\uD83D\uDCCD" // U+1F4CD ROUND PUSHPIN
    const val TAG = "efm:"
    const val MAX_NAME_BYTES = 48
    const val MAX_NOTE_BYTES = 32
    /** The longest a meet text can be: 4 + " Meet at " + 48 + " (" + 32 + ")" + " efm:" + 9 + "," + 10. */
    const val MAX_BYTES = 121
    const val EXPIRES_MS = 6 * 3600_000L
    /** A long-press or "Meet here" takes the name of a place this close, if the name is unique on the map. */
    const val NAME_WITHIN_M = 75.0

    private const val WORD = "[^\\u0000-\\u0020()\\u007F-\\u009F]+"
    private const val PART = "$WORD(?: $WORD)*"
    private val GRAMMAR = Regex("^$PIN Meet (?:here|at ($PART))(?: \\(($PART)\\))? efm:(-?(?:0|[1-9][0-9]?)\\.[0-9]{5}),(-?(?:0|[1-9][0-9]{0,2})\\.[0-9]{5})$")

    /** The text to send. Name and note are cleaned and cut to fit; coordinates get exactly 5 decimals. */
    fun format(p: MeetPoint): String {
        require(p.lat.isFinite() && p.lon.isFinite()) { "not a place on the map" }
        val name = clean(p.place, MAX_NAME_BYTES); val note = clean(p.note, MAX_NOTE_BYTES)
        return buildString {
            append(PIN).append(" Meet ").append(if (name == null) "here" else "at $name")
            if (note != null) append(" (").append(note).append(')')
            append(' ').append(TAG).append(coord(p.lat.coerceIn(-90.0, 90.0))).append(',').append(coord(wrapLon(p.lon)))
        }
    }

    /** The meeting point in [text], or null when it isn't exactly a meet text (then it's an ordinary message). */
    fun parse(text: String): MeetPoint? {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        val m = GRAMMAR.matchEntire(text) ?: return null
        val name = m.groupValues[1].ifEmpty { null }; val note = m.groupValues[2].ifEmpty { null }
        if (name != null && (bytes(name) > MAX_NAME_BYTES || TAG in name.lowercase())) return null
        if (note != null && (bytes(note) > MAX_NOTE_BYTES || TAG in note.lowercase())) return null
        val lat = m.groupValues[3].toDouble(); val lon = m.groupValues[4].toDouble()
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return MeetPoint(lat, lon, name, note)
    }

    /** What people read: "Meet at Sherwood Court (at 9)" or "Meet here". */
    fun words(p: MeetPoint): String {
        // Received text: no invisible or direction-changing characters (L3); an emptied part reads as missing.
        val place = p.place?.let(SafeText::name)?.trim()?.ifEmpty { null }; val note = p.note?.let(SafeText::name)?.trim()?.ifEmpty { null }
        return (if (place == null) "Meet here" else "Meet at $place") + (note?.let { " ($it)" } ?: "")
    }

    /** A message's text as the app shows it (chat list, notification): a meet text without the pin and tag. */
    fun display(text: String): String = parse(text)?.let(::words) ?: text

    /** A message's words wherever it is listed: meet words on the squad channel, the text as sent anywhere else. */
    fun shown(m: ChatMessage, radio: RadioView): String = if (fromSquad(m, radio)) display(m.text) else m.text

    /** The confirm sheet's question: "Send to Glowworms: Meet at Sherwood Court?" ("this spot" without a name). */
    fun question(squad: String, place: String?): String = "Send to $squad: Meet at ${clean(place, MAX_NAME_BYTES) ?: "this spot"}?"

    /** Only broadcasts on the squad channel count: never forest-chat, the default chat, other channels or DMs. */
    fun fromSquad(m: ChatMessage, radio: RadioView): Boolean {
        val sq = radio.squad ?: return false
        return !m.isDirect && m.channel == sq.first
    }

    fun key(m: ChatMessage): String = "${m.from}:${m.packetId}:${m.timeMs}"

    /** The newest meet text on the squad channel, unless it expired or this phone marked it done. */
    fun active(radio: RadioView, nowMs: Long, done: Set<String> = emptySet()): ActiveMeet? {
        val newest = radio.messages.filter { fromSquad(it, radio) }.mapNotNull { m -> parse(m.text)?.let { it to m } }
            .maxByOrNull { it.second.timeMs } ?: return null
        val (p, m) = newest
        if (nowMs - m.timeMs >= EXPIRES_MS || key(m) in done) return null
        return ActiveMeet(p, m, if (m.mine) "You" else radio.name(m.from))
    }

    /** For a meet bubble: is this the one on the map, or why not. Null when [m] isn't a squad meet text. */
    fun state(m: ChatMessage, radio: RadioView, nowMs: Long, done: Set<String>): MeetState? {
        if (!fromSquad(m, radio) || parse(m.text) == null) return null
        val newest = radio.messages.filter { fromSquad(it, radio) && parse(it.text) != null }.maxByOrNull { it.timeMs }
        return when {
            newest != null && key(newest) != key(m) -> MeetState.REPLACED
            nowMs - m.timeMs >= EXPIRES_MS -> MeetState.EXPIRED
            key(m) in done -> MeetState.DONE
            else -> MeetState.ACTIVE
        }
    }

    /** The line under a meet bubble that is no longer on the map. */
    fun stateWords(s: MeetState): String? = when (s) {
        MeetState.ACTIVE -> null
        MeetState.REPLACED -> "Replaced by a newer meeting point."
        MeetState.EXPIRED -> "Over: more than 6 hours ago."
        MeetState.DONE -> "Done. Not on your map any more."
    }

    /** The name a long-pressed spot gets: the nearest place within 75 m whose name appears once on the map. */
    fun nearestName(places: List<Place>, lat: Double, lon: Double): String? {
        val counts = places.groupingBy { it.name }.eachCount()
        return places.filter { counts[it.name] == 1 }.map { it to com.efmesh.app.screens.distanceAndBearing(lat to lon, it.lat to it.lon).first }
            .filter { it.second <= NAME_WITHIN_M }.minByOrNull { it.second }?.first?.name
    }

    /**
     * What may go in a name or note: "X (Y)" becomes "X, Y", other brackets and control characters go, "efm:" goes,
     * spaces fold into one, and the result is cut at a character boundary to [maxBytes]. Empty -> null.
     */
    fun clean(s: String?, maxBytes: Int): String? {
        if (s == null) return null
        var t = s.replace(" (", ", ").replace("(", "").replace(")", "")
        t = t.filter { c -> !(c.code in 0..0x1F || c.code in 0x7F..0x9F) || c == '\t' || c == '\n' }
        t = SafeText.name(t)
        t = Regex("(?i)efm:").replace(t, "")
        t = t.replace(Regex("\\s+"), " ").trim().trimEnd(',').trim()
        while (bytes(t) > maxBytes) t = t.dropLastCodePoint()
        t = t.trim().trimEnd(',').trim()
        return t.ifEmpty { null }
    }

    private fun String.dropLastCodePoint(): String = if (isEmpty()) this else substring(0, offsetByCodePoints(length, -1))
    private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8).size
    private fun wrapLon(lon: Double): Double = if (lon in -180.0..180.0) lon else ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
    private fun coord(v: Double): String {
        val s = BigDecimal(v).setScale(5, RoundingMode.HALF_UP).toPlainString()
        return if (s == "-0.00000") "0.00000" else s
    }
}
