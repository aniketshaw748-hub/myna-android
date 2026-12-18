// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Myna: kept-word chain (MynaKept.kt), phrase store (MynaPhrases.kt) and text runs (MynaHistoryFeed.kt). Plain JVM. */
class MynaPhrasesTest {
    private class Recorder : MynaKeptChain.Listener {
        val kept = ArrayList<String>()
        override fun onKept(word: String, before: List<String>, batch: Boolean) {
            kept.add((before + word).joinToString(" "))
        }
    }

    @Test fun `a word is kept only when the next one is committed in the same session`() {
        val c = MynaKeptChain()
        val r = Recorder()
        c.commit("on", true, false, 1, r)
        assertEquals(emptyList(), r.kept)
        assertEquals("on", c.lastWord)
        c.commit("my", true, false, 1, r)
        c.commit("way", true, false, 1, r)
        assertEquals(listOf("on", "on my"), r.kept)
        // the editor is left: "way" is never learned
        c.forget()
        c.commit("x", true, false, 1, r)
        assertEquals(listOf("on", "on my"), r.kept)
        // a new session: the held word is not kept
        c.commit("y", true, false, 2, r)
        assertEquals(listOf("on", "on my"), r.kept)
    }

    @Test fun `private commits teach nothing, on either side`() {
        val c = MynaKeptChain()
        val r = Recorder()
        c.commit("secret", false, false, 1, r)
        c.commit("next", true, false, 1, r)
        c.commit("after", false, false, 1, r)
        c.commit("end", true, false, 1, r)
        assertEquals(emptyList(), r.kept)
    }

    @Test fun `punctuation ends the chain after the word it follows`() {
        val c = MynaKeptChain()
        val r = Recorder()
        c.commit("thanks", true, false, 1, r)
        c.breakChain()
        assertNull(c.lastWord) // the next word has no previous word
        c.commit("see", true, false, 1, r)
        c.commit("you", true, false, 1, r)
        assertEquals(listOf("thanks", "see"), r.kept)
    }

    @Test fun `a picked phrase counts as its words`() {
        val c = MynaKeptChain()
        val r = Recorder()
        c.commit("on", true, false, 1, r)
        c.commit("my way", true, false, 1, r)
        c.commit("home", true, false, 1, r)
        assertEquals(listOf("on", "on my", "on my way"), r.kept)
    }

    private fun store(vararg phrase: Pair<String, Int>): MynaPhraseStore {
        val s = MynaPhraseStore()
        for ((p, n) in phrase) repeat(n) { s.learn(p.split(' ')) }
        return s
    }

    @Test fun `a phrase is offered only after enough repeats`() {
        val s = store("on my way" to MynaPhraseStore.MIN_COUNT - 1)
        assertNull(s.offer(listOf("on"), ""))
        s.learn(listOf("on", "my", "way"))
        assertEquals("my way", s.offer(listOf("on"), ""))
        assertEquals(MynaPhraseStore.MIN_COUNT.toFloat(), s.count("On my way"))
    }

    @Test fun `the offer rule`() {
        val s = store("on my way" to 5, "see you tomorrow at" to 6)
        assertEquals("on my way", s.offer(emptyList(), "on"))      // first letters of the phrase
        assertEquals("On my way", s.offer(emptyList(), "On"))      // a capital typed first is kept
        assertNull(s.offer(emptyList(), "o"))                      // one letter is not enough with nothing before
        assertNull(s.offer(emptyList(), ""))                       // nothing typed at all: nothing offered
        assertEquals("my way", s.offer(listOf("hello", "on"), "m"))
        assertNull(s.offer(listOf("on", "my"), ""))                // the rest would be one word: a plain prediction
        assertEquals("you tomorrow at", s.offer(listOf("see"), "")) // the longest match decides where it starts
        assertEquals("tomorrow at", s.offer(listOf("see", "you"), "to"))
        assertNull(s.offer(listOf("on"), "x"))
    }

    @Test fun `numbers, addresses and links are never stored`() {
        val s = MynaPhraseStore()
        repeat(10) { s.learn(listOf("my", "otp", "is", "123456")) }
        repeat(10) { s.learn(listOf("mail", "me", "a@b.com")) }
        repeat(10) { s.learn(listOf("go", "to", "x/y")) }
        assertEquals(0, s.size)
        repeat(5) { s.learn(listOf("221", "baker", "street")) } // short numbers are fine (a house number)
        assertEquals("baker street", s.offer(listOf("221"), ""))
        assertTrue(MynaPhraseStore.isStorable("12345"))
        assertFalse(MynaPhraseStore.isStorable("ab123456"))
        assertFalse(MynaPhraseStore.isStorable("a b"))
    }

    @Test fun `a removed phrase is forgotten and not learned again`() {
        val s = store("on my way" to 5, "i am on my way" to 5)
        assertTrue(s.forget("my way"))
        assertNull(s.offer(listOf("on"), ""))
        repeat(10) { s.learn(listOf("on", "my", "way")) }
        assertNull(s.offer(listOf("on"), ""))
        val back = MynaPhraseStore.parse(s.serialize())
        repeat(10) { back.learn(listOf("on", "my", "way")) }
        assertNull(back.offer(listOf("on"), ""))
    }

    @Test fun `a removed phrase does not come back inside a longer one`() {
        val s = store("see you at noon" to 5, "see you at noon fine" to 5, "you at noon" to 5)
        assertTrue(s.forget("at noon"))
        assertNull(s.offer(listOf("see", "you"), ""))
        repeat(10) { s.learn(listOf("ok", "see", "you", "at", "noon", "today")) }
        assertNull(s.offer(listOf("see", "you"), ""))
    }

    /** REVIEW-2 minor 8: the words removed are blocked themselves, and a merge applies the same containment rule. */
    @Test fun `a removed phrase never comes back by itself or through a merge`() {
        val s = store("see you at noon" to 5)
        assertTrue(s.forget("at noon"))
        repeat(10) { s.learn(listOf("you", "at", "noon", "fine")) }          // "at noon" was never an entry itself
        assertNull(s.offer(listOf("you"), ""))
        assertNull(s.offer(emptyList(), "at"))
        // learned before the file was read, merged after: blocked phrases and those holding them stay out
        val early = store("we meet at noon fine" to 5, "on my way" to 5)
        val loaded = MynaPhraseStore.parse(s.serialize())
        loaded.mergeFrom(early)
        assertFalse(loaded.offer(listOf("we"), "")?.contains("noon") == true)
        assertNull(loaded.offer(listOf("we", "meet", "at"), ""))
        assertEquals("on my way", loaded.offer(emptyList(), "on"))
        // and the other way round: the earlier store's own entries meet the file's blocks
        early.mergeFrom(MynaPhraseStore.parse(s.serialize()))
        assertFalse(early.offer(listOf("we"), "")?.contains("noon") == true)
        assertNull(early.offer(listOf("we", "meet", "at"), ""))
    }

    @Test fun `the store is bounded and survives a save and a load`() {
        val s = MynaPhraseStore()
        repeat(5) { s.learn(listOf("thanks", "and", "regards")) }
        for (i in 0 until 3 * MynaPhraseStore.MAX_ENTRIES) s.learn(listOf("w$i", "x$i", "y$i"))
        assertTrue(s.size <= MynaPhraseStore.MAX_ENTRIES)
        assertEquals("thanks and regards", s.offer(emptyList(), "th")) // the repeated one survives
        val back = MynaPhraseStore.parse(s.serialize())
        assertEquals("thanks and regards", back.offer(emptyList(), "th"))
        MynaPhraseStore.parse("c x\tbad\nzzz\n") // never throws
    }

    @Test fun `text is cut into runs at punctuation, links and long numbers`() {
        val runs = MynaTextRuns.runs(MynaTextRuns.tokens("Hello there, how are you? My otp is 1234567 ok. See https://x.y/z now"))
        assertEquals(listOf("Hello there", "how are you", "My otp is", "ok", "See", "now"), runs.map { it.words.joinToString(" ") })
        assertEquals(listOf(true, false, true, false, true, false), runs.map { it.startsSentence })
        assertTrue(MynaTextRuns.runs(MynaTextRuns.tokens("mail me at a@b.com")).none { r -> r.words.any { '@' in it } })
        assertEquals(listOf("don't", "go"), MynaTextRuns.runs(MynaTextRuns.tokens("don't go")).single().words)
    }
}
