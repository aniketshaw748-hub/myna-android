// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Corrections.finalTokens: the dictation as the box shows it after the user's fixes (taught to the suggestions). */
class CorrectionsFinalTest {
    private val e = Corrections.EDGE

    @Test fun unchanged() {
        assertEquals(listOf("I'm", "on", "my", "way", "."),
            Corrections.finalTokens("I'm on my way.", "${e}I'm on my way.$e", e, e))
    }

    @Test fun withAFix() {
        assertEquals(listOf("Meet", "at", "Notion", "today"),
            Corrections.finalTokens("Meet at motion today", "${e}Meet at Notion today$e", e, e))
    }

    @Test fun firstAndLastWordsFixed() {
        assertEquals(listOf("Ping", "the", "Figma"),
            Corrections.finalTokens("Bing the sigma", "${e}Hi. Ping the Figma$e", "${e}Hi. ", e))
    }

    @Test fun textTypedAfterItIsLeftOut() {
        assertEquals(listOf("see", "you", "soon"),
            Corrections.finalTokens("see you soon", "${e}see you soon and bye$e", e, e))
    }

    @Test fun goneMeansNothing() {
        assertNull(Corrections.finalTokens("see you soon at the station", "$e$e", e, e))
        assertNull(Corrections.finalTokens("see you soon at the station", "${e}completely different words here$e", e, e))
    }
}
