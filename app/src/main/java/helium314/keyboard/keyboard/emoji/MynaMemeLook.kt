// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import com.aniket.voicebubble.Brand
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

/**
 * Myna: the colours the Meme Finder, the strip's meme cell and its tray draw with, from the keyboard theme (myna,
 * myna_night, myna_melon and HeliBoard's own). [override] lets the off-device render tests draw the three Myna looks.
 */
object MynaMemeLook {
    /** [ground]: the keyboard's background; [row]: the top row's; [key] / [fn]: letter and functional keys; [ink]: text. */
    data class Palette(val ground: Int, val row: Int, val key: Int, val fn: Int, val ink: Int) {
        val muted: Int get() = ColorUtils.setAlphaComponent(ink, 0xB8)
    }

    @Volatile var override: Palette? = null

    fun current(): Palette {
        override?.let { return it }
        val c = Settings.getValues()?.mColors ?: return Palette(Brand.OAT, Brand.OAT, Color.WHITE, Color.LTGRAY, Brand.INK)
        val ink = c.get(ColorType.KEY_TEXT)
        val ground = c.get(ColorType.MAIN_BACKGROUND).takeIf { Color.alpha(it) == 255 } ?: Brand.OAT
        val row = c.get(ColorType.STRIP_BACKGROUND).takeIf { Color.alpha(it) == 255 } ?: ground
        val key = c.get(ColorType.KEY_BACKGROUND).takeIf { Color.alpha(it) > 0 } ?: ColorUtils.blendARGB(ground, ink, 0.1f)
        val fn = c.get(ColorType.FUNCTIONAL_KEY_BACKGROUND).takeIf { Color.alpha(it) > 0 } ?: ColorUtils.blendARGB(ground, ink, 0.18f)
        return Palette(ground, row, key, fn, ink)
    }
}
