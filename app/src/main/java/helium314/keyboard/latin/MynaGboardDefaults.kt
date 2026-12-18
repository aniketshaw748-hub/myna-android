// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import androidx.core.content.edit
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.createPrefKeyForBooleanSettings
import helium314.keyboard.latin.utils.prefs
import kotlin.math.max
import kotlin.math.min

/**
 * Myna: one-time steps that bring an existing install to the Gboard-parity defaults (keyboard proportions, gestures)
 * without overriding what the user chose by hand. Run on every start from [checkVersionUpgrade]; does its work once.
 *
 * Most new defaults need no step at all: a setting the user never touched is not stored, so the new default in
 * `Defaults` applies by itself (delete swipe by words, side padding, ...). What needs a step is a stored choice whose
 * meaning changed:
 * - The keyboard height setting is a scale of the default height, and the default height went down (0.618 -> 0.5883 of
 *   the screen width on phones, Gboard's 241.8dp of keys on a 411dp phone). Someone who resized the keyboard by hand
 *   (Resize frame or the height slider: the pref exists only then, Reset removes it) keeps the size they chose: their
 *   stored scale is multiplied by old default / new default. Someone who never resized has no stored scale and gets the
 *   new default.
 */
object MynaGboardDefaults {
    private const val DONE = "myna_gboard_feel_v1"
    /** The phone portrait minimum height before and after (fractions of the screen width, values/config.xml). */
    const val OLD_WIDTH_SHARE = 0.618f
    const val NEW_WIDTH_SHARE = 0.5883f
    private const val DEFAULT_HEIGHT_DP = 205.6f // config_default_keyboard_height
    private const val MAX_HEIGHT_SHARE = 0.46f   // config_max_keyboard_height, of the screen height
    /** The number row's factor before (on the 205.6dp default, before the clamp) and now (ResourceUtils, after it). */
    private const val OLD_NUMBER_ROW_FACTOR = 1.33f
    private const val NEW_NUMBER_ROW_FACTOR = 1.2f

    @JvmStatic
    fun upgrade(context: Context) {
        val prefs = context.prefs()
        if (prefs.getBoolean(DONE, false)) return
        val res = context.resources
        // values/config.xml (the one that changed) serves phones; tablets and unfolded foldables use sw600dp, unchanged
        val phone = res.configuration.smallestScreenWidthDp in 1 until 600
        // Myna: not now on a phone-sized screen (a tablet, or a foldable that is open): nothing to convert from here,
        // and the phone-sized state's height is unknown. Not marked done: a foldable converts at its first start folded
        // (a tablet just checks again, a prefs read).
        if (!phone) return
        val dm = res.displayMetrics
        // the number row changed differently (x1.33 before the clamp, now x1.2 after it): its own ratio
        val numberRow = prefs.getBoolean(Settings.PREF_SHOW_NUMBER_ROW, Defaults.PREF_SHOW_NUMBER_ROW)
        val ratio = heightRatio(min(dm.widthPixels, dm.heightPixels) / dm.density,
            max(dm.widthPixels, dm.heightPixels) / dm.density, numberRow)
        prefs.edit {
            // portrait, unfolded (0) and folded (2): findIndexOfDefaultSetting(landscape, folded); landscape is unchanged
            for (index in intArrayOf(0, 2)) {
                val key = createPrefKeyForBooleanSettings(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, index, 2)
                if (prefs.contains(key)) putFloat(key, keptHeightScale(prefs.getFloat(key, 1f), ratio))
            }
            putBoolean(DONE, true)
        }
    }

    /**
     * Old default keys height / new default keys height on a portrait screen [widthDp] x [heightDp], with the number
     * row on or off ([numberRow]), as ResourceUtils.getDefaultKeyboardHeight computes them before and after.
     */
    fun heightRatio(widthDp: Float, heightDp: Float, numberRow: Boolean = false): Float {
        if (widthDp <= 0f || heightDp <= 0f) return 1f
        val maxHeight = MAX_HEIGHT_SHARE * heightDp
        val capped = min(DEFAULT_HEIGHT_DP, maxHeight)
        val newFourRows = max(capped, NEW_WIDTH_SHARE * widthDp)
        if (!numberRow) return max(capped, OLD_WIDTH_SHARE * widthDp) / newFourRows
        val old = max(min(DEFAULT_HEIGHT_DP * OLD_NUMBER_ROW_FACTOR, maxHeight), OLD_WIDTH_SHARE * widthDp)
        val new = max(min(newFourRows * NEW_NUMBER_ROW_FACTOR, maxHeight), newFourRows)
        return old / new
    }

    /** The scale that keeps a hand-picked keyboard height [old] the same size, within the slider's 30-150%. */
    fun keptHeightScale(old: Float, ratio: Float): Float = (old * ratio).coerceIn(0.3f, 1.5f)
}
