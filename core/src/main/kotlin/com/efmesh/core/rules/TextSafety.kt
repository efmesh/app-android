// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.rules

/**
 * Text that came from someone else's radio (names, squad names, meeting places) is shown without the invisible and
 * direction-changing format characters that let "Kai" and "Ka\u200Bi" look alike or reorder the rest of a line
 * (CODE-REVIEW-ANDROID L2, L3): zero-width space/joiners and marks U+200B-200F, bidi embeddings/overrides U+202A-202E,
 * bidi isolates U+2066-2069, and the BOM U+FEFF.
 */
object TextSafety {
    fun isUnsafeFormat(c: Char): Boolean = c in '\u200B'..'\u200F' || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069' || c == '\uFEFF'
    fun stripFormat(s: String): String = if (s.none(::isUnsafeFormat)) s else s.filterNot(::isUnsafeFormat)
}
