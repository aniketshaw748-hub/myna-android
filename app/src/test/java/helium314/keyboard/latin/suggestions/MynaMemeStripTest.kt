// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import android.app.Activity
import helium314.keyboard.keyboard.emoji.MynaGif
import helium314.keyboard.keyboard.emoji.MynaGifGate
import helium314.keyboard.keyboard.emoji.MynaGifItem
import helium314.keyboard.keyboard.emoji.MynaMemeAngles
import helium314.keyboard.keyboard.emoji.MynaMemeFinder
import helium314.keyboard.latin.utils.prefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/**
 * Myna: the strip's meme (MynaMemeStrip): what its search words can be (never a typed word), LOCAL offers from the
 * memes on the phone, the GIF chip when nothing saved fits, and LOCAL vs LIVE at the gate.
 */
@RunWith(RobolectricTestRunner::class)
class MynaMemeStripTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun tone(t: MynaTone.Tone, c: Float = 0.9f) = MynaTone.Result(t, c, 6, emptySet(), FloatArray(MynaTone.Tone.entries.size))
    private fun gif(id: String) = MynaGifItem(id, "Title $id", "https://static.klipy.com/p/$id.webp", null, 100, 100,
        "https://static.klipy.com/g/$id.gif", 1000, null, null)

    @After fun tearDown() {
        MynaMemeStrip.setOffer(null, null, 0)
        MynaMemeFinder.library(activity).clear()
        activity.prefs().edit().clear().apply()
    }

    /** Owner's rule 7: the derived search words come only from the tables, never from names, numbers or other typed words. */
    @Test fun stripSearchWordsAreOnlyTableWords() {
        val vocab = MynaMemeAngles.vocabulary()
        val secrets = listOf("rohan", "9876543210", "priya", "kabir", "4521", "sharma", "kavya", "98", "okbank", "zxqv")
        val messages = listOf("Rohan bhai 9876543210 pe call kar, late ho gaya lol", "Priya's birthday party at 7, happy birthday!",
            "kabir@okbank paisa bhej de yaar, broke hu", "My PIN is 4521 and the code is broken again lol",
            "Sharma ji ka beta exam me 98 laya", "kya baat hai Kavya, congrats!!", "zxqv zxqv zxqv")
        for (msg in messages) for (t in MynaTone.Tone.entries) {
            val tokens = MynaMemeAngles.tokens(msg)
            // the trigger words the emoji ranking hands over are the message's own last words: the worst case
            val triggers = tokens.takeLast(3).indices.map { tokens.takeLast(3).drop(it).joinToString(" ") }
            val c = MynaMemeStrip.candidate(triggers, tone(t), tokens, listOf("bollywood", "cricket")) ?: continue
            for (a in listOf(c.angle) + c.alternatives) {
                for (w in a.words.split(' ')) assertTrue("'$w' from \"$msg\" is not a table word", w in vocab)
                for (s in secrets) assertFalse("\"${a.words}\" holds '$s'", a.words.split(' ').contains(s))
            }
        }
    }

    @Test fun aStockPhraseOrAConfidentMoodMakesACandidate() {
        val hb = MynaMemeStrip.candidate(listOf("happy birthday", "birthday"), null, MynaMemeAngles.tokens("happy birthday"), emptyList())
        assertNotNull(hb); assertTrue(hb!!.stockPhrase); assertEquals("happy birthday", hb.angle.words)
        assertNull("no mood, no phrase: nothing", MynaMemeStrip.candidate(listOf("going"), null, listOf("going"), emptyList()))
        val late = MynaMemeStrip.candidate(listOf("great"), tone(MynaTone.Tone.SARCASTIC), MynaMemeAngles.tokens("phir se late, great"), emptyList())
        assertEquals("late again", late!!.angle.words)
        assertFalse(late.stockPhrase)
    }

    @Test fun localOfferComesFromThePhoneElseTheChip() {
        val lib = MynaMemeFinder.library(activity)
        lib.clear()
        val c = MynaMemeStrip.candidate(listOf("great"), tone(MynaTone.Tone.SARCASTIC), MynaMemeAngles.tokens("phir se late, great"), emptyList())!!
        MynaMemeStrip.setOffer(activity, c, 1)
        assertNull("nothing saved fits: the GIF chip (loads only on a tap)", MynaMemeStrip.offer!!.shown)
        assertTrue(MynaMemeStrip.cellWidthDp() in MynaMemeStrip.CHIP_MIN_DP..MynaMemeStrip.CHIP_MAX_DP)
        lib.add(gif("saved"), listOf("late again", "SARCASTIC"), "SARCASTIC", favourite = true, previewBytes = ByteArray(10))
        MynaMemeStrip.setOffer(null, null, 0)
        MynaMemeStrip.setOffer(activity, c, 2)
        assertEquals("saved", MynaMemeStrip.offer!!.shown!!.id)
        assertEquals(MynaStripSlots.MEME_CELL_DP, MynaMemeStrip.cellWidthDp())
        assertEquals(listOf("saved"), MynaMemeStrip.offer!!.trayItems().map { it.id })
    }

    @Test fun localByDefaultLiveOnlyWithItsSwitch() {
        assertFalse(MynaMemeFinder.live(activity))
        assertFalse("feature off by default: nothing at all", MynaGif.mayRequest(activity, MynaGifGate.Cause.LIVE_SUGGESTION))
        activity.prefs().edit().putBoolean(MynaGif.PREF_GIFS, true).apply()
        // the switch off (LOCAL): a typing-time request is refused even with the feature on
        assertFalse(MynaGifGate.mayRequest(true, true, true, MynaGifGate.Cause.LIVE_SUGGESTION, liveOn = MynaMemeFinder.live(activity)))
        activity.prefs().edit().putBoolean(MynaMemeFinder.PREF_LIVE, true).apply()
        assertTrue(MynaMemeFinder.live(activity))
        assertTrue(MynaGifGate.mayRequest(true, true, true, MynaGifGate.Cause.LIVE_SUGGESTION, liveOn = MynaMemeFinder.live(activity)))
        // never in a private field, whatever the switches
        assertFalse(MynaGifGate.mayRequest(true, true, fieldAllowed = false, cause = MynaGifGate.Cause.LIVE_SUGGESTION, liveOn = true))
    }

    @Test fun tasteLearnsOnlyWhereLearningIsAllowed() {
        assertTrue(MynaMemeFinder.mayLearn(incognito = false, password = false, noLearning = false, personalised = true))
        assertFalse(MynaMemeFinder.mayLearn(incognito = true, password = false, noLearning = false, personalised = true))
        assertFalse(MynaMemeFinder.mayLearn(incognito = false, password = true, noLearning = false, personalised = true))
        assertFalse(MynaMemeFinder.mayLearn(incognito = false, password = false, noLearning = true, personalised = true))
        assertFalse(MynaMemeFinder.mayLearn(incognito = false, password = false, noLearning = false, personalised = false))
    }
}
