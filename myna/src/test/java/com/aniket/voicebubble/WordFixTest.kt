// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The rules of [WordFix], and the fixes [Corrections] notices for it. Keep in step with Myna for desktop
 * (the tests at the end of src-tauri/src/audio_toolkit/text.rs, and those of myna/learned.rs and
 * myna/corrections.rs).
 *
 *     gradle :myna:testDebugUnitTest --tests "*WordFixTest*"
 */
class WordFixTest {
    /** A stand-in for the keyboard's dictionary. */
    private val everyday: (String) -> Boolean = { it.lowercase() in setOf(
        "a", "able", "after", "and", "check", "down", "ex", "field", "for", "get", "gift", "happy", "have",
        "he", "her", "hey", "hicks", "i", "in", "is", "it", "model", "mule", "noise", "now", "open", "proceed",
        "say", "so", "soft", "team", "that", "the", "then", "this", "to", "today", "told", "use", "want", "we",
        "went", "while", "would") }

    /** Corrections in use, as heard to word. */
    private fun known(vararg pairs: Pair<String, String>) = pairs.map { WordFix.Learned(WordFix.key(it.first), it.second, 1, 1) }

    private fun fix(text: String, words: List<String>, learned: List<WordFix.Learned> = emptyList(),
                    ordinary: ((String) -> Boolean)? = everyday): Pair<String, List<Pair<String, String>>> {
        val out = mutableListOf<Pair<String, String>>()
        return WordFix.apply(text, words, learned, ordinary, out) to out
    }

    private fun unchanged(text: String, vararg words: String) {
        val (fixed, changes) = fix(text, words.toList())
        assertEquals(text, fixed)
        assertTrue(changes.toString(), changes.isEmpty())
    }

    @Test fun everydayWordsAreNeverChangedOnAGuess() {
        unchanged("I have to say I am happy", "Hapie")
        unchanged("then we proceed", "Parakeet")
        unchanged("I was able to", "Fable")
        unchanged("use hicks field for that", "Higgsfield")
    }

    @Test fun neighboursOfAWordHeardRightStay() {
        unchanged("This is a Parakeet model", "Parakeet")
        unchanged("check it in Higgsfield, then", "Higgsfield")
        unchanged("I told Akhilesh to check", "Akhilesh")
        unchanged("Use Higgsfield for the video.", "Higgsfield")
        unchanged("Hugging Face has the model", "Hugging Face")
    }

    @Test fun neighboursOfANearMissStayToo() {
        assertEquals("I told Akhilesh I would check", fix("I told akilesh I would check", listOf("Akhilesh")).first)
        assertEquals("open Higgsfield to check", fix("open higsfield to check", listOf("Higgsfield")).first)
        assertEquals("a Akhilesh model", fix("a akilesh model", listOf("Akhilesh")).first)
        assertEquals("he Higgsfield", fix("he higsfield", listOf("Higgsfield")).first)
        assertEquals("hey Hapie team", fix("hey hapi team", listOf("Hapie")).first)
    }

    @Test fun aNearMissThatIsNoWordIsStillFixed() {
        val (fixed, changes) = fix("open hixfield for that", listOf("Higgsfield"))
        assertEquals("open Higgsfield for that", fixed)
        assertEquals(listOf("hixfield" to "Higgsfield"), changes)
        assertEquals("use Higgsfield now", fix("use hix field now", listOf("Higgsfield")).first)
    }

    @Test fun shortWordsOfYoursAreMatchedExactlyOnly() {
        unchanged("so I went", "Sri")
        unchanged("the mcq is in", "MCP")
        assertEquals("then Sri went", fix("then sri went", listOf("Sri")).first)
    }

    @Test fun aLongWordHeardInPiecesIsPutTogether() {
        assertEquals("use MuleSoft for that", fix("use mule soft for that", listOf("MuleSoft")).first)
        unchanged("my ex a while", "Exa")
        assertEquals("the Hugging Face model", fix("the hugging face model", listOf("Hugging Face")).first)
        assertEquals("it is NexGen", fix("it is nex-gen", listOf("NexGen")).first)
    }

    @Test fun aPossessiveKeepsItsEnding() {
        assertEquals("it is Akhilesh's model", fix("it is akhilesh's model", listOf("Akhilesh")).first)
        assertEquals("it is Higgsfield's model", fix("it is hixfield's model", listOf("Higgsfield")).first)
        // A word of yours that ends in 's itself.
        unchanged("we went to Haldiram's today", "Haldiram's")
        assertEquals("we went to Haldiram's today", fix("we went to haldiram's today", listOf("Haldiram's")).first)
    }

    @Test fun numbersAreNeverChanged() {
        unchanged("use Kling 3.0 for that", "Kling 3.0")
        unchanged("use Seedance 2.5 for that", "Seedance 2.0")
        unchanged("use Seedance 2 for that", "Seedance 2.0")
    }

    @Test fun quotesAndHyphensStay() {
        unchanged("say 'Higgsfield' now", "Higgsfield")
        unchanged("it is Chris' model", "Chris")
        unchanged("Wi-Fi is down", "Wi-Fi")
        assertEquals("say 'Higgsfield' now", fix("say 'higgsfield' now", listOf("Higgsfield")).first)
    }

    @Test fun onlyCapitalsIsNotAFix() {
        val (fixed, changes) = fix("then claude went", listOf("Claude"))
        assertEquals("then Claude went", fixed)
        assertTrue(changes.isEmpty())
    }

    @Test fun correctionsReplaceExactRuns() {
        val learned = known("hicks field" to "Higgsfield", "happy" to "Hapie")
        val (fixed, changes) = fix("Use hicks field, then (Happy) is in.", listOf("Higgsfield", "Hapie"), learned)
        assertEquals("Use Higgsfield, then (Hapie) is in.", fixed)
        assertEquals(2, changes.size)
        // Only the whole word, and the possessive goes along.
        assertEquals("unhappy, Hapie's", fix("unhappy, happy's", listOf("Hapie"), learned).first)
        // The longest correction wins.
        assertEquals("so HF", fix("so happy field", listOf("Hapie", "HF"), known("happy" to "Hapie", "happy field" to "HF")).first)
        // Not for a word that has left your words, and not away from a word you added since.
        assertEquals("so happy", fix("so happy", listOf("HF"), learned).first)
        assertEquals("so Happy", fix("so happy", listOf("Hapie", "Happy"), learned).first)
    }

    @Test fun keys() {
        assertEquals("next gen", WordFix.key("Next-Gen's"))
        assertEquals("hicks field", WordFix.key("  Hicks   field, "))
        assertEquals("", WordFix.key("..."))
    }

    @Test fun nothingIsGuessedWithoutADictionary() {
        assertEquals("open hixfield", fix("open hixfield", listOf("Higgsfield"), ordinary = null).first)
        assertEquals("open Higgsfield", fix("open higgsfield", listOf("Higgsfield"), ordinary = null).first)
    }

    @Test fun lineBreaksAreKept() {
        unchanged("the model\n\nHiggsfield is in", "Higgsfield")
        assertEquals("mule\nsoft", fix("mule\nsoft", listOf("MuleSoft")).first)
    }

    @Test fun theModelGetsNamesWrittenInLettersOnly() {
        val mine = listOf("Hapie", "Hugging Face", "CLAUDE.md", "MCP", "T3 Code", "yt-dlp", "Kling 3.0")
        assertEquals(listOf("Hapie", "Hugging Face", "yt-dlp"), WordFix.forModel(mine))
        assertEquals(100, WordFix.forModel(List(250) { "Name" + ('a' + it % 26) + ('a' + it / 26) }).size)
    }

    // ---- learning from your fixes ----------------------------------------------------------

    private fun inUse(all: List<WordFix.Learned>) = all.filter { it.inUse }.map { it.from to it.to }

    @Test fun aFixToOneOfYourWordsIsLearned() {
        val mine = listOf("Higgsfield", "Hapie")
        // A word that is no everyday word: at once.
        var all = WordFix.learn(emptyList(), mine, "Hixfeld", "Higgsfield", everyday = false)
        assertEquals(listOf("hixfeld" to "Higgsfield"), inUse(all))
        // Everyday words: only the second time.
        all = WordFix.learn(all, mine, "happy", "hapie", everyday = true)
        assertEquals(1, inUse(all).size)
        all = WordFix.learn(all, mine, "Happy", "Hapie", everyday = true)
        assertEquals(listOf("hixfeld" to "Higgsfield", "happy" to "Hapie"), inUse(all))
        // A fix to a word that is not yours teaches nothing, and neither does a change of capitals.
        assertEquals(all, WordFix.learn(all, mine, "their", "there", everyday = true))
        assertEquals(all, WordFix.learn(all, mine, "hapie", "Hapie", everyday = false))
        // One of your words is never corrected into another.
        assertEquals(all, WordFix.learn(all, mine, "Hapie", "Higgsfield", everyday = false))
        // A name heard as two words.
        all = WordFix.learn(all, mine, "hicks field", "Higgsfield", everyday = false)
        assertTrue(("hicks field" to "Higgsfield") in inUse(all))
    }

    @Test fun changingItBackSwitchesACorrectionOff() {
        val mine = listOf("Hapie")
        var all = WordFix.learn(emptyList(), mine, "happy", "Hapie", everyday = true)
        all = WordFix.learn(all, mine, "happy", "Hapie", everyday = true)
        assertEquals("so Hapie", fix("so happy", mine, all).first)
        all = WordFix.learn(all, mine, "Hapie", "happy", everyday = true)
        assertEquals("so happy", fix("so happy", mine, all).first)
        // It now takes four fixes, not two.
        repeat(3) { all = WordFix.learn(all, mine, "happy", "Hapie", everyday = true) }
        assertTrue(inUse(all).isEmpty())
        all = WordFix.learn(all, mine, "happy", "Hapie", everyday = true)
        assertEquals(listOf("happy" to "Hapie"), inUse(all))
    }

    @Test fun changingItBackStopsAWordPutTogetherOrGuessed() {
        // "to get her" is Together in pieces, until you say otherwise.
        val mine = listOf("Together", "Higgsfield")
        assertEquals("I want Together a gift", fix("I want to get her a gift", mine).first)
        var all = WordFix.learn(emptyList(), mine, "Together", "to get her", everyday = true)
        assertEquals("I want to get her a gift", fix("I want to get her a gift", mine, all).first)
        // The same for a near-miss.
        assertEquals("open Higgsfield", fix("open hixfield", mine, all).first)
        all = WordFix.learn(all, mine, "Higgsfield", "hixfield", everyday = false)
        assertEquals("open hixfield", fix("open hixfield", mine, all).first)
        assertEquals("open Higgsfield", fix("open higgsfield", mine, all).first)
    }

    @Test fun fixesThatAreNoticed() {
        assertEquals(listOf("happy" to "Hapie"), Corrections.changedWords("I work at happy now", "I work at Hapie now"))
        // A name heard as a few words, and one of your words taken back to a few.
        assertEquals(listOf("hicks field" to "Higgsfield"),
            Corrections.changedWords("please use hicks field for this one", "please use Higgsfield for this one"))
        assertEquals(listOf("NexGen" to "next gen"),
            Corrections.changedWords("these NexGen models are fast", "these next gen models are fast"))
        // The possessive is not part of the word.
        assertEquals(listOf("happy" to "Hapie"), Corrections.changedWords("it is happy's model now", "it is Hapie's model now"))
        // Words that do not sound like the new one are a rewrite, not a mishearing.
        assertTrue(Corrections.changedWords("send it to the big boss today", "send it to Akhilesh today").isEmpty())
    }

    /**
     * Not a check: runs the fixer over real transcripts for OwnVoice's scripts/words_fix_check.py. That
     * script makes one folder per run under myna/build/wordfix, holding in.tsv ("id<TAB>text"), words.txt,
     * everyday.txt and, if it likes, corrections.tsv ("heard<TAB>word"); this writes out.tsv beside them
     * ("id<TAB>text<TAB>heard\u0002written\u0001..."). Does nothing when there is no such folder.
     */
    @Test fun scoreRecordings() {
        for (dir in File("build/wordfix").listFiles { f -> File(f, "in.tsv").exists() }.orEmpty()) {
            val words = File(dir, "words.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() }
            val ordinary = File(dir, "everyday.txt").readLines().toHashSet()
            val learned = File(dir, "corrections.tsv").takeIf { it.exists() }?.readLines().orEmpty()
                .mapNotNull { line -> line.split('\t').takeIf { it.size == 2 } }
                .map { WordFix.Learned(WordFix.key(it[0]), it[1].trim(), 1, 1) }
            File(dir, "out.tsv").printWriter().use { out ->
                for (line in File(dir, "in.tsv").readLines()) {
                    val row = line.split('\t', limit = 2).takeIf { it.size == 2 } ?: continue
                    val changes = mutableListOf<Pair<String, String>>()
                    val fixed = WordFix.apply(row[1], words, learned, { it.lowercase() in ordinary }, changes)
                    out.println(listOf(row[0], fixed, changes.joinToString("\u0001") { "${it.first}\u0002${it.second}" }).joinToString("\t"))
                }
            }
        }
    }
}
