// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Myna: the pure rules of keyboard word learning (MynaWordLearning.kt). Plain JVM, no Android. */
class MynaWordLearningTest {
    private data class Group(val name: String, val confidence: Int, val history: Set<String> = emptySet())

    private fun pick(groups: List<Group>, word: String) =
        MynaWordLearning.groupForNewWord(groups, { it.confidence }, { word in it.history })?.name

    // ---- which language a new word goes to -----------------------------------------------------------------------

    @Test fun `new word goes to the first group when English and Hinglish are tied`() {
        // the case HeliBoard dropped: two groups close in confidence, word in neither dictionary
        assertEquals("en", pick(listOf(Group("en", 1), Group("hi-Latn", 1)), "taratala"))
    }

    @Test fun `new word goes to the more confident group`() {
        assertEquals("hi-Latn", pick(listOf(Group("en", 1), Group("hi-Latn", 2)), "nhi"))
    }

    @Test fun `new word stays with the group whose history already has it`() {
        val groups = listOf(Group("en", 3), Group("hi-Latn", 1, history = setOf("higgsfield")))
        assertEquals("hi-Latn", pick(groups, "higgsfield"))
    }

    @Test fun `no groups, no group`() {
        assertNull(pick(emptyList(), "word"))
    }

    // ---- what may be learned --------------------------------------------------------------------------------------

    @Test fun `names and Hinglish spellings are learnable`() {
        for (w in listOf("Taratala", "nhi", "kya", "Higgsfield", "don't", "e.g.", "MuleSoft"))
            assertTrue(MynaWordLearning.isLearnableNewWord(w), w)
    }

    @Test fun `addresses, numbers and single letters are not learnable`() {
        for (w in listOf("a", "", "me@x.com", "www.google", "https://x", "http://y", "example.com", "foo.in",
                "2day", "1234", "a/b", "two words", "x".repeat(49)))
            assertFalse(MynaWordLearning.isLearnableNewWord(w), w)
    }

    // ---- counting kept uses ---------------------------------------------------------------------------------------

    @Test fun `a word is learned on its second kept use, in any capitalization`() {
        val c = KeptWordCounter()
        assertFalse(c.keepAndCheckLearned("Taratala"))
        assertEquals(1, c.count("taratala"))
        assertTrue(c.keepAndCheckLearned("taratala")) // same word at the start of a sentence and in the middle
        assertEquals(0, c.count("taratala")) // the count is not needed any more
    }

    @Test fun `different words are counted apart`() {
        val c = KeptWordCounter()
        assertFalse(c.keepAndCheckLearned("nhi"))
        assertFalse(c.keepAndCheckLearned("kya"))
        assertTrue(c.keepAndCheckLearned("nhi"))
        assertEquals(1, c.count("kya"))
    }

    @Test fun `forgotten words start again`() {
        val c = KeptWordCounter()
        c.keep("teh")
        c.forget("TEH")
        assertFalse(c.keepAndCheckLearned("teh"))
    }

    @Test fun `counter forgets the least recently used word when full`() {
        val c = KeptWordCounter(maxEntries = 2)
        c.keep("one"); c.keep("two")
        c.keep("one") // "two" is now the oldest
        c.keep("three")
        assertEquals(2, c.size)
        assertEquals(0, c.count("two"))
        assertEquals(2, c.count("one"))
    }

    @Test fun `counts survive a save and load`() {
        val a = KeptWordCounter()
        a.keep("nhi"); a.keep("nhi"); a.keep("kya")
        val b = KeptWordCounter()
        b.fromLines(a.toLines() + listOf("garbage", "\t3", "bad\tx"))
        assertEquals(2, b.count("nhi"))
        assertEquals(1, b.count("kya"))
        assertEquals(2, b.size)
    }

    // ---- the word files (protected words, fallback personal dictionary) -------------------------------------------

    private val tmp: File = Files.createTempDirectory("myna-words").toFile()

    @AfterTest fun cleanUp() { tmp.deleteRecursively() }

    @Test fun `protection matches any capitalization and survives a restart`() {
        val f = File(tmp, "myna/protected_words.txt")
        val a = WordFile(f)
        assertTrue(a.add("Taratala"))
        assertFalse(a.add("Taratala")) // already there
        assertTrue(a.containsKey("taratala"))
        assertTrue(a.containsKey("TARATALA"))
        assertFalse(a.containsKey("tarantula"))
        val b = WordFile(f) // the keyboard process restarted
        assertTrue(b.containsKey("taratala"))
        assertEquals(listOf("Taratala"), b.all())
    }

    @Test fun `removing a word removes every capitalization`() {
        val w = WordFile(File(tmp, "w.txt"))
        w.add("nhi"); w.add("Nhi"); w.add("kya")
        assertTrue(w.remove("NHI"))
        assertFalse(w.containsKey("nhi"))
        assertEquals(listOf("kya"), WordFile(File(tmp, "w.txt")).all())
    }

    @Test fun `the oldest words go when the file is full`() {
        val w = WordFile(File(tmp, "full.txt"), maxEntries = 2)
        w.add("one"); w.add("two"); w.add("three")
        assertFalse(w.containsKey("one"))
        assertTrue(w.containsKey("two"))
        assertEquals(listOf("two", "three"), w.all())
    }

    @Test fun `a word file without a file still works in memory`() {
        val w = WordFile(null)
        assertTrue(w.add("nhi"))
        assertTrue(w.containsKey("NHI"))
    }
}
