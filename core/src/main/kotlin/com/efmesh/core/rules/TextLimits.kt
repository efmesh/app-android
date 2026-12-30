// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.rules

/**
 * Byte limits of the names a radio keeps (spec/PROTOCOL.md "Admin to our own node"): mesh.options allows a 39-byte long
 * name, but 2.8.4 firmware cuts it to 24 bytes, and a short name is at most 4 bytes. Same rule as the iPhone app.
 */
object TextLimits {
    const val LONG_NAME_BYTES = 24
    const val SHORT_NAME_BYTES = 4

    fun bytes(s: String): Int = s.toByteArray(Charsets.UTF_8).size

    /** Cut to at most [max] UTF-8 bytes without splitting a character (or a surrogate pair). */
    fun clip(s: String, max: Int): String {
        if (bytes(s) <= max) return s
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val n = Character.charCount(s.codePointAt(i))
            val next = s.substring(i, i + n)
            if (bytes(out.toString() + next) > max) break
            out.append(next); i += n
        }
        return out.toString()
    }

    /**
     * The short name made from a long name: initials of up to four words (split on spaces, "-" and "_"), else the first
     * letters, clipped to 4 bytes. The case is kept as typed: short names show exactly as the radio has them (Lead decision).
     */
    fun autoShortName(longName: String): String {
        val words = longName.split(' ', '-', '_', '\t').filter { it.isNotEmpty() }
        val raw = if (words.size >= 2) words.take(4).joinToString("") { String(Character.toChars(it.codePointAt(0))) } else longName.trim()
        return clip(raw, SHORT_NAME_BYTES)
    }
}
