// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import helium314.keyboard.latin.suggestions.MynaCarefulAutocorrect.LanguageChoice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MynaCarefulAutocorrectTest {
    @Test fun `single edits and swaps`() {
        assertTrue(MynaCarefulAutocorrect.isSingleEdit("teh", "the")) // swap
        assertTrue(MynaCarefulAutocorrect.isSingleEdit("teh", "yeh")) // replace
        assertTrue(MynaCarefulAutocorrect.isSingleEdit("tomorow", "tomorrow")) // drop
        assertFalse(MynaCarefulAutocorrect.isSingleEdit("tommorow", "tomorrow")) // a moved double: two edits
        assertTrue(MynaCarefulAutocorrect.isSingleEdit("seperate", "separate"))
        assertTrue(MynaCarefulAutocorrect.isSingleEdit("helo", "hello")) // add
        assertTrue(MynaCarefulAutocorrect.isSingleEdit("Teh", "the")) // case is ignored
        assertFalse(MynaCarefulAutocorrect.isSingleEdit("the", "the"))
        assertFalse(MynaCarefulAutocorrect.isSingleEdit("becuz", "because"))
        assertFalse(MynaCarefulAutocorrect.isSingleEdit("abcd", "badc"))
        assertTrue(MynaCarefulAutocorrect.isTransposition("teh", "the"))
        assertFalse(MynaCarefulAutocorrect.isTransposition("teh", "yeh"))
        assertFalse(MynaCarefulAutocorrect.isTransposition("abc", "cba"))
    }

    @Test fun `the words before decide the language, else a swap beats a slip`() {
        assertEquals(LanguageChoice.OTHER, MynaCarefulAutocorrect.chooseLanguage("teh", "yeh", "hi", "the", "en", null))
        assertEquals(LanguageChoice.FIRST, MynaCarefulAutocorrect.chooseLanguage("teh", "the", "en", "yeh", "hi", null))
        assertEquals(LanguageChoice.FIRST, MynaCarefulAutocorrect.chooseLanguage("teh", "yeh", "hi", "the", "en", "hi"))
        assertEquals(LanguageChoice.OTHER, MynaCarefulAutocorrect.chooseLanguage("teh", "the", "en", "yeh", "hi", "hi"))
        assertEquals(LanguageChoice.UNDECIDED, MynaCarefulAutocorrect.chooseLanguage("kat", "kab", "hi", "cat", "en", null))
    }

    @Test fun `lower case to acronym`() {
        assertTrue(MynaCarefulAutocorrect.isLowerCaseToAcronym("hm", "HM"))
        assertTrue(MynaCarefulAutocorrect.isLowerCaseToAcronym("fy", "FY"))
        assertFalse(MynaCarefulAutocorrect.isLowerCaseToAcronym("i", "I"))
        assertFalse(MynaCarefulAutocorrect.isLowerCaseToAcronym("iphone", "iPhone"))
        assertFalse(MynaCarefulAutocorrect.isLowerCaseToAcronym("Hm", "HM"))
    }

    @Test fun `long-word slips`() {
        assertTrue(MynaCarefulAutocorrect.isMovedDouble("tommorow", "tomorrow"))
        assertTrue(MynaCarefulAutocorrect.isOneSlip("tommorow", "tomorrow"))
        assertTrue(MynaCarefulAutocorrect.isOneSlip("seperate", "separate"))
        assertFalse(MynaCarefulAutocorrect.isMovedDouble("tomorrow", "tomorrow"))
        assertTrue(MynaCarefulAutocorrect.isLongWordSlip("seperate", "separate", 133))
        assertTrue(MynaCarefulAutocorrect.isLongWordSlip("tommorow", "tomorrow", 150))
        assertFalse(MynaCarefulAutocorrect.isLongWordSlip("seperate", "separate", 129)) // not common enough
        assertFalse(MynaCarefulAutocorrect.isLongWordSlip("thign", "thing", 180)) // short
        assertFalse(MynaCarefulAutocorrect.isLongWordSlip("becuz", "because", 170))
    }
}
