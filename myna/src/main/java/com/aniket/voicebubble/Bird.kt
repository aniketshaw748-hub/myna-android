// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/**
 * The Myna mark: a head with the eye patch cut out, and a separate bill that can open.
 * Drawn from the same outline as res/drawable/ic_bird.xml (design units, bird facing right).
 */
class Bird {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val head = Path().apply {
        fillType = Path.FillType.EVEN_ODD
        moveTo(95f, 690f); quadTo(82f, 690f, 84f, 676f); lineTo(108f, 440f)
        cubicTo(130f, 220f, 300f, 85f, 480f, 85f); cubicTo(590f, 85f, 690f, 130f, 745f, 195f)
        cubicTo(700f, 240f, 655f, 300f, 650f, 390f); cubicTo(590f, 440f, 525f, 540f, 512f, 676f)
        quadTo(510f, 690f, 496f, 690f); close()
        moveTo(380f, 255f); cubicTo(420f, 200f, 520f, 180f, 580f, 215f); cubicTo(560f, 280f, 450f, 320f, 380f, 255f); close()
    }
    private val upperBill = Path().apply {
        moveTo(778f, 208f); cubicTo(880f, 205f, 970f, 250f, 1005f, 318f); cubicTo(900f, 325f, 800f, 345f, 715f, 366f)
        quadTo(690f, 370f, 692f, 345f); cubicTo(700f, 290f, 730f, 235f, 778f, 208f); close()
    }
    private val lowerBill = Path().apply {
        moveTo(704f, 368f); cubicTo(790f, 352f, 880f, 350f, 955f, 360f); cubicTo(890f, 392f, 800f, 408f, 718f, 406f)
        quadTo(696f, 404f, 704f, 368f); close()
    }

    /**
     * Draws the bird [width] px wide, centred on ([cx], [cy]). It faces left unless [faceRight].
     * [open] 0..1 lifts the upper bill and drops the lower one.
     */
    fun draw(c: Canvas, cx: Float, cy: Float, width: Float, color: Int, open: Float = 0f, faceRight: Boolean = false) {
        paint.style = Paint.Style.FILL
        paint.color = color
        c.save()
        place(c, cx, cy, width, faceRight)
        shapes(c, open)
        c.restore()
    }

    /**
     * The bird as a line drawing that fills with ink from the bottom up to [level] 0..1 (the model download in
     * setup). [stroke] is the line width in design units (the bird is [W] units wide). At 1 it is the solid mark.
     */
    fun drawLevel(c: Canvas, cx: Float, cy: Float, width: Float, color: Int, level: Float, stroke: Float = 20f,
                  open: Float = 0f) {
        if (level >= 1f) { draw(c, cx, cy, width, color, open); return }
        paint.color = color
        c.save()
        place(c, cx, cy, width, false)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = stroke; paint.strokeJoin = Paint.Join.ROUND
        shapes(c, open)
        paint.style = Paint.Style.FILL
        if (level > 0f) {
            c.save()
            c.clipRect(0f, 700f - level.coerceIn(0f, 1f) * 625f, 1100f, 800f)   // the ink line, bottom (y 700) to top (75)
            shapes(c, open)
            c.restore()
        }
        c.restore()
    }

    private fun place(c: Canvas, cx: Float, cy: Float, width: Float, faceRight: Boolean) {
        val s = width / W
        c.translate(cx, cy)
        c.scale(if (faceRight) s else -s, s)
        c.translate(-CX, -CY)
    }

    private fun shapes(c: Canvas, open: Float) {
        c.drawPath(head, paint)
        c.save(); c.rotate(-17f * open, 705f, 300f); c.drawPath(upperBill, paint); c.restore()
        if (open > 0.04f) {
            c.save()
            c.rotate(13f * open, 700f, 360f)
            c.scale(1f, (open * 2.5f).coerceAtMost(1f), 700f, 366f)   // the lower bill grows out from under the upper one
            c.drawPath(lowerBill, paint)
            c.restore()
        }
    }

    companion object {
        const val W = 921f; const val H = 605f      // outline bounds in design units
        private const val CX = 544.5f; private const val CY = 387.5f
    }
}

/**
 * The bird in its round bubble, [size] px across: the keyboard's voice key. Same proportions as the
 * floating bubble ([BubbleView]). It keeps its own colours, so a tint from the keyboard does nothing.
 */
class BirdBubbleDrawable(private val size: Int, private val bubble: Int, private val ink: Int) : Drawable() {
    private val bird = Bird()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas: Canvas) {
        val b = bounds
        val d = minOf(b.width(), b.height()).toFloat()
        fill.color = bubble
        canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), d / 2f, fill)
        bird.draw(canvas, b.exactCenterX(), b.exactCenterY() + d / 56f, d * 36f / 56f, ink)
    }
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** The bird as a Drawable, for ordinary views. Give the view the mark's 921:605 shape. */
class BirdDrawable(private val color: Int, private val open: Float = 0f) : Drawable() {
    private val bird = Bird()
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = minOf(b.width().toFloat(), b.height() * Bird.W / Bird.H)
        bird.draw(canvas, b.exactCenterX(), b.exactCenterY(), w, color, open)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
