// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * The floating bubble is the bird. Waiting: pale, bill shut. Listening: melon, the bill opens with
 * your voice and two waves run round the bubble, growing as you speak. Finishing: bill shut, a line
 * runs round the edge. The view is drawn centred, so the window can be larger than the bubble
 * (BubbleService makes it larger while listening, to give the waves room).
 */
class BubbleView(context: Context) : View(context) {
    enum class Mode { IDLE, LISTENING, FINISHING }

    var mode = Mode.IDLE
        set(v) { field = v; if (v == Mode.FINISHING) spin.start() else spin.cancel(); invalidate() }

    /** True when the bubble sits on the left edge, so the bird still faces the text. */
    var faceRight = false
        set(v) { field = v; invalidate() }

    private var level = 0f
    fun setLevel(l: Float) { level = level * 0.6f + l.coerceIn(0f, 1f) * 0.4f }

    /** The bubble sinks the moment a finger lands on it. */
    fun pressed(down: Boolean) {
        animate().scaleX(if (down) 0.93f else 1f).scaleY(if (down) 0.93f else 1f).setDuration(if (down) 90 else 180).start()
    }

    private val dp = resources.displayMetrics.density
    private val bird = Bird()
    private var open = 0f                                  // how far the bill is open right now, eased toward its target
    private var shown = 0f                                 // the level the waves show, eased so they breathe rather than jump
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val waveFront = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.6f * dp; color = Brand.MELON; strokeJoin = Paint.Join.ROUND
    }
    private val waveBack = Paint(waveFront).apply { strokeWidth = 2.2f * dp; color = Color.argb(115, 255, 152, 124) }
    private val path = Path()
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3 * dp; color = Brand.INK; strokeCap = Paint.Cap.ROUND
    }
    private val arcBox = RectF()
    private var angle = 0f
    private val spin = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 900; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { angle = it.animatedValue as Float; invalidate() }
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val body = 28 * dp
        val live = mode != Mode.IDLE

        if (mode == Mode.LISTENING) {
            shown += (level - shown) * 0.25f
            val t = SystemClock.uptimeMillis() / 1000f
            wave(c, cx, cy, body + 3 * dp, t, seed = 2.5f, waveBack)
            wave(c, cx, cy, body + 3 * dp, t * 1.2f, seed = 0f, waveFront)
            postInvalidateOnAnimation()                    // the waves keep moving even in silence
        }
        fill.color = if (live) Brand.MELON else Brand.OAT
        fill.setShadowLayer(5 * dp, 0f, 2 * dp, Color.argb(72, 41, 35, 31))
        c.drawCircle(cx, cy, body, fill)
        if (live) {                                        // an oat rim keeps the melon bubble visible on melon and on dark apps
            edge.color = Brand.OAT; edge.strokeWidth = 2 * dp
            c.drawCircle(cx, cy, body - dp, edge)
        } else {
            edge.color = Color.argb(26, 41, 35, 31); edge.strokeWidth = dp
            c.drawCircle(cx, cy, body - dp / 2, edge)
        }

        val target = if (mode == Mode.LISTENING) 0.3f + 0.7f * level else 0f
        open += (target - open) * 0.3f
        if (kotlin.math.abs(target - open) > 0.01f) postInvalidateOnAnimation() else open = target
        bird.draw(c, cx, cy + dp, 36 * dp, Brand.INK, open, faceRight)

        if (mode == Mode.FINISHING) {
            val r = body - 5 * dp
            arcBox.set(cx - r, cy - r, cx + r, cy + r)
            c.drawArc(arcBox, angle, 90f, false, arc)
        }
    }

    /** One closed wave round the bubble: a few slow sines, stretched by the voice level. */
    private fun wave(c: Canvas, cx: Float, cy: Float, base: Float, t: Float, seed: Float, paint: Paint) {
        path.reset()
        val steps = 96
        for (i in 0..steps) {
            val a = i * (2 * Math.PI.toFloat()) / steps
            val ar = a + t * 0.5f
            val amp = shown * (0.55f + 0.45f * sin(5 * ar + t * 6 + seed)) * (0.6f + 0.4f * sin(3 * ar - t * 4.3f + seed * 2)) + 0.16f
            val r = base + 16 * dp * amp
            val x = cx + cos(a) * r; val y = cy + sin(a) * r
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        c.drawPath(path, paint)
    }

    override fun onDetachedFromWindow() { spin.cancel(); super.onDetachedFromWindow() }
}
