// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.widget.TextView

/**
 * Myna's look in one place: the colours, the typeface and the press feedback every tappable thing shares.
 *
 * The app's own screens use the roles below (ground, card, text, button...), which follow [dark]. The keyboard's voice
 * panel takes the keyboard's colours, so it uses the constants.
 */
object Brand {
    val OAT = Color.rgb(247, 243, 235)        // light surfaces: rows, the waiting bubble
    val INK = Color.rgb(41, 35, 31)           // text, the bird, the main button
    val MELON = Color.rgb(255, 152, 124)      // the one accent: the app's ground and "the mic is on"

    // The night set (design/onboarding, "Dark check"): ink ground, raised ink cards, oat text, melon on the main button.
    private val NIGHT = Color.rgb(31, 26, 23)          // #1F1A17
    private val NIGHT_CARD = Color.rgb(45, 38, 34)     // #2D2622
    private val NIGHT_RAISED = Color.rgb(61, 53, 47)   // #3D352F
    private val PAPER = Color.rgb(255, 253, 248)       // #FFFDF8, a key or row on an oat card by day

    /** The app's screens are dark. Set by [MainActivity] from its configuration before it builds anything. */
    @Volatile var dark = false

    /** The page behind everything: melon by day, ink by night. */
    val ground get() = if (dark) NIGHT else MELON
    /** Groups of rows, cards, fields, chips, round buttons, the tab bar, sheets. */
    val card get() = if (dark) NIGHT_CARD else OAT
    /** A key or row standing on a card. */
    val raised get() = if (dark) NIGHT_RAISED else PAPER
    /** Text, line icons and the bird. */
    val text get() = if (dark) OAT else INK
    /** [text] faded to [alpha] (0..255): quiet lines, hairlines, tints. */
    fun text(alpha: Int) = (text and 0xFFFFFF) or (alpha shl 24)
    /** Secondary text: the small line under a setting, hints, times. */
    val muted get() = text(184)     // 5.9:1 on oat (was 158: 4.3:1, under the 4.5:1 rule)
    /** The main button (Download, Got it, Copy, add): ink by day, melon by night. */
    val button get() = if (dark) MELON else INK
    val onButton get() = if (dark) INK else OAT
    /** A small filled control in text colour: a switch that is on, the picked segment, a ticked box, the play disc. */
    val solid get() = text
    val onSolid get() = if (dark) INK else OAT
    /** A card that stands out from the others (an update is ready, what an import brought). */
    val note get() = if (dark) NIGHT_RAISED else INK
    val onNote get() = OAT
    // The accent stays melon day and night ("the mic is on", the picked tab); anything on it is INK.

    /** Bricolage Grotesque (variable font in res/font) at [weight] 200..800, tuned for [sizeSp]. */
    fun type(tv: TextView, weight: Int, sizeSp: Float) {
        tv.typeface = tv.resources.getFont(R.font.bricolage)
        tv.fontVariationSettings = "'wght' $weight, 'opsz' ${sizeSp.coerceIn(12f, 96f)}"
        tv.textSize = sizeSp
        tv.includeFontPadding = false
    }

    /** The same typeface at one fixed [weight], for things that draw text themselves (the keyboard's keys). */
    fun typeface(c: Context, weight: Int): Typeface =
        if (Build.VERSION.SDK_INT >= 29) Typeface.CustomFallbackBuilder(FontFamily.Builder(
            Font.Builder(c.resources, R.font.bricolage).setFontVariationSettings("'wght' $weight").build()).build()).build()
        else c.resources.getFont(R.font.bricolage)     // Android 9 can't pin the weight: the font's own regular

    /** The view sinks a little the moment a finger lands and comes back on release. */
    fun pressable(v: View, sink: Float = 0.97f) {
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(sink).scaleY(sink).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            }
            false
        }
    }
}
