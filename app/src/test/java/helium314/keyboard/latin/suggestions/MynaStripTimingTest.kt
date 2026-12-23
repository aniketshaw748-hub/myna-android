// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import helium314.keyboard.latin.suggestions.MynaStripTiming.Kind
import helium314.keyboard.latin.suggestions.MynaStripTiming.Layout
import helium314.keyboard.latin.suggestions.MynaStripTiming.Moment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Myna: when the strip shows an emoji / a meme, and its four layouts (MynaStripTiming, MynaStripSlots, MynaStripMoment). */
class MynaStripTimingTest {
    private fun m(words: Int, last: String? = "pizza", typing: Boolean = false, clause: Boolean = false, sentenceWords: Int = words,
                  sentence: Long = 0, kw: String? = null, kwScore: Int = 80, mood: String? = null, moodConf: Float = 0f,
                  meme: String? = null, memeConf: Float = 0f, stock: Boolean = false) =
        Moment(typing, last, clause, sentenceWords, words, sentence, kw, kwScore, false, mood, moodConf, meme, memeConf, stock,
            stockPhraseWords = if (stock) sentenceWords else 0) // a stock phrase here is the whole sentence (a pause point)

    // ---- the four layouts

    @Test fun layoutsFollowWhatIsShown() {
        assertEquals(Layout.WORDS, MynaStripTiming.layoutOf(emoji = false, meme = false))
        assertEquals(Layout.EMOJI, MynaStripTiming.layoutOf(emoji = true, meme = false))
        assertEquals(Layout.MEME, MynaStripTiming.layoutOf(emoji = false, meme = true))
        assertEquals(Layout.BOTH, MynaStripTiming.layoutOf(emoji = true, meme = true))
    }

    @Test fun nothingConfidentIsThreeWords() {
        val h = MynaStripTiming.History()
        assertEquals(Layout.WORDS, MynaStripTiming.decide(m(4, last = "going"), h).layout)
    }

    @Test fun allFourLayoutsComeOutOfDecide() {
        assertEquals(Layout.EMOJI, MynaStripTiming.decide(m(4, kw = "🍕"), MynaStripTiming.History()).layout)
        assertEquals(Layout.MEME, MynaStripTiming.decide(m(2, last = "birthday", meme = "p:happy birthday", stock = true), MynaStripTiming.History()).layout)
        val both = MynaStripTiming.decide(m(4, last = "great", clause = true, mood = "🙄", moodConf = 0.9f, meme = "t:SARCASTIC", memeConf = 0.9f), MynaStripTiming.History())
        assertEquals(Layout.BOTH, both.layout)
        assertEquals("🙄", both.emoji)
        assertEquals(Kind.MOOD_EMOJI, both.emojiKind)
    }

    // the strip's slots: 360 and 411 dp keyboards (the strip is the width minus the menu key and the bird, 2 x 48dp)
    private val d = 2.625f
    private fun strip(dpWidth: Int) = ((dpWidth - 96) * d).toInt()
    private fun px(dp: Int) = (dp * d).toInt()

    @Test fun bothLayoutGivesTheOneWordTheMiddleAt360() {
        val p = MynaStripSlots.plan(Layout.BOTH, strip(360), d, intArrayOf(0, px(150), 0))
        assertEquals(1, p.words)
        assertEquals(px(MynaStripSlots.MEME_CELL_DP), p.widthPx[0])
        assertEquals(px(MynaStripSlots.EMOJI_CELL_DP), p.widthPx[2])
        assertTrue("the word fits at full size", p.widthPx[1] >= px(150))
        assertEquals(strip(360), p.widthPx.sum())
    }

    @Test fun twoWordsAt411AndAt360Untouched() {
        for (w in listOf(411, 360)) {
            val e = MynaStripSlots.plan(Layout.EMOJI, strip(w), d, intArrayOf(px(60), px(60), 0))
            assertEquals(2, e.words); assertTrue(e.widthPx[0] >= px(60) && e.widthPx[1] >= px(60))
            assertEquals(strip(w), e.widthPx.sum())
            val mm = MynaStripSlots.plan(Layout.MEME, strip(w), d, intArrayOf(0, px(60), px(60)))
            assertEquals(2, mm.words); assertTrue(mm.widthPx[1] >= px(60) && mm.widthPx[2] >= px(60))
        }
    }

    @Test fun aLongWordNeverShrinksTheOtherMakesWay() {
        // 360: the halves are about 106dp; "tomorrow" fits, a 120dp word does not: the best (centre) word takes the room
        val p = MynaStripSlots.plan(Layout.EMOJI, strip(360), d, intArrayOf(px(120), px(70), 0))
        assertEquals(1, p.words)
        assertEquals(0, p.widthPx[0])
        assertTrue(p.widthPx[1] >= px(120))
        // the pending autocorrection is the centre word: it is never the one dropped
        val q = MynaStripSlots.plan(Layout.MEME, strip(360), d, intArrayOf(0, px(140), px(40)))
        assertEquals(1, q.words)
        assertTrue("the autocorrection keeps its slot", q.widthPx[1] >= px(140))
        assertEquals(0, q.widthPx[2])
    }

    @Test fun theWiderGifChipStillLeavesTheWordsRoomAt360() {
        val p = MynaStripSlots.plan(Layout.BOTH, strip(360), d, intArrayOf(0, px(90), 0), memePx = px(112))
        assertTrue(p.widthPx[1] >= px(90))
        assertTrue("touch targets at least 40dp", p.widthPx.filter { it > 0 }.all { it >= px(40) })
    }

    // ---- timing rules

    @Test fun noKeywordEmojiAfterAFunctionWord() {
        val h = MynaStripTiming.History()
        assertEquals(Layout.WORDS, MynaStripTiming.decide(m(4, last = "the", kw = "🍕"), h).layout)
        assertEquals(Layout.WORDS, MynaStripTiming.decide(m(4, last = "hai", kw = "🍕"), h).layout)
        assertEquals(Layout.WORDS, MynaStripTiming.decide(m(0, last = null, kw = "🍕"), h).layout)
    }

    /** "lol", sent without a space after it: the emoji shows while the word is still being typed, and stays after a space. */
    @Test fun theWordBeingTypedGetsItsOwnEmojiAndNothingElse() {
        val h = MynaStripTiming.History()
        assertNull(MynaStripTiming.decide(m(1, last = "piz", typing = true), h).emoji)
        val done = m(1, typing = true, kw = "🍕")
        val d = MynaStripTiming.decide(done, h); h.commit(done, d)
        assertEquals("🍕", d.emoji)
        val spaced = m(1, kw = "🍕")
        assertEquals("🍕", MynaStripTiming.decide(spaced, h).emoji)
        // a mood or a meme never shows in the middle of a word
        val mid = m(5, last = "great", typing = true, clause = true, mood = "🙄", moodConf = 0.9f, meme = "t:S", memeConf = 0.95f)
        assertEquals(Layout.WORDS, MynaStripTiming.decide(mid, MynaStripTiming.History()).layout)
    }

    @Test fun aGrowingWordNeverKeepsTheShorterWordsEmoji() {
        val h = MynaStripTiming.History()
        val car = Moment(true, "car", false, 1, 1, 0, "🚗", 95, true); h.commit(car, MynaStripTiming.decide(car, h))
        val carr = Moment(true, "carr", false, 1, 1, 0)
        assertNull(MynaStripTiming.decide(carr, h).emoji); h.commit(carr, MynaStripTiming.decide(carr, h))
        val carrot = Moment(true, "carrot", false, 1, 1, 0, "🥕", 80)
        assertEquals("🥕", MynaStripTiming.decide(carrot, h).emoji)
        assertEquals("a word still being typed ignores nothing", 0, h.state(Kind.KEYWORD_EMOJI).ignoredInRow)
    }

    /** "bahut funny hai", "that was so good na": the mood counts whatever the last word is. */
    @Test fun aMoodShowsAfterAFunctionWord() {
        assertEquals("😂", MynaStripTiming.decide(m(3, last = "hai", clause = true, mood = "😂", moodConf = 0.8f), MynaStripTiming.History()).emoji)
    }

    @Test fun keywordNeedsTheBarAndLengthOrAFlag() {
        val h = MynaStripTiming.History()
        assertNull(MynaStripTiming.decide(m(4, kw = "🍕", kwScore = 40), h).emoji)
        assertNull(MynaStripTiming.decide(m(4, last = "cat", kw = "🐱"), h).emoji)
        val short = Moment(false, "cat", false, 4, 4, 0, "🐱", 95, true)
        assertEquals("🐱", MynaStripTiming.decide(short, h).emoji)
    }

    @Test fun moodOnlyAtAPauseWithThreeWordsAndConfidence() {
        val h = MynaStripTiming.History()
        assertNull("no pause", MynaStripTiming.decide(m(4, last = "great", mood = "🙄", moodConf = 0.9f), h).emoji)
        assertNull("too few words", MynaStripTiming.decide(m(2, last = "great", clause = true, mood = "🙄", moodConf = 0.9f), h).emoji)
        assertNull("not confident", MynaStripTiming.decide(m(4, last = "great", clause = true, mood = "🙄", moodConf = 0.55f), h).emoji)
        assertEquals("🙄", MynaStripTiming.decide(m(4, last = "great", clause = true, mood = "🙄", moodConf = 0.7f), h).emoji)
        // mood beats keyword at a pause
        assertEquals("🙄", MynaStripTiming.decide(m(4, last = "great", clause = true, kw = "👍", mood = "🙄", moodConf = 0.8f), h).emoji)
    }

    @Test fun pausePointsAreReadFromTheText() {
        val a = MynaStripMoment.read("bhai phir se late ho gaya, ", 0, "")
        assertFalse(a.typing); assertEquals("gaya", a.lastWord); assertTrue(a.clauseEnd); assertEquals(6, a.sentenceWords)
        val b = MynaStripMoment.read("bhai phir se late ", 0, "")
        assertFalse(b.clauseEnd); assertEquals("late", b.lastWord)
        val c = MynaStripMoment.read("that was so funny lol ", 0, "")
        assertTrue("a marker is a pause", c.clauseEnd)
        val d = MynaStripMoment.read("I want piz", 0, "")
        assertTrue(d.typing); assertNull(d.lastWord)
        val e = MynaStripMoment.read("Done. Next one ", 0, "")
        assertEquals(2, e.sentenceWords); assertEquals(5L, e.sentence); assertEquals(0L, e.previousSentence)
        val f = MynaStripMoment.read("Great!! ", 0, "")
        assertTrue(f.clauseEnd); assertEquals("great", f.lastWord)
    }

    @Test fun aMoodAtAPauseShowsRightAfterAKeywordEmoji() {
        val h = MynaStripTiming.History()
        val funny = m(2, last = "funny", kw = "😂"); h.commit(funny, MynaStripTiming.decide(funny, h))
        assertEquals("🤣", MynaStripTiming.decide(m(3, last = "hai", clause = true, mood = "🤣", moodConf = 0.7f), h).emoji)
    }

    @Test fun aPhraseHasItsOwnEmojiRightAfterItsFirstWord() {
        val h = MynaStripTiming.History()
        val happy = m(1, last = "happy", kw = "😊"); h.commit(happy, MynaStripTiming.decide(happy, h))
        assertEquals("🎂", MynaStripTiming.decide(m(2, last = "birthday", kw = "🎂").copy(keywordPhrase = true), h).emoji)
    }

    @Test fun anEmojiNotPickedIsOfferedAgainAtThePause() {
        val h = MynaStripTiming.History()
        val funny = m(2, last = "funny", kw = "😂"); h.commit(funny, MynaStripTiming.decide(funny, h))
        assertNull("not while typing", MynaStripTiming.decide(m(3, last = "hai", typing = true), h).emoji)
        assertEquals("😂", MynaStripTiming.decide(m(3, last = "hai", clause = true), h).emoji)
        assertNull("too long ago", MynaStripTiming.decide(m(6, last = "hai", clause = true), h).emoji)
        h.picked(Kind.KEYWORD_EMOJI, 0L)
        assertNull("picked", MynaStripTiming.decide(m(3, last = "hai", clause = true), h).emoji)
    }

    @Test fun emojiTwoWordsApartAndAtMostThreeInASentence() {
        val h = MynaStripTiming.History()
        fun offer(words: Int, sentence: Long = 0): String? {
            val mo = m(words, kw = "🍕$words", sentence = sentence)
            val d = MynaStripTiming.decide(mo, h); h.commit(mo, d)
            return d.emoji
        }
        assertEquals("🍕4", offer(4))
        assertEquals("the same moment again: no flicker", "🍕4", offer(4))
        assertNull("the next word is too close", offer(5))
        assertEquals("🍕6", offer(6))
        assertEquals("🍕8", offer(8))
        assertNull("three is enough for one sentence", offer(10))
        assertEquals("🍕12", offer(12, sentence = 40))
    }

    @Test fun memeIsRareOncePerSentenceNotInConsecutiveSentencesAndDismissedAfterTwoWords() {
        val h = MynaStripTiming.History()
        assertNull("0.84 is not enough", MynaStripTiming.decide(m(5, last = "great", clause = true, meme = "t:S", memeConf = 0.84f), h).memeKey)
        assertNull("needs a pause", MynaStripTiming.decide(m(5, last = "great", meme = "t:S", memeConf = 0.9f), h).memeKey)
        val a = m(5, last = "great", clause = true, meme = "t:S", memeConf = 0.9f, sentence = 10)
        val d = MynaStripTiming.decide(a, h); h.commit(a, d)
        assertEquals("t:S", d.memeKey)
        // stays while typing on one word (same key), gone after two
        val b = m(6, last = "yaar", clause = true, meme = "t:S", memeConf = 0.9f, sentence = 10)
        assertEquals("t:S", MynaStripTiming.decide(b, h).memeKey); h.commit(b, MynaStripTiming.decide(b, h))
        val c = m(7, last = "sach", clause = true, meme = "t:S", memeConf = 0.9f, sentence = 10)
        val dc = MynaStripTiming.decide(c, h); h.commit(c, dc)
        assertNull("typed past two words", dc.memeKey)
        // the next sentence is the consecutive one: no meme; the one after may
        val n = Moment(false, "birthday", false, 2, 9, 40, memeKey = "p:happy birthday", stockPhrase = true, stockPhraseWords = 2, previousSentence = 10)
        assertNull(MynaStripTiming.decide(n, h).memeKey)
        val n2 = Moment(false, "birthday", false, 2, 12, 60, memeKey = "p:happy birthday", stockPhrase = true, stockPhraseWords = 2, previousSentence = 40)
        assertEquals("p:happy birthday", MynaStripTiming.decide(n2, h).memeKey)
    }

    private fun ignoreOne(h: MynaStripTiming.History, n: Int, mood: Boolean = false): Boolean {
        val s = n * 100L
        val mo = if (mood) m(n * 6, last = "great", clause = true, sentenceWords = 4, sentence = s, mood = "🙄", moodConf = 0.61f)
            else m(n * 6, sentenceWords = 4, sentence = s, kw = "🍕", kwScore = MynaStripTiming.KEYWORD_MIN_SCORE)
        val d = MynaStripTiming.decide(mo, h); h.commit(mo, d)
        val after = m(n * 6 + 1, last = "and", sentence = s) // typed on without a tap
        h.commit(after, MynaStripTiming.decide(after, h))
        return d.emoji != null
    }

    /**
     * The owner's bug: "i never had a single gif/emoji suggestion". Ignored offers used to raise the bar for good. Now,
     * after 2,000 ignored offers of the weakest kind that is offered at all, offers still come, and the process may restart.
     */
    @Test fun neverGoesSilentHoweverLongItIsIgnored() {
        for (mood in listOf(false, true)) {
            var h = MynaStripTiming.History()
            var gap = 0
            var longest = 0
            var shown = 0
            for (n in 1..2000) {
                if (ignoreOne(h, n, mood)) { shown++; gap = 0 } else longest = maxOf(longest, ++gap)
                if (n % 50 == 0) h = MynaStripTiming.History().also { it.read(h.toLines()) }
            }
            assertTrue("longest silence $longest", longest <= MynaStripTiming.SUPPRESS_OPPORTUNITIES)
            assertTrue("shown $shown of 2000", shown >= 1200)
        }
    }

    @Test fun ignoringThinsOffersOutALittle() {
        val h = MynaStripTiming.History()
        repeat(MynaStripTiming.EMOJI_IGNORES_TO_SUPPRESS) { assertTrue(ignoreOne(h, it + 1)) }
        assertFalse(ignoreOne(h, 50))
    }

    @Test fun aPickRecoversAndAnUndonePickCountsAgainst() {
        val h = MynaStripTiming.History()
        h.state(Kind.MEME).apply { repeat(2) { /* two ignores */ } }
        h.picked(Kind.MEME, 1000)
        h.pickUndone(2500) // within 2 s
        assertEquals(1, h.state(Kind.MEME).ignoredInRow)
        h.picked(Kind.MEME, 5000)
        h.pickUndone(9000) // too late: not counted
        assertEquals(0, h.state(Kind.MEME).ignoredInRow)
    }

    @Test fun memesThinOutAfterAFewIgnores() {
        val h = MynaStripTiming.History()
        var w = 0
        var s = 0L
        repeat(MynaStripTiming.MEME_IGNORES_TO_SUPPRESS) {
            w += 10; s += 1000
            val mo = Moment(false, "birthday", false, 2, w, s, memeKey = "p:hb", stockPhrase = true, stockPhraseWords = 2, previousSentence = s - 500)
            val d = MynaStripTiming.decide(mo, h); h.commit(mo, d)
            assertEquals("p:hb", d.memeKey)
            val past = Moment(false, "and", false, 4, w + 2, s, previousSentence = s - 500)
            h.commit(past, MynaStripTiming.decide(past, h))
        }
        assertTrue(h.state(Kind.MEME).suppressedFor > 0)
    }

    @Test fun backOffSurvivesARoundTripAndHoldsNoWords() {
        val h = MynaStripTiming.History()
        h.state(Kind.MOOD_EMOJI).apply { }
        val lines = h.toLines()
        assertTrue(lines.all { it.matches(Regex("[A-Z_]+=[0-9,]+")) })
        val back = MynaStripTiming.History().also { it.read(lines + "garbage" + "MEME=x,y") }
        assertEquals(h.toLines(), back.toLines())
    }

    // ---- a chat app empties the same box after Send (QA-device-4)

    @Test fun anEmptiedBoxStartsANewMessage() {
        assertTrue(MynaStripMoment.startsMessage("", ""))
        assertTrue(MynaStripMoment.startsMessage("hap", "hap"))
        assertTrue(MynaStripMoment.startsMessage("  ", ""))
        assertFalse(MynaStripMoment.startsMessage("happy ", ""))
        assertFalse(MynaStripMoment.startsMessage("ok see you. hap", "hap"))
    }

    @Test fun theNextMessageInTheSameBoxCanGetAMemeAgain() {
        val h = MynaStripTiming.History()
        val first = m(2, last = "birthday", meme = "happy birthday", stock = true, sentence = 0)
        h.commit(first, MynaStripTiming.decide(first, h))
        h.picked(Kind.MEME, 0L)
        // the box was cleared by Send and the same words typed: sentence 0 again
        val again = m(2, last = "birthday", meme = "happy birthday", stock = true, sentence = 0)
        assertEquals(Layout.WORDS, MynaStripTiming.decide(again, h).layout) // what the field remembered (the defect)
        h.newField() // MynaMemeStrip.newMessage on the emptied box
        assertEquals(Layout.MEME, MynaStripTiming.decide(again, h).layout)
    }
}
