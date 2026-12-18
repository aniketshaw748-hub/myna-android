// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.MynaStripMode
import helium314.keyboard.latin.suggestions.MynaStripMode.Mode
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.suggestions.SuggestionStripView
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Myna 2.6.1: the top row shows the buttons OR the words, never both (the owner's phone, 2.6.0: in an empty box the
 * five buttons and the predicted words were drawn together until the next tap; reproduced on the emulator after a
 * round trip through the emoji panel). Drives the real SuggestionStripView through the paths that show words.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    ShadowKeyboardSwitcher::class,
    ShadowHandler::class,
    ShadowFacilitator2::class,
])
class MynaStripModeTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val d get() = activity.resources.displayMetrics.density
    private var boxEmpty = true

    // ---------------------------------------------------------------- the rule (pure)

    @Test fun theRule() {
        fun dec(menu: Boolean = false, chip: Boolean = false, words: Boolean = true, empty: Boolean = false, clip: Boolean = false,
                menuKey: Boolean = true, visible: Boolean = true, toolbar: Boolean = false) =
            MynaStripMode.decide(menuKey, visible, toolbar, clip, menu, chip, words, empty)
        assertEquals(Mode.TOOLS, dec(words = false))                 // nothing to suggest
        assertEquals(Mode.TOOLS, dec(empty = true))                  // an empty box, even with predictions
        assertEquals(Mode.WORDS, dec())                              // something typed
        assertEquals(Mode.TOOLS, dec(menu = true))                   // the menu is open
        assertEquals(Mode.WORDS, dec(chip = true, empty = true))     // a clipboard chip
        assertEquals(Mode.CLIPBOARD, dec(clip = true, empty = true)) // the clipboard's toggle
        assertEquals(Mode.WORDS, dec(menuKey = false, words = false))// HeliBoard's own toolbar modes
        assertEquals(Mode.WORDS, dec(visible = false, words = false))
        for (t in listOf(0f, 0.3f, 0.5f, 0.9f, 1f)) {
            val (a, b) = MynaStripMode.crossfade(0f, 1f, t)
            assertEquals(1f, a + b, 1e-5f)
        }
    }

    // ---------------------------------------------------------------- the real view

    private fun info(w: String, kind: Int) = SuggestedWordInfo(w, "", 100, kind, Dictionary.DICTIONARY_USER_TYPED, 0, 0)
    private fun predictions(vararg w: String) = SuggestedWords(ArrayList(w.map { info(it, SuggestedWordInfo.KIND_PREDICTION) }), null, null,
        false, false, false, InputStyle.PREDICTION, 0)
    private fun typing(typed: String, vararg w: String): SuggestedWords {
        val t = info(typed, SuggestedWordInfo.KIND_TYPED)
        return SuggestedWords(ArrayList(listOf(t) + w.map { info(it, SuggestedWordInfo.KIND_CORRECTION) }), null, t,
            true, false, false, InputStyle.TYPING, 0)
    }

    private fun build(): SuggestionStripView {
        val ctx = ContextThemeWrapper(latinIME, KeyboardTheme.getKeyboardTheme(latinIME).mStyleId)
        val strip = SuggestionStripView(ctx, null)
        strip.boxEmptyForTest = { boxEmpty }
        activity.setContentView(FrameLayout(activity).apply { addView(strip, FrameLayout.LayoutParams((411 * d).toInt(), (48 * d).toInt())) })
        settle()
        return strip
    }

    private fun layout(strip: SuggestionStripView) {
        val root = strip.parent as View
        root.measure(View.MeasureSpec.makeMeasureSpec((411 * d).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((48 * d).toInt(), View.MeasureSpec.EXACTLY))
        root.layout(0, 0, (411 * d).toInt(), (48 * d).toInt())
    }

    /** Lets the 120 ms crossfade run, checking every frame that the two layers never add up to more than one. */
    private fun settle(strip: SuggestionStripView? = null) {
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (strip != null) {
                val t = tools(strip)
                val w = words(strip)
                if (t.visibility == View.VISIBLE && w.isShown) assertTrue(t.alpha + w.alpha <= 1.001f, "frame: buttons ${t.alpha} + words ${w.alpha}")
            }
        }
        strip?.let { layout(it) }
    }

    private fun tools(strip: SuggestionStripView): View =
        (0 until strip.childCount).map { strip.getChildAt(it) }.first { it is MynaToolRow }
    private fun words(strip: SuggestionStripView): ViewGroup = strip.findViewById(R.id.suggestions_strip)

    private fun toolsShown(strip: SuggestionStripView) = tools(strip).let { it.visibility == View.VISIBLE && it.alpha > 0.01f }
    private fun wordsShown(strip: SuggestionStripView): Boolean {
        val w = words(strip)
        return w.isShown && w.alpha > 0.01f && (0 until w.childCount).any { (w.getChildAt(it) as? TextView)?.text?.isNotEmpty() == true }
    }

    /** One layer only, and nothing visible of one layer lies under a visible part of the other. */
    private fun assertOneLayer(strip: SuggestionStripView, expect: Mode, what: String) {
        assertEquals(expect, strip.mynaStripModeNow, what)
        val t = toolsShown(strip)
        val w = wordsShown(strip)
        assertFalse(t && w, "$what: the buttons and the words are both visible")
        if (expect == Mode.TOOLS) assertTrue(t && !w, "$what: expected the buttons")
        if (expect == Mode.WORDS) assertTrue(w && !t, "$what: expected the words")
        if (t || w) {
            val buttons = (tools(strip) as ViewGroup).let { g -> (0 until g.childCount).map { g.getChildAt(it) }.filter { it.visibility == View.VISIBLE && t } }
            val wordViews = words(strip).let { g -> (0 until g.childCount).map { g.getChildAt(it) }.filter { w && it is TextView && it.text.isNotEmpty() } }
            for (b in buttons) for (v in wordViews) {
                val rb = Rect().also { b.getGlobalVisibleRect(it) }
                val rv = Rect().also { v.getGlobalVisibleRect(it) }
                assertFalse(Rect.intersects(rb, rv), "$what: a button and the word '${(v as TextView).text}' overlap")
            }
        }
    }

    @Test fun theButtonsAndTheWordsAreNeverVisibleTogether() {
        boxEmpty = true
        val strip = build()
        strip.setSuggestions(SuggestedWords.emptyInstance, false); settle(strip)
        assertOneLayer(strip, Mode.TOOLS, "keyboard opened on an empty box")

        strip.setSuggestions(predictions("i", "the", "how"), false); settle(strip)
        assertOneLayer(strip, Mode.TOOLS, "learned predictions arrive in the empty box")

        boxEmpty = false
        strip.setSuggestions(typing("h", "hi", "how"), false); settle(strip)
        assertOneLayer(strip, Mode.WORDS, "a character typed")

        strip.setSuggestions(predictions("are", "is", "was"), false); settle(strip)
        assertOneLayer(strip, Mode.WORDS, "after a space")

        boxEmpty = true
        strip.setSuggestions(predictions("i", "the", "how"), false); settle(strip)
        assertOneLayer(strip, Mode.TOOLS, "backspace to an empty box")

        boxEmpty = false
        strip.setSuggestions(typing("hello", "hello", "help"), false); settle(strip)
        assertOneLayer(strip, Mode.WORDS, "typing again")
        boxEmpty = true
        strip.mynaRefreshStripMode(); settle(strip) // the app emptied the box (sent the message): only the selection changed
        assertOneLayer(strip, Mode.TOOLS, "the app cleared the box")

        // the bug reproduced on the emulator: the strip hidden for the emoji panel, words set meanwhile, shown again
        strip.visibility = View.GONE; settle()
        strip.setSuggestions(predictions("how", "i", "the"), false); settle()
        strip.visibility = View.VISIBLE; settle(strip)
        assertOneLayer(strip, Mode.TOOLS, "back from the emoji panel in an empty box")
        boxEmpty = false
        strip.visibility = View.GONE; settle()
        strip.setSuggestions(typing("ok", "ok", "okay"), false); settle()
        strip.visibility = View.VISIBLE; settle(strip)
        assertOneLayer(strip, Mode.WORDS, "back from the emoji panel with text")

        // quick changes in the middle of the crossfade
        boxEmpty = true
        strip.setSuggestions(predictions("a", "b", "c"), false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
        boxEmpty = false
        strip.setSuggestions(typing("x", "xy", "xyz"), false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
        boxEmpty = true
        strip.setSuggestions(predictions("d", "e", "f"), false); settle(strip)
        assertOneLayer(strip, Mode.TOOLS, "three changes inside one crossfade")

        // (the clipboard's toggle, Mode.CLIPBOARD, is checked by theRule: its ABC key needs fonts Robolectric lacks)

        // something outside set the words visible behind the buttons: the next frame draws one layer again
        words(strip).alpha = 1f
        val bmp = Bitmap.createBitmap(strip.width.coerceAtLeast(1), strip.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        strip.draw(Canvas(bmp))
        assertOneLayer(strip, Mode.TOOLS, "repaired on draw")
    }

    @Test fun theWordsAreNotFadedInBehindTheButtons() {
        val strip = build()
        val wrapper = words(strip).parent as ViewGroup
        val t = wrapper.layoutTransition
        if (t != null) {
            assertFalse(t.isTransitionTypeEnabled(android.animation.LayoutTransition.APPEARING), "the 2.6.0 cause: words faded in")
            assertFalse(t.isTransitionTypeEnabled(android.animation.LayoutTransition.DISAPPEARING))
        }
        boxEmpty = true
        strip.setSuggestions(predictions("i", "the", "how"), false); settle(strip)
        // the words are hidden and shown again (as by the emoji panel): no fade brings them back over the buttons
        words(strip).visibility = View.GONE; settle(strip)
        words(strip).visibility = View.VISIBLE; settle(strip)
        assertOneLayer(strip, Mode.TOOLS, "words shown again inside the wrapper")
    }

    @Test fun aNewKeyboardViewStartsInTheRightMode() {
        boxEmpty = true
        val strip = build()
        strip.setSuggestions(predictions("i", "the", "how"), false); settle(strip)
        // rotation / a new look: a new view
        val again = build()
        again.setSuggestions(predictions("i", "the", "how"), false); settle(again)
        assertOneLayer(again, Mode.TOOLS, "a new view on an empty box")
        boxEmpty = false
        again.setSuggestions(typing("w", "we", "was"), false); settle(again)
        assertOneLayer(again, Mode.WORDS, "a new view, typing")
        assertTrue(strip !== again)
    }
}
