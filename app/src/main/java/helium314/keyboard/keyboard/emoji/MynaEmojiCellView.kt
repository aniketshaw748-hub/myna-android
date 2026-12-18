// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.view.View
import helium314.keyboard.keyboard.KeyboardTypeface

/**
 * Myna: one emoji in the emoji panel, its search results and the skin-tone popup. The emoji is drawn as text at one
 * fixed size, whatever it is made of, so hearts with a variation selector, flags and families are exactly as large
 * as single code point emoji (HeliBoard drew those as small "labels"). A pressed cell shows a rounded highlight at
 * once, on touch down; one with skin tones has a small triangle in its bottom-right corner, as in Gboard.
 */
@SuppressLint("ViewConstructor")
class MynaEmojiCellView(context: Context, private val style: Style) : View(context) {
    /** Shared drawing settings of all cells of one panel (one Paint for all of them). */
    class Style(
        val cellHeight: Int,
        textSize: Float,
        highlightColor: Int,
        markColor: Int,
        val highlightRadius: Float,
    ) {
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.textSize = textSize
            textAlign = Paint.Align.CENTER
            KeyboardTypeface.emojiTypeface()?.let { typeface = it }
        }
        /** Myna: from the baseline to the glyph's centre, measured once (the paint never changes after this). */
        val centerOffset: Float = textPaint.fontMetrics.let { (it.ascent + it.descent) / 2 }
        val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = highlightColor }
        val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = markColor }
    }

    var emoji: String = ""
        private set
    private var hasVariants = false
    private var selectedLook = false
    private val rect = RectF()
    private val mark = Path()

    fun bind(emoji: String, hasVariants: Boolean) {
        this.emoji = emoji
        this.hasVariants = hasVariants
        contentDescription = emoji
        invalidate()
    }

    /** Highlighted without a finger on it: the variant under the finger in the skin-tone popup. */
    fun setSelectedLook(selected: Boolean) {
        if (selectedLook == selected) return
        selectedLook = selected
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).takeIf { MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED }
            ?: style.cellHeight
        setMeasuredDimension(width, style.cellHeight)
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate() // the pressed highlight
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (isPressed || selectedLook) {
            val inset = minOf(w, h) * 0.06f
            rect.set(inset, inset, w - inset, h - inset)
            canvas.drawRoundRect(rect, style.highlightRadius, style.highlightRadius, style.highlightPaint)
        }
        if (emoji.isEmpty()) return
        val baseline = h / 2 - style.centerOffset // no FontMetrics allocated per draw
        canvas.drawText(emoji, w / 2, baseline, style.textPaint)
        if (hasVariants) {
            val s = minOf(w, h) * 0.11f
            val right = w - minOf(w, h) * 0.12f
            val bottom = h - minOf(w, h) * 0.12f
            mark.reset()
            mark.moveTo(right, bottom - s)
            mark.lineTo(right, bottom)
            mark.lineTo(right - s, bottom)
            mark.close()
            canvas.drawPath(mark, style.markPaint)
        }
    }
}
