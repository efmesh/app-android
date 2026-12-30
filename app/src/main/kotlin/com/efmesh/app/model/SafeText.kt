// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.model

import com.efmesh.core.rules.SquadLink
import com.efmesh.core.rules.SquadRules
import com.efmesh.core.rules.TextSafety

/**
 * Text from other people's radios and links, made safe to show and to write to our radio (CODE-REVIEW-ANDROID L2, L3).
 * The ported setup rules stay as they are; this is the app's layer on top.
 */
object SafeText {
    /** A name as shown anywhere in the app: no zero-width or bidi format characters. */
    fun name(s: String): String = TextSafety.stripFormat(s)

    /**
     * A friend's link, read by the ported rules, then each squad name cleaned of format characters and checked against
     * the radio's limits ([SquadRules.checkName]: 11 bytes, not a public name). A squad that fails, or whose name hides
     * format characters, is left out with why.
     */
    fun squadsFromLink(text: String?): SquadLink {
        val r = SquadRules.squadsFromLink(text)
        if (!r.ok) return r
        // Refused, never cleaned: "Owls" + a zero-width space looks like "Owls" but is another squad (PARITY-REVIEW B28,
        // same rule as the iPhone app). Hidden characters, a name the radio can't take, or a public chat's name: left out.
        val kept = r.squads.filter { s -> name(s.name) == s.name && s.name.trim() == s.name && SquadRules.checkName(s.name).ok }
        if (kept.isEmpty()) return SquadLink(false, emptyList(), r.add,
            listOf("That squad's name won't work on a radio (too long, hidden characters, or a public channel's name). Ask your friend to make the squad again with a plain name."))
        return SquadLink(true, kept, r.add, r.errors)
    }
}
