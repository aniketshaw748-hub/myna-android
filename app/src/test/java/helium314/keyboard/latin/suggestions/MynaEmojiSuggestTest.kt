// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Myna: emoji keywords, phrase triggers, learning and ranking (MynaEmojiIndex.kt, MynaEmojiLearner.kt).
 * Plain JVM, no Android. The last tests read the bundled assets themselves.
 */
class MynaEmojiSuggestTest {
    private val keywords = """
        # comment
        😂|face with tears of joy|lol laughing funny joke
        🤣|rolling on the floor laughing|rofl lmao laughing
        🍕|pizza|pizza
        🎂|birthday cake|birthday cake bday
        🍰|shortcake|cake pastry
        ❤️|red heart|love heart
        💙|blue heart|love heart blue
        💚|green heart|love heart green
        💛|yellow heart|love heart yellow
        🧡|orange heart|love heart orange
        😀|grinning face|smile happy
        😃|grinning face with big eyes|smile happy
        😄|grinning face with smiling eyes|smile happy
        😁|beaming face with smiling eyes|smile happy
        ☕|hot beverage|coffee tea chai hot
        🍒|cherries|cherry cherries
        broken line without enough parts
    """.trimIndent().lineSequence()

    private val chat = """
        lol|😂 🤣
        happy birthday|🎂 🎉 🥳
        birthday|🎂 🎉
        kya baat|🔥 👏
        chai|☕ 🫖
        yaar|🤗 ❤️
        haha|😂 😆
        thik hai|👍 👌
        jai shree ram|🙏 🚩
    """.trimIndent().lineSequence()

    private val index = MynaEmojiIndex.parse(keywords, chat)

    private fun top(trigger: String) = index.candidates(trigger).firstOrNull()?.emoji

    // --- keyword lookup ---

    @Test fun `normalize keeps letters digits and single spaces`() {
        assertEquals("thank you", MynaEmojiIndex.normalize("  Thank-YOU!! "))
        assertEquals("dont", MynaEmojiIndex.normalize("don't"))
        assertEquals("100", MynaEmojiIndex.normalize("100"))
        assertEquals("", MynaEmojiIndex.normalize("😂"))
    }

    @Test fun `bad lines and comments are skipped`() {
        assertNull(index.nameOf("broken"))
        assertNull(index.nameOf("#"))
        assertEquals("cherries", index.nameOf("🍒"))
        assertEquals("pizza", index.nameOf("🍕"))
    }

    @Test fun `a chat trigger gives its emoji in order`() {
        val c = index.candidates("lol")
        assertEquals("😂", c[0].emoji)
        assertEquals("🤣", c[1].emoji)
        assertTrue(c[0].score >= MynaEmojiIndex.CONFIDENT)
    }

    @Test fun `case and repeated letters do not matter`() {
        assertEquals("😂", top("LOLLL"))
        assertEquals("😂", top("Lol"))
        assertEquals("🤗", top("yaaaar"))
        assertEquals("😂", top("hahahaha"))
        assertEquals("😂", top("hahah"))
    }

    @Test fun `a name that is the word wins, plurals too`() {
        assertEquals("🍕", top("pizza"))
        assertEquals("🍕", top("pizzas"))
        assertEquals("🍒", top("cherries"))
    }

    @Test fun `words that point at many emoji or everyday words are not confident`() {
        assertTrue(index.candidates("heart").none { it.score >= MynaEmojiIndex.CONFIDENT })
        assertTrue(index.candidates("smile").none { it.score >= MynaEmojiIndex.CONFIDENT })
        assertTrue(index.candidates("the").isEmpty())
        assertTrue(index.candidates("").isEmpty())
        assertTrue(index.candidates("xq").isEmpty())
    }

    @Test fun `chat words are found by search but do not trigger the strip through other emoji`() {
        // "kya" comes only from the phrase "kya baat": not a trigger on its own
        assertTrue(index.candidates("kya").isEmpty())
        assertTrue("🔥" in index.search("kya"))
    }

    // --- phrase triggers ---

    @Test fun `phrases are tried before single words, after a space`() {
        val t = MynaEmojiRanking.triggers("", listOf("birthday", "happy", null))
        assertEquals(listOf("happy birthday", "birthday"), t)
        val c = MynaEmojiRanking.choose(t, index, null)
        assertEquals("🎂", c?.emoji)
        assertEquals("happy birthday", c?.trigger)
    }

    @Test fun `the word being typed joins the words before it`() {
        val t = MynaEmojiRanking.triggers("baat", listOf("kya", null))
        assertEquals(listOf("kya baat", "baat"), t)
        assertEquals("🔥", MynaEmojiRanking.choose(t, index, null)?.emoji)
        assertEquals("👍", MynaEmojiRanking.choose(MynaEmojiRanking.triggers("hai", listOf("thik")), index, null)?.emoji)
        assertEquals("🙏", MynaEmojiRanking.choose(MynaEmojiRanking.triggers("ram", listOf("shree", "jai")), index, null)?.emoji)
    }

    @Test fun `a sentence start or an emoji ends the phrase`() {
        assertEquals(listOf("lol"), MynaEmojiRanking.triggers("", listOf("lol", null, "happy")))
        assertEquals(emptyList(), MynaEmojiRanking.triggers("", listOf("🍕", "pizza")))
        assertEquals(listOf("lol"), MynaEmojiRanking.triggers("lol", emptyList()))
        assertEquals(emptyList(), MynaEmojiRanking.triggers("", emptyList()))
    }

    @Test fun `nothing confident means no emoji`() {
        assertNull(MynaEmojiRanking.choose(MynaEmojiRanking.triggers("hello", listOf("say")), index, null))
        assertNull(MynaEmojiRanking.choose(MynaEmojiRanking.triggers("", listOf("heart")), index, null))
    }

    // --- learning counts ---

    @Test fun `picks are counted per trigger and overall`() {
        val l = MynaEmojiLearner()
        l.record("lol", "🤣", 1)
        l.record("lol", "🤣", 2)
        l.record("LOL", "😂", 3)
        assertEquals(listOf("🤣" to 2, "😂" to 1), l.picksFor("lol"))
        assertEquals(2, l.overall("🤣"))
        assertEquals(1, l.overall("😂"))
        l.record("lol", "🍕", 4, countOverall = false)
        assertEquals(0, l.overall("🍕"))
        assertEquals(1, l.picksFor("lol").first { it.first == "🍕" }.second)
    }

    @Test fun `everyday words and odd triggers are not learned, the emoji still counts overall`() {
        val l = MynaEmojiLearner()
        l.record("the", "😂", 1)
        l.record(null, "😂", 2)
        l.record("a".repeat(30), "😂", 3)
        assertTrue(l.picksFor("the").isEmpty())
        assertEquals(3, l.overall("😂"))
        assertTrue(MynaEmojiLearner.isLearnableTrigger("happy birthday"))
        assertTrue(MynaEmojiLearner.isLearnableTrigger("100"))
        assertTrue(!MynaEmojiLearner.isLearnableTrigger("one two three four"))
    }

    @Test fun `bounds keep the store small and drop the least recently used triggers`() {
        val l = MynaEmojiLearner(maxTriggers = 3, maxPerTrigger = 2, maxOverall = 3)
        for ((i, w) in listOf("alpha", "bravo", "charlie", "delta").withIndex()) l.record(w, "😂", i.toLong())
        assertTrue(l.picksFor("alpha").isEmpty())
        assertEquals(1, l.picksFor("delta").size)
        l.record("delta", "🍕", 10)
        l.record("delta", "🍕", 11)
        l.record("delta", "🎂", 12)
        assertEquals(2, l.picksFor("delta").size)
        assertEquals("🍕", l.picksFor("delta").first().first)
        for (e in listOf("1", "2", "3", "4", "5")) l.record(null, "e$e", 20)
        assertTrue(l.toLines().count { it.startsWith(MynaEmojiLearner.OVERALL + "\t") } <= 3)
    }

    @Test fun `the store survives a round trip and skips bad lines`() {
        val l = MynaEmojiLearner()
        l.record("lol", "🤣", 5)
        l.record("happy birthday", "🎂", 6)
        val lines = l.toLines() + listOf("garbage", "lol\t😂\tx\t1", "the\t😂\t3\t1", "Upper\t😂\t3\t1")
        val back = MynaEmojiLearner()
        back.load(lines)
        assertEquals(listOf("🤣" to 1), back.picksFor("lol"))
        assertEquals(listOf("🎂" to 1), back.picksFor("happy birthday"))
        assertTrue(back.picksFor("the").isEmpty())
        assertTrue(back.picksFor("upper").isEmpty())
        assertEquals(1, back.overall("🤣"))
    }

    // --- ranking ---

    @Test fun `the most picked emoji for a known trigger wins next time`() {
        val l = MynaEmojiLearner()
        assertEquals("😂", MynaEmojiRanking.choose(listOf("lol"), index, l)?.emoji)
        l.record("lol", "🤣", 1)
        assertEquals("🤣", MynaEmojiRanking.choose(listOf("lol"), index, l)?.emoji)
        l.record("lol", "💀", 2); l.record("lol", "💀", 3)
        assertEquals("💀", MynaEmojiRanking.choose(listOf("lol"), index, l)?.emoji)
    }

    @Test fun `a word only he uses needs two picks`() {
        val l = MynaEmojiLearner()
        l.record("scene", "🔥", 1)
        assertNull(MynaEmojiRanking.choose(listOf("scene"), index, l))
        l.record("scene", "🔥", 2)
        assertEquals("🔥", MynaEmojiRanking.choose(listOf("scene"), index, l)?.emoji)
    }

    @Test fun `overall favourites break near ties in the table`() {
        val l = MynaEmojiLearner()
        assertEquals("🎂", MynaEmojiRanking.choose(listOf("birthday"), index, l)?.emoji)
        repeat(5) { l.record(null, "🎉", it.toLong()) }
        // 🎉 is 8 points behind 🎂 for "birthday"; five overall picks (+20) bring it ahead
        assertEquals("🎉", MynaEmojiRanking.choose(listOf("birthday"), index, l)?.emoji)
    }

    @Test fun `the right-most strip slot is index 3 while typing and 2 for predictions`() {
        assertEquals(3, MynaEmojiSuggest.rightSlotIndex(willAutoCorrect = false, omitTypedWord = true))
        assertEquals(3, MynaEmojiSuggest.rightSlotIndex(willAutoCorrect = true, omitTypedWord = true))
        assertEquals(2, MynaEmojiSuggest.rightSlotIndex(willAutoCorrect = false, omitTypedWord = false))
    }

    // --- the bundled data ---

    private fun asset(name: String): File =
        listOf(File("src/main/assets/myna/$name"), File("app/src/main/assets/myna/$name")).first { it.isFile }

    private val bundled by lazy {
        MynaEmojiIndex.parse(asset("emoji_keywords.txt").readLines().asSequence(), asset("emoji_chat.txt").readLines().asSequence())
    }

    @Test fun `the bundled table is big enough`() {
        assertTrue(bundled.size >= 600, "emoji with names: ${bundled.size}")
        assertTrue(bundled.triggerCount >= 300, "chat triggers: ${bundled.triggerCount}")
    }

    @Test fun `every trigger of the brief gives a confident emoji`() {
        val words = listOf("lol", "lmao", "haha", "hehe", "omg", "thanks", "thank you", "shukriya", "dhanyavaad",
            "love", "pyaar", "sorry", "maaf", "bro", "bhai", "yaar", "kya baat", "mast", "sahi", "accha", "acha", "ok",
            "okay", "thik hai", "good morning", "good night", "happy birthday", "janamdin", "congrats", "badhai",
            "party", "pizza", "chai", "coffee", "khana", "ghar", "paisa", "money", "kaam", "work", "sad", "angry",
            "gussa", "cry", "rona", "fire", "100", "cool", "please", "namaste")
        for (w in words) {
            val best = bundled.candidates(w).firstOrNull()
            assertNotNull(best, "no emoji for $w")
            assertTrue(best.score >= MynaEmojiIndex.CONFIDENT, "not confident for $w")
        }
    }

    @Test fun `search in the bundled table`() {
        assertEquals("🍕", bundled.search("pizza").first())
        assertTrue("🍕" in bundled.search("piz"))
        assertEquals("❤️", bundled.search("red heart").first())
        // a whole chat word or name word finds the popular one first (device QA 2026-12-17: 🍭 and 💘 came first)
        assertEquals("😂", bundled.search("lol").first())
        assertEquals("❤️", bundled.search("heart").first())
        assertEquals("🎂", bundled.search("birthday").first())
        assertTrue("☕" in bundled.search("chai"))
        assertTrue("🇮🇳" in bundled.search("india"))
        assertTrue(bundled.search("zzzzqqq").isEmpty())
    }

    // --- the mood of the message (MynaTone) and the strip's one emoji slot ---

    private val toneLex by lazy { MynaTone.Lexicon.parse(asset("tone_lexicon.txt").readLines().asSequence()) }

    /** What the strip offers for [text] (the words typed so far; a trailing space means the last word is committed). */
    private fun stripEmoji(text: String, learner: MynaEmojiLearner? = null): String? {
        val typed = if (text.endsWith(" ")) "" else text.substringAfterLast(' ')
        val words = text.trim().split(' ').map { it.trim(',', '.', '!', '?') }.filter { it.isNotEmpty() }
        val previous = (if (typed.isEmpty()) words else words.dropLast(1)).reversed()
        val keyword = MynaEmojiRanking.choose(MynaEmojiRanking.triggers(typed, previous), bundled, learner)
        val tone = MynaTone.classify(MynaTone.sentenceWindow(text), toneLex)
        if (MynaTone.toneWins(tone, typed, keyword?.trigger))
            MynaTone.stripEmoji(tone.tone, learner?.picksForTone(tone.tone).orEmpty()) { true }?.let { return it }
        return keyword?.emoji
    }

    @Test fun `a sarcastic sentence offers the eye-roll, not the thumbs-up for great`() {
        assertEquals("👍", stripEmoji("great "))
        assertEquals("🙄", stripEmoji("oh great, another monday meeting "))
        assertEquals("🙄", stripEmoji("oh great, another monday "))
        assertEquals("🙄", stripEmoji("haan haan bahut badhiya, phir se late "))
        assertEquals("🙄", stripEmoji("wah kya baat hai, light chali gayi "))
        assertEquals("🙄", stripEmoji("nice, my phone died again "))
        assertEquals("🙄", stripEmoji("love waiting in traffic for two hours "))
    }

    @Test fun `sincere sentences keep a sincere emoji`() {
        assertEquals("🙏", stripEmoji("great, thanks "))
        assertEquals("❤️", stripEmoji("love you jaan "))
        assertEquals("🎉", stripEmoji("wah kya baat hai bhai, congrats "))
    }

    @Test fun `a concrete word keeps its keyword emoji`() {
        assertEquals("🍕", stripEmoji("oh great, another monday and no pizza"))   // mid-word on pizza
        assertEquals("🍕", stripEmoji("oh great, another monday and no pizza "))  // after a space, pizza carries no tone
        assertEquals("🍕", stripEmoji("i want pizza"))
    }

    @Test fun `mid-word in a short sentence the tone waits`() {
        // two words and still typing: no tone emoji yet, the keyword's ("great" -> 👍)
        assertEquals("👍", stripEmoji("oh great"))
        // three words or more: the tone shows while typing
        assertEquals("🙄", stripEmoji("oh great, another monday meet")) // ("another" alone is no bad situation any more)
    }

    @Test fun `jokes, anger and the rest get their tone's emoji after a space`() {
        assertEquals("😂", stripEmoji("hahaha that was so funny "))
        assertEquals("😤", stripEmoji("ugh stuck in traffic again "))
        assertEquals("😳", stripEmoji("kya?! sach mein "))
        assertEquals("😅", stripEmoji("oops my bad "))
    }

    @Test fun `per tone the user's pick wins after two picks`() {
        val l = MynaEmojiLearner()
        l.recordTone(MynaTone.Tone.SARCASTIC, "💀", 1)
        assertEquals("🙄", stripEmoji("oh great, another monday meeting ", l))
        l.recordTone(MynaTone.Tone.SARCASTIC, "💀", 2)
        assertEquals("💀", stripEmoji("oh great, another monday meeting ", l))
        assertEquals("😂", stripEmoji("hahaha that was so funny ", l)) // other tones are not touched
    }

    @Test fun `tone picks are kept as tone names and emoji only, and cleared with the rest`() {
        val l = MynaEmojiLearner()
        l.recordTone(MynaTone.Tone.JOKING, "🤣", 5)
        l.recordTone(MynaTone.Tone.NEUTRAL, "😀", 6) // never counted
        l.record("lol", "😂", 7)
        val lines = l.toLines()
        assertTrue("@JOKING\t🤣\t1\t5" in lines, lines.toString())
        assertTrue(lines.none { it.startsWith("@NEUTRAL") })
        val back = MynaEmojiLearner()
        back.load(lines + "@NOT_A_TONE\t😀\t3\t1" + "@sarcastic\t😀\t3\t1")
        assertEquals(listOf("🤣" to 1), back.picksForTone(MynaTone.Tone.JOKING))
        assertEquals(listOf("😂" to 1), back.picksFor("lol"))
        assertEquals(3, back.toLines().size) // the overall count, "lol" and the tone: the bad tone lines were skipped
        back.clear()
        assertTrue(back.isEmpty())
        assertTrue(back.picksForTone(MynaTone.Tone.JOKING).isEmpty())
    }

    @Test fun `tone picks are bounded per tone`() {
        val l = MynaEmojiLearner(maxPerTrigger = 3)
        listOf("🙄", "😏", "🙃", "😒", "💀").forEachIndexed { i, e -> l.recordTone(MynaTone.Tone.SARCASTIC, e, i.toLong()) }
        assertEquals(3, l.picksForTone(MynaTone.Tone.SARCASTIC).size)
    }
}
