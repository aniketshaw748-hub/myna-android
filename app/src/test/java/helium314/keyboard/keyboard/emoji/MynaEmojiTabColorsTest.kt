// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import com.aniket.voicebubble.Brand
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Myna: the emoji panel's Emoji | GIFs switch. The chosen tab's label was melon on a light melon tint (about 1.4:1 in
 * the myna look on the emulator, QA-device-4); it is now the clipboard toggle's ink pill, readable in all three looks.
 */
@RunWith(RobolectricTestRunner::class)
class MynaEmojiTabColorsTest {
    private val looks = mapOf(
        "myna" to (Color.rgb(238, 232, 220) to Brand.INK),
        "myna_night" to (Color.parseColor("#1E1A17") to Brand.OAT),
        "myna_melon" to (Brand.MELON to Brand.INK),
    )

    @Test fun theChosenTabReadsInEveryLook() {
        for ((name, look) in looks) {
            val (fill, ink) = look
            val (text, pill) = MynaEmojiPanel.tabColors(true, ink, fill, ink)
            val contrast = ColorUtils.calculateContrast(text, pill)
            assertTrue(contrast >= 4.5, "$name: chosen tab contrast $contrast")
        }
    }

    @Test fun theOtherTabHasNoPill() {
        val (text, pill) = MynaEmojiPanel.tabColors(false, Brand.INK, Color.WHITE, Color.DKGRAY)
        assertEquals(Color.DKGRAY, text)
        assertEquals(Color.TRANSPARENT, pill)
    }
}
