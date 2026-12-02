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
        "a", "able", "after", "and", "check", "down", "ex", "field", "for", "get", "gift", "have",
        "he", "her", "hey", "fig", "i", "in", "is", "it", "ma", "model", "motion", "mule", "noise", "now", "open", "proceed",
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
        unchanged("I have to say it is in motion", "Notion")
        unchanged("then we proceed", "Parakeet")
        unchanged("I was able to", "Fable")
        unchanged("use fig ma for that", "Figma")
    }

    @Test fun neighboursOfAWordHeardRightStay() {
        unchanged("This is a Parakeet model", "Parakeet")
        unchanged("check it in Figma, then", "Figma")
        unchanged("I told Arvind to check", "Arvind")
        unchanged("Use Figma for the video.", "Figma")
        unchanged("Hugging Face has the model", "Hugging Face")
    }

    @Test fun neighboursOfANearMissStayToo() {
        assertEquals("I told Arvind I would check", fix("I told aravind I would check", listOf("Arvind")).first)
        assertEquals("open Figma to check", fix("open figmah to check", listOf("Figma")).first)
        assertEquals("a Arvind model", fix("a aravind model", listOf("Arvind")).first)
        assertEquals("he Figma", fix("he figmah", listOf("Figma")).first)
        assertEquals("hey Notion team", fix("hey notin team", listOf("Notion")).first)
    }

    @Test fun aNearMissThatIsNoWordIsStillFixed() {
        val (fixed, changes) = fix("open fikma for that", listOf("Figma"))
        assertEquals("open Figma for that", fixed)
        assertEquals(listOf("fikma" to "Figma"), changes)
        assertEquals("use Figma now", fix("use fig mah now", listOf("Figma")).first)
    }

    @Test fun shortWordsOfYoursAreMatchedExactlyOnly() {
        unchanged("so I went", "Sam")
        unchanged("the mcq is in", "MCP")
        assertEquals("then Sam went", fix("then sam went", listOf("Sam")).first)
    }

    @Test fun aLongWordHeardInPiecesIsPutTogether() {
        assertEquals("use MuleSoft for that", fix("use mule soft for that", listOf("MuleSoft")).first)
        unchanged("my ex a while", "Exa")
        assertEquals("the Hugging Face model", fix("the hugging face model", listOf("Hugging Face")).first)
        assertEquals("it is DevOps", fix("it is dev-ops", listOf("DevOps")).first)
    }

    @Test fun aPossessiveKeepsItsEnding() {
        assertEquals("it is Arvind's model", fix("it is arvind's model", listOf("Arvind")).first)
        assertEquals("it is Figma's model", fix("it is fikma's model", listOf("Figma")).first)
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
        unchanged("say 'Figma' now", "Figma")
        unchanged("it is Chris' model", "Chris")
        unchanged("Wi-Fi is down", "Wi-Fi")
        assertEquals("say 'Figma' now", fix("say 'figma' now", listOf("Figma")).first)
    }

    @Test fun onlyCapitalsIsNotAFix() {
        val (fixed, changes) = fix("then claude went", listOf("Claude"))
        assertEquals("then Claude went", fixed)
        assertTrue(changes.isEmpty())
    }

    @Test fun correctionsReplaceExactRuns() {
        val learned = known("fig ma" to "Figma", "motion" to "Notion")
        val (fixed, changes) = fix("Use fig ma, then (Motion) is in.", listOf("Figma", "Notion"), learned)
        assertEquals("Use Figma, then (Notion) is in.", fixed)
        assertEquals(2, changes.size)
        // Only the whole word, and the possessive goes along.
        assertEquals("emotion, Notion's", fix("emotion, motion's", listOf("Notion"), learned).first)
        // The longest correction wins.
        assertEquals("so HF", fix("so motion field", listOf("Notion", "HF"), known("motion" to "Notion", "motion field" to "HF")).first)
        // Not for a word that has left your words, and not away from a word you added since.
        assertEquals("so motion", fix("so motion", listOf("HF"), learned).first)
        assertEquals("so Motion", fix("so motion", listOf("Notion", "Motion"), learned).first)
    }

    @Test fun keys() {
        assertEquals("next gen", WordFix.key("Next-Gen's"))
        assertEquals("fig ma", WordFix.key("  Fig   ma, "))
        assertEquals("", WordFix.key("..."))
    }

    @Test fun nothingIsGuessedWithoutADictionary() {
        assertEquals("open fikma", fix("open fikma", listOf("Figma"), ordinary = null).first)
        assertEquals("open Figma", fix("open figma", listOf("Figma"), ordinary = null).first)
    }

    @Test fun lineBreaksAreKept() {
        unchanged("the model\n\nFigma is in", "Figma")
        assertEquals("mule\nsoft", fix("mule\nsoft", listOf("MuleSoft")).first)
    }

    @Test fun theModelGetsNamesWrittenInLettersOnly() {
        val mine = listOf("Notion", "Hugging Face", "CLAUDE.md", "MCP", "VS Code", "yt-dlp", "Kling 3.0")
        assertEquals(listOf("Notion", "Hugging Face", "yt-dlp"), WordFix.forModel(mine))
        assertEquals(100, WordFix.forModel(List(250) { "Name" + ('a' + it % 26) + ('a' + it / 26) }).size)
    }

    // ---- learning from your fixes ----------------------------------------------------------

    private fun inUse(all: List<WordFix.Learned>) = all.filter { it.inUse }.map { it.from to it.to }

    @Test fun aFixToOneOfYourWordsIsLearned() {
        val mine = listOf("Figma", "Notion")
        // A word that is no everyday word: at once.
        var all = WordFix.learn(emptyList(), mine, "Figmuh", "Figma", everyday = false)
        assertEquals(listOf("figmuh" to "Figma"), inUse(all))
        // Everyday words: only the second time.
        all = WordFix.learn(all, mine, "motion", "notion", everyday = true)
        assertEquals(1, inUse(all).size)
        all = WordFix.learn(all, mine, "Motion", "Notion", everyday = true)
        assertEquals(listOf("figmuh" to "Figma", "motion" to "Notion"), inUse(all))
        // A fix to a word that is not yours teaches nothing, and neither does a change of capitals.
        assertEquals(all, WordFix.learn(all, mine, "their", "there", everyday = true))
        assertEquals(all, WordFix.learn(all, mine, "notion", "Notion", everyday = false))
        // One of your words is never corrected into another.
        assertEquals(all, WordFix.learn(all, mine, "Notion", "Figma", everyday = false))
        // A name heard as two words.
        all = WordFix.learn(all, mine, "fig ma", "Figma", everyday = false)
        assertTrue(("fig ma" to "Figma") in inUse(all))
    }

    @Test fun changingItBackSwitchesACorrectionOff() {
        val mine = listOf("Notion")
        var all = WordFix.learn(emptyList(), mine, "motion", "Notion", everyday = true)
        all = WordFix.learn(all, mine, "motion", "Notion", everyday = true)
        assertEquals("so Notion", fix("so motion", mine, all).first)
        all = WordFix.learn(all, mine, "Notion", "motion", everyday = true)
        assertEquals("so motion", fix("so motion", mine, all).first)
        // It now takes four fixes, not two.
        repeat(3) { all = WordFix.learn(all, mine, "motion", "Notion", everyday = true) }
        assertTrue(inUse(all).isEmpty())
        all = WordFix.learn(all, mine, "motion", "Notion", everyday = true)
        assertEquals(listOf("motion" to "Notion"), inUse(all))
    }

    @Test fun changingItBackStopsAWordPutTogetherOrGuessed() {
        // "to get her" is Together in pieces, until you say otherwise.
        val mine = listOf("Together", "Figma")
        assertEquals("I want Together a gift", fix("I want to get her a gift", mine).first)
        var all = WordFix.learn(emptyList(), mine, "Together", "to get her", everyday = true)
        assertEquals("I want to get her a gift", fix("I want to get her a gift", mine, all).first)
        // The same for a near-miss.
        assertEquals("open Figma", fix("open fikma", mine, all).first)
        all = WordFix.learn(all, mine, "Figma", "fikma", everyday = false)
        assertEquals("open fikma", fix("open fikma", mine, all).first)
        assertEquals("open Figma", fix("open figma", mine, all).first)
    }

    @Test fun fixesThatAreNoticed() {
        assertEquals(listOf("motion" to "Notion"), Corrections.changedWords("I work at motion now", "I work at Notion now"))
        // A name heard as a few words, and one of your words taken back to a few.
        assertEquals(listOf("fig ma" to "Figma"),
            Corrections.changedWords("please use fig ma for this one", "please use Figma for this one"))
        assertEquals(listOf("DevOps" to "dev ops"),
            Corrections.changedWords("these DevOps models are fast", "these dev ops models are fast"))
        // The possessive is not part of the word.
        assertEquals(listOf("motion" to "Notion"), Corrections.changedWords("it is motion's model now", "it is Notion's model now"))
        // Words that do not sound like the new one are a rewrite, not a mishearing.
        assertTrue(Corrections.changedWords("send it to the big boss today", "send it to Arvind today").isEmpty())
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
