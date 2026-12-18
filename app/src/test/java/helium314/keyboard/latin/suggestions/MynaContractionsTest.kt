// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MynaContractionsTest {
    @Test fun `a word of another enabled language is fixed only in an English context`() {
        assertTrue(MynaContractions.applies(setOf("en"), null)) // "im" with English only
        assertTrue(MynaContractions.applies(setOf("en", "hi"), "hi")) // "dont" is in the Hinglish list, not Hindi
        assertTrue(!MynaContractions.applies(setOf("de"), "de")) // German "im" while writing German
        assertTrue(!MynaContractions.applies(setOf("de"), null))
        assertTrue(MynaContractions.applies(setOf("de"), "en")) // "im" after English words
    }

    @Test fun `apostrophe-less contractions get their apostrophe in the typed capitals`() {
        assertEquals("don't", MynaContractions.fixFor("dont"))
        assertEquals("Don't", MynaContractions.fixFor("Dont"))
        assertEquals("didn't", MynaContractions.fixFor("didnt"))
        assertEquals("you're", MynaContractions.fixFor("youre"))
        assertEquals("You're", MynaContractions.fixFor("Youre"))
        assertEquals("I'm", MynaContractions.fixFor("im"))
        assertEquals("I've", MynaContractions.fixFor("ive"))
        assertEquals("they're", MynaContractions.fixFor("theyre"))
        assertEquals("that's", MynaContractions.fixFor("thats"))
        for (w in listOf("cant", "wont", "isnt", "wasnt", "doesnt", "couldnt", "shouldnt", "wouldnt", "havent", "hasnt",
                "arent", "werent", "whats", "youve"))
            assertTrue(MynaContractions.fixFor(w)?.contains('\'') == true, w)
    }

    @Test fun `all capitals, mixed capitals and real words stay as typed`() {
        assertNull(MynaContractions.fixFor("DONT"))
        assertNull(MynaContractions.fixFor("dOnt"))
        assertNull(MynaContractions.fixFor("IM"))
        for (w in listOf("id", "ill", "its", "lets", "hes", "were", "wed", "well", "shed", "hell", "shell", "don't", "do"))
            assertNull(MynaContractions.fixFor(w), w)
    }

    @Test fun `the suggestion is a whitelisted fix from Myna's table`() {
        val s = MynaContractions.suggestion("don't")
        assertTrue(s.isKindOf(SuggestedWordInfo.KIND_WHITELIST))
        assertTrue(s.isAppropriateForAutoCorrection)
        assertTrue(MynaContractions.isContraction(s))
    }
}
