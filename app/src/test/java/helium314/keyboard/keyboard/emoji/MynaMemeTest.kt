// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.text.InputType
import helium314.keyboard.keyboard.clipboard.ClipboardHistoryView
import helium314.keyboard.keyboard.clipboard.ClipboardHistoryView.Page
import helium314.keyboard.latin.MynaToolRow
import helium314.keyboard.latin.MynaTopButton
import helium314.keyboard.latin.suggestions.MynaTone.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.math.abs

/** Myna: Meme Finder's pure parts: angles, taste, the dock tray's maths, the library's bounds, the gate, the top row. */
class MynaMemeTest {
    private val t = MynaMemeAngles

    // ---------------------------------------------------------------- angles

    @Test fun englishAndHinglishMessagesGiveTableAngles() {
        val hinglish = t.derive(t.tokens("bhai phir se late ho gaya, great"), Tone.SARCASTIC, listOf("bollywood"))
        assertEquals(listOf("late again", "sarcastic clap", "bollywood sarcastic"), hinglish.map { it.words })
        val english = t.derive(t.tokens("Exam tomorrow and I haven't slept"), Tone.SAD, emptyList())
        assertEquals(listOf("exam", "sad crying"), english.map { it.words })
        val code = t.derive(t.tokens("the code finally works"), null, emptyList())
        assertEquals(listOf("coding", "finally success", "it works celebration"), code.map { it.words })
        assertTrue(t.derive(t.tokens("ok"), null, emptyList()).isEmpty())
    }

    @Test fun nothingTypedButTableWordsEverLeaves() {
        val vocab = t.vocabulary()
        val messages = listOf("Rohan bhai 9876543210 pe call kar late ho gaya", "Priya's birthday party at 7, happy birthday!",
            "kabir@okbank paisa bhej de yaar, broke hu", "My PIN is 4521 and the code is broken again lol",
            "Sharma ji ka beta exam me 98 laya", "kya baat hai Kavya, congrats!!")
        for (msg in messages) for (tone in listOf(null) + Tone.entries) {
            for (a in t.derive(t.tokens(msg), tone, listOf("bollywood", "cricket", "cats"))) {
                for (w in a.words.split(' ')) assertTrue("'$w' (from \"$msg\") is not a table word", w in vocab)
                for (secret in listOf("rohan", "9876543210", "priya", "kabir", "4521", "sharma", "kavya", "98")) assertFalse(a.words.contains(secret))
            }
        }
    }

    @Test fun describeKeepsTheSubmittedSearchAndAddsTableRewrites() {
        val d = t.describe("when the code finally works", null, listOf("the office"))
        assertEquals("when the code finally works", d[0].words)
        assertEquals(MynaMemeAngles.Source.DESCRIBED, d[0].source)
        assertEquals(3, d.size)
        assertTrue(d.drop(1).all { a -> a.words.split(' ').all { it in t.vocabulary() } })
    }

    @Test fun changingTheMoodRewritesOnlyMoodAndTaste() {
        val a = t.derive(t.tokens("phir se late"), Tone.SARCASTIC, listOf("bollywood"))
        val b = t.remood(a, Tone.JOKING, listOf("bollywood"))
        assertEquals(listOf("late again", "lol", "bollywood funny"), b.map { it.words })
        assertEquals(listOf("late again"), t.remood(a, null, emptyList()).map { it.words })
    }

    @Test fun kindsComeFromTitleAndSearch() {
        assertEquals(listOf("bollywood"), t.kindsOf("Babu Rao facepalm", null))
        assertEquals(listOf("the office"), t.kindsOf("Michael Scott no", "late again"))
        assertEquals(listOf("cats"), t.kindsOf("vibing", "cat"))
        assertEquals(listOf(MynaMemeAngles.REACTION_KIND), t.kindsOf("slow clap", "sarcastic clap"))
    }

    // ---------------------------------------------------------------- taste

    @Test fun tasteLearnsKindsPerMoodAndSeedsTheAngles() {
        val taste = MynaMemeTaste()
        assertTrue(taste.topKinds("SARCASTIC").isEmpty())
        taste.record(listOf("bollywood"), "SARCASTIC")
        taste.record(listOf("bollywood"), "SARCASTIC")
        taste.record(listOf("cricket"), "CELEBRATING")
        assertEquals(listOf("bollywood"), taste.topKinds("SARCASTIC"))
        assertEquals("cricket", taste.topKinds("CELEBRATING").first())
        val angles = t.derive(t.tokens("great, late again"), Tone.SARCASTIC, taste.topKinds("SARCASTIC"))
        assertTrue(angles.any { it.words == "bollywood sarcastic" })
    }

    @Test fun lessLikeThisDownWeightsAndHides() {
        val taste = MynaMemeTaste()
        repeat(2) { taste.record(listOf("the office"), "JOKING") }
        taste.record(listOf("anime"), "JOKING", 1.8f)
        assertEquals("the office", taste.topKinds("JOKING").first())
        taste.lessLike("m1", listOf("the office"))
        assertEquals("anime", taste.topKinds("JOKING").first())
        assertTrue(taste.isHidden("m1"))
        val items = listOf("m1" to "the office", "m2" to "reaction", "m3" to "anime")
        assertEquals(listOf("m3", "m2"), taste.rerank(items, "JOKING", { it.first }, { listOf(it.second) }).map { it.first })
        taste.forget("anime")
        assertTrue("anime" !in taste.row())
    }

    @Test fun tasteRoundTripIsBoundedAndHoldsOnlyTableWords() {
        val taste = MynaMemeTaste()
        taste.record(listOf("bollywood", "not-a-kind"), "SAD")
        repeat(300) { taste.lessLike("id$it", listOf("cats")) }
        val lines = taste.toLines()
        assertTrue(lines.count { it.startsWith("h\t") } <= MynaMemeTaste.MAX_HIDDEN)
        assertTrue(lines.none { "not-a-kind" in it })
        val back = MynaMemeTaste().apply { load(lines + "c\tSAD\tevil\t9" + "junk") }
        assertEquals(taste.toLines().sorted(), back.toLines().sorted())
        back.clear()
        assertTrue(back.isEmpty())
    }

    // ---------------------------------------------------------------- the dock tray

    @Test fun dockScaleIsPeakedMonotoneBoundedAndContinuous() {
        assertEquals(1.6f, MynaMemeDock.scaleAt(0f), 1e-4f)
        assertEquals(1.25f, MynaMemeDock.scaleAt(1f), 1e-3f)
        assertEquals(MynaMemeDock.scaleAt(-0.7f), MynaMemeDock.scaleAt(0.7f), 1e-6f)
        var prev = MynaMemeDock.scaleAt(0f)
        var d = 0.01f
        while (d < 6f) {
            val s = MynaMemeDock.scaleAt(d)
            assertTrue("monotone at $d", s <= prev)
            assertTrue("bounded at $d", s in 1f..1.6f)
            assertTrue("continuous at $d", abs(s - prev) < 0.02f)
            prev = s
            d += 0.01f
        }
        assertTrue(MynaMemeDock.scaleAt(4f) < 1.01f)
    }

    @Test fun dockFollowsSmoothly() {
        var s = 1f
        repeat(3) { s = MynaMemeDock.follow(s, 1.6f, 16f) }
        assertTrue(s > 1.2f && s < 1.6f)
        repeat(60) { s = MynaMemeDock.follow(s, 1.6f, 16f) }
        assertEquals(1.6f, s, 0.001f)
        assertEquals(1.3f, MynaMemeDock.follow(1.3f, 1.6f, 0f), 0f)
    }

    @Test fun dockHitTestingWithMoreAndCancelMargins() {
        // 5 memes then More, 50 px apart from x = 40; the pill from y 100 to 144; margin 48
        fun hit(x: Float, y: Float) = MynaMemeDock.hit(x, y, 40f, 50f, 5, 100f, 144f, 48f)
        assertEquals(MynaMemeDock.Hit.Item(0), hit(41f, 120f))
        assertEquals(MynaMemeDock.Hit.Item(2), hit(160f, 120f))
        assertEquals(MynaMemeDock.Hit.Item(4), hit(289f, 120f))
        assertEquals(MynaMemeDock.Hit.More, hit(291f, 120f))
        assertEquals(MynaMemeDock.Hit.More, hit(800f, 120f)) // overshooting the end: still More
        assertEquals(MynaMemeDock.Hit.Cancel, hit(0f, 120f)) // left of the first is the ×: lifting there cancels (REVIEW-5 M1)
        assertEquals(MynaMemeDock.Hit.Cancel, hit(39f, 120f))
        assertEquals(MynaMemeDock.Hit.Item(1), hit(100f, 100f - 47f)) // inside the margin above
        assertEquals(MynaMemeDock.Hit.Cancel, hit(100f, 100f - 49f))
        assertEquals(MynaMemeDock.Hit.Cancel, hit(100f, 144f + 49f))
        assertEquals(0f, MynaMemeDock.distance(2, 165f, 40f, 50f), 1e-6f)
    }

    // ---------------------------------------------------------------- library

    private fun gif(id: String) = MynaGifItem(id, "Title $id", "https://static.klipy.com/p/$id.webp", null, 100, 100,
        "https://static.klipy.com/g/$id.gif", 1000, null, null)

    @Test fun libraryKeepsFavouritesLongestAndStaysUnderItsBounds() {
        val dir = Files.createTempDirectory("memes").toFile()
        val lib = MynaMemeLibrary(dir)
        lib.add(gif("fav"), listOf("bollywood", "late again"), "SARCASTIC", favourite = true, previewBytes = ByteArray(1000), now = 1)
        for (i in 0 until 70) lib.add(gif("r$i"), listOf("lol"), null, favourite = false, previewBytes = ByteArray(1000), now = 10L + i)
        assertEquals(MynaMemeLibrary.MAX_ITEMS, lib.all().size)
        assertTrue(lib.isFavourite("fav"))
        assertEquals("fav", lib.match(listOf("late again")).single().item.id)
        assertEquals("fav", lib.match(listOf("SARCASTIC")).first().item.id)
        assertTrue(lib.match(listOf("lol")).isNotEmpty())
        assertTrue(lib.match(listOf("nothing")).isEmpty())
        // a fresh object reads it back
        val again = MynaMemeLibrary(dir)
        assertEquals(lib.all().map { it.item.id }, again.all().map { it.item.id })
        assertTrue(again.preview(again.all().first { it.item.id == "fav" }) != null)
        again.clear()
        assertFalse(dir.exists())
    }

    @Test fun evictionByBytesDropsOldestNonFavouritesFirst() {
        val e = { id: String, fav: Boolean, t: Long -> MynaMemeLibrary.Entry(gif(id), emptyList(), null, fav, t) }
        val entries = listOf(e("a", true, 1), e("b", false, 2), e("c", false, 3))
        val sizes = mapOf("a" to 400L, "b" to 400L, "c" to 400L)
        assertEquals(listOf("b"), MynaMemeLibrary.evict(entries, sizes, 60, 800))
        assertEquals(listOf("b", "c"), MynaMemeLibrary.evict(entries, sizes, 1, 10_000))
    }

    // ---------------------------------------------------------------- LOCAL vs LIVE at the gate

    @Test fun liveRequestsOnlyWithTheSwitchAndNeverWhileTyping() {
        val g = MynaGifGate
        val c = MynaGifGate.Cause.LIVE_SUGGESTION
        assertFalse("LOCAL (switch off): nothing is sent while typing", g.mayRequest(true, true, true, c, liveOn = false))
        assertFalse(g.mayRequest(true, true, true, MynaGifGate.Cause.TYPING, liveOn = true))
        assertFalse(g.mayRequest(true, true, true, MynaGifGate.Cause.SUGGESTION_UPDATE, liveOn = true))
        assertFalse(g.mayRequest(true, true, false, c, liveOn = true)) // a private field
        assertFalse(g.mayRequest(false, true, true, c, liveOn = true)) // the feature off
        assertFalse(g.mayRequest(true, false, true, c, liveOn = true)) // no key
        assertTrue(g.mayRequest(true, true, true, c, liveOn = true))
        assertFalse("incognito", g.fieldAllows(InputType.TYPE_CLASS_TEXT, false, incognito = true))
        assertTrue("on with GIFs (2.7.1); GIFs themselves stay off until switched on", MynaMemeFinder.DEFAULT_LIVE && !MynaGif.DEFAULT_GIFS)
    }

    // ---------------------------------------------------------------- the top row and the two panels

    @Test fun topRowPerFieldType() {
        fun row(type: Int, password: Boolean = false, incognito: Boolean = false) =
            MynaToolRow.compose(MynaGifGate.fieldAllows(type, password, incognito), vaultAllowed = true)
        val text = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        assertEquals(listOf(MynaTopButton.MEME_FINDER, MynaTopButton.CLIPBOARD, MynaTopButton.VAULT), row(text))
        for (r in listOf(row(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, password = true),
                row(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS),
                row(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI), row(InputType.TYPE_CLASS_NUMBER),
                row(text, incognito = true)))
            assertEquals("no Meme Finder there", listOf(MynaTopButton.CLIPBOARD, MynaTopButton.VAULT), r)
        assertEquals(listOf(MynaTopButton.CLIPBOARD), MynaToolRow.compose(false, vaultAllowed = false))
        // five evenly spaced: menu at 24dp, bird at width - 24dp, the three at the quarters
        assertEquals(listOf(114, 205, 296), (0..2).map { MynaToolRow.slotCentre(it, 411, 24) })
    }

    @Test fun clipboardPanelHasNoVaultTabAndTheVaultPanelOnlyTheVault() {
        assertEquals(listOf(Page.TEXT, Page.SCREENSHOTS, Page.DICTATIONS), ClipboardHistoryView.pagesFor(vault = false, showsVoice = true))
        assertEquals(listOf(Page.TEXT, Page.SCREENSHOTS), ClipboardHistoryView.pagesFor(vault = false, showsVoice = false))
        assertEquals(listOf(Page.VAULT), ClipboardHistoryView.pagesFor(vault = true, showsVoice = true))
        assertNull("the clipboard button never opens the Vault", ClipboardHistoryView.chosenPage(null, Page.VAULT, clipboardOnly = true))
        assertEquals(Page.VAULT, ClipboardHistoryView.chosenPage(Page.VAULT, null, clipboardOnly = false))
        assertEquals(Page.DICTATIONS, ClipboardHistoryView.chosenPage(Page.DICTATIONS, Page.VAULT, clipboardOnly = true))
    }
}
