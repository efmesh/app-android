// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.SafeText
import com.efmesh.core.rules.Squad
import com.efmesh.core.rules.SquadRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PARITY-REVIEW B28: a squad name from a link that hides characters or breaks the radio's rules is refused, never cleaned. */
class SquadLinkNameTest {
    private val key = SquadRules.generateKey()
    private val refused = "That squad's name won't work on a radio (too long, hidden characters, or a public channel's name). Ask your friend to make the squad again with a plain name."

    @Test fun hiddenCharactersAreRefused() {
        for (bad in listOf("Owls\u200B", "\u202EslwO", "Ow\u2066ls", "\uFEFFOwls")) {
            val r = SafeText.squadsFromLink(SquadRules.buildEfSetupUrl(Squad(bad, key)))
            assertFalse(bad, r.ok); assertEquals(listOf(refused), r.errors)
        }
    }

    @Test fun overTheLimitOrPublicNamesAreRefused() {
        for (bad in listOf("A very long squad name", "forest-chat")) assertFalse(bad, SafeText.squadsFromLink(SquadRules.buildEfSetupUrl(Squad(bad, key))).ok)
    }

    @Test fun aPlainNameIsKeptAsIs() {
        val r = SafeText.squadsFromLink(SquadRules.buildEfSetupUrl(Squad("Owls", key)))
        assertTrue(r.ok); assertEquals("Owls", r.squads.single().name)
    }
}
