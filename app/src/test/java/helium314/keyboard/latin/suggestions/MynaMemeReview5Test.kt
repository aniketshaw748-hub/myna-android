// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import android.content.Context
import android.view.inputmethod.EditorInfo
import helium314.keyboard.keyboard.emoji.MynaGifGate
import helium314.keyboard.keyboard.emoji.MynaGifInsert
import helium314.keyboard.keyboard.emoji.MynaGifItem
import helium314.keyboard.keyboard.emoji.MynaMemeAngles
import helium314.keyboard.keyboard.emoji.MynaMemeFinder
import helium314.keyboard.keyboard.emoji.MynaMemePreview
import helium314.keyboard.latin.suggestions.MynaStripTiming.Layout
import helium314.keyboard.latin.suggestions.MynaStripTiming.Moment
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Myna: the fixes for REVIEW-5 (the Meme Finder round) on the strip meme, with what can be tested off the device. */
@RunWith(RobolectricTestRunner::class)
class MynaMemeReview5Test {
    private fun gif(id: String) = MynaGifItem(id, "Title $id", "https://static.klipy.com/p/$id.webp", null, 100, 100,
        "https://static.klipy.com/g/$id.gif", 1000, null, null)

    // M2: a drag that starts on the cell is not a tap
    @Test fun aTapMustStayInsideTheCellAndNeverSlip() {
        assertTrue(MynaMemeStrip.tapCounts(false, 10f, 10f, 100f, 48f))
        assertFalse(MynaMemeStrip.tapCounts(true, 10f, 10f, 100f, 48f)) // moved past the slop
        assertFalse(MynaMemeStrip.tapCounts(false, 10f, -30f, 100f, 48f)) // lifted above the strip
        assertFalse(MynaMemeStrip.tapCounts(false, 120f, 10f, 100f, 48f))
    }

    // M3: one send at a time
    @Test fun aSecondTapWhileSendingIsDropped() {
        MynaMemeStrip.newField()
        assertTrue(MynaMemeStrip.beginSend("a"))
        assertFalse(MynaMemeStrip.beginSend("a"))
        assertFalse(MynaMemeStrip.beginSend("b"))
        MynaMemeStrip.endSend("a")
        assertTrue(MynaMemeStrip.beginSend("b"))
        MynaMemeStrip.endSend("b")
    }

    // minor 2: the meme goes only into the box the tap or hold began in
    @Test fun theSendIsTiedToTheFieldItBeganIn() {
        val a = EditorInfo(); val b = EditorInfo()
        assertTrue(MynaMemeStrip.sameField(a, a))
        assertFalse(MynaMemeStrip.sameField(a, b))
        assertFalse(MynaMemeStrip.sameField(null, a))
    }

    // M4: the Sent pill keeps its cell while it is due
    @Test fun theSentPillIsLiveForItsSeconds() {
        MynaMemeStrip.sent = MynaMemeStrip.Sent(gif("s"), null, until = 5_000L)
        assertTrue(MynaMemeStrip.sentLive(now = 4_999L))
        assertFalse(MynaMemeStrip.sentLive(now = 5_000L))
        MynaMemeStrip.sent = null
        assertFalse(MynaMemeStrip.sentLive(now = 0L))
    }

    // M5: deciding records nothing; only what was shown is committed
    @Test fun anOfferThatWasNeverShownSpendsNothing() {
        MynaMemeStrip.newField()
        val m0 = Moment(false, "birthday", false, 2, 2, 0, memeKey = "p:happy birthday", stockPhrase = true, stockPhraseWords = 2)
        assertEquals(Layout.MEME, MynaMemeStrip.decide(m0).layout)
        // not shown (the slot was taken): committed as WORDS; the next sentence may still have its meme
        MynaMemeStrip.commit(m0, MynaStripTiming.Decision.WORDS)
        val m1 = m0.copy(wordsTyped = 4, sentence = 15, previousSentence = 0)
        assertEquals(Layout.MEME, MynaMemeStrip.decide(m1).layout)
        // shown: then the consecutive sentence gets none
        MynaMemeStrip.commit(m1, MynaStripTiming.decide(m1, MynaStripTiming.History()))
        assertEquals(Layout.WORDS, MynaMemeStrip.decide(m1.copy(wordsTyped = 6, sentence = 30, previousSentence = 15)).layout)
        MynaMemeStrip.newField()
    }

    // M6: only real stock phrases, and only at a pause point
    @Test fun reactionWordsAreNotStockPhrases() {
        for (w in listOf("haan", "nahi", "arre", "hey", "yes", "wow", "amazing", "sorry", "party", "seriously", "bye", "lol"))
            assertNull(MynaMemeStrip.candidate(listOf(w), null, MynaMemeAngles.tokens(w), emptyList()), w)
        val hb = MynaMemeStrip.candidate(listOf("birthday", "happy birthday"), null, MynaMemeAngles.tokens("happy birthday"), emptyList())!!
        assertTrue(hb.stockPhrase)
        assertEquals(2, hb.phraseWords)
    }

    @Test fun aStockPhraseNeedsAPausePoint() {
        val h = MynaStripTiming.History()
        fun m(sentenceWords: Int, clause: Boolean) = Moment(false, "birthday", clause, sentenceWords, sentenceWords, 0,
            memeKey = "p:happy birthday", stockPhrase = true, stockPhraseWords = 2)
        assertEquals(Layout.MEME, MynaStripTiming.decide(m(2, false), h).layout) // "Happy birthday " alone
        assertEquals(Layout.MEME, MynaStripTiming.decide(m(5, true), h).layout)  // "..., happy birthday!"
        assertEquals(Layout.WORDS, MynaStripTiming.decide(m(5, false), h).layout) // mid-sentence
    }

    // minor 1: Undo only when exactly one picture was added and nothing else changed
    @Test fun undoIsOfferedOnlyForExactlyOurPicture() {
        val o = '\uFFFC'
        assertTrue(MynaGifInsert.insertedOneObject("hi ", "hi $o", 64))
        assertFalse(MynaGifInsert.insertedOneObject("hi ", "hi", 64)) // nothing in the box
        assertFalse(MynaGifInsert.insertedOneObject("hi $o", "hi $o", 64)) // the user's own picture was already there
        assertFalse(MynaGifInsert.insertedOneObject("hi ", "ho $o", 64)) // the text changed too
        val full = "x".repeat(63) + "y"
        assertTrue(MynaGifInsert.insertedOneObject(full, full.drop(1) + o, 64)) // a full window shifts by one
        assertFalse(MynaGifInsert.insertedOneObject(full, full.dropLast(1) + o, 64))
        assertFalse(MynaGifInsert.insertedOneObject(null, "$o", 64))
    }

    // minor 8: a typed "Describe a meme" query is never a tag on disk
    @Test fun aDescribedQueryIsNotKeptAsATag() {
        val described = MynaMemeAngles.Angle("my boss at 9 pm", MynaMemeAngles.Source.DESCRIBED, null)
        assertFalse("my boss at 9 pm" in MynaMemeFinder.tagsFor(listOf("office"), described))
        val topic = MynaMemeAngles.Angle("late again", MynaMemeAngles.Source.TOPIC, null)
        assertTrue("late again" in MynaMemeFinder.tagsFor(listOf("office"), topic))
    }

    // the strip's LOCAL preview never reaches the network
    @Test fun aLocalPreviewNeverFetches() {
        val c: Context = RuntimeEnvironment.getApplication()
        val bytes = MynaMemePreview.bytes(c, gif("never-seen"), null, fetch = { _, _ -> fail("LOCAL asked the network") })
        assertNull(bytes)
        var asked: MynaGifGate.Cause? = null
        MynaMemePreview.bytes(c, gif("results"), MynaGifGate.Cause.SHOWING_RESULTS, fetch = { _, why -> asked = why; ByteArray(1) })
        assertEquals(MynaGifGate.Cause.SHOWING_RESULTS, asked)
    }
}
