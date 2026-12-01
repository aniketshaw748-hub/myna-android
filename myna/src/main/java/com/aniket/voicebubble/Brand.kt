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

/** Myna's look in one place: the four colours, the typeface and the press feedback every tappable thing shares. */
object Brand {
    val OAT = Color.rgb(247, 243, 235)        // light surfaces: rows, the waiting bubble
    val INK = Color.rgb(41, 35, 31)           // text, the bird, the main button
    val MELON = Color.rgb(255, 152, 124)      // the one accent: the app's ground and "the mic is on"
    val MUTED = Color.argb(158, 41, 35, 31)   // secondary text on oat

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
