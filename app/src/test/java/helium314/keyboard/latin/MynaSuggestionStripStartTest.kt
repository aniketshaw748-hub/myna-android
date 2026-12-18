// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.view.ContextThemeWrapper
import android.view.View
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.latin.suggestions.SuggestionStripView
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Myna: the suggestion strip is built on the first keyboard show. Its init block runs updateKeys -> updateMynaTools ->
 * updateMynaMemeSlot before the properties declared below it are set; on the emulator that crashed every first show
 * (NullPointerException on layoutHelper, QA-device-4).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    ShadowKeyboardSwitcher::class,
    ShadowHandler::class,
    ShadowFacilitator2::class,
])
class MynaSuggestionStripStartTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    @Test fun theStripIsBuiltWithoutCrashingAndTheMemeCellStartsHidden() {
        val ctx = ContextThemeWrapper(latinIME, KeyboardTheme.getKeyboardTheme(latinIME).mStyleId)
        val strip = SuggestionStripView(ctx, null)
        val memeCells = (0 until strip.childCount).map { strip.getChildAt(it) }
            .filter { it is helium314.keyboard.latin.suggestions.MynaMemeSlotView }
        assertEquals(1, memeCells.size)
        assertEquals(View.GONE, memeCells[0].visibility)
    }
}
