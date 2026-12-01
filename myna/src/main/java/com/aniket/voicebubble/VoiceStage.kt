// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The bird in the keyboard's voice panel. While you talk, three waves ride round its bubble: the
 * inner one follows your voice closely, the outer ones follow more lazily and coast on when you
 * pause. While the words are worked out, the waves fold back into the bubble and three dots bounce
 * under it. Tapping the bubble calls [onBirdTap].
 *
 * All sizes are in "units": 42 units = the bubble's radius, so the whole drawing scales with the
 * room it is given.
 */
class VoiceStage(context: Context) : View(context) {
    enum class State { IDLE, LISTENING, WORKING }

    var state = State.IDLE
        set(v) {
            if (field == v) return
            if (v == State.WORKING) frozen = inner            // the waves fold away from where they were
            field = v; changedAt = SystemClock.uptimeMillis(); invalidate()
        }
    var onBirdTap: (() -> Unit)? = null

    /** 0..1 mic level, from the recorder. */
    fun setLevel(v: Float) { level = v.coerceIn(0f, 1f) }

    private val dp = resources.displayMetrics.density
    private val bird = Bird()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val path = Path()

    private var level = 0f
    private var open = 0f; private var inner = 0f; private var middle = 0f; private var outer = 0f
    private var frozen = 0f
    private val bornAt = SystemClock.uptimeMillis()
    private var changedAt = bornAt
    private var lastFrame = bornAt
    private var pressed = false

    init { setLayerType(LAYER_TYPE_HARDWARE, null) }

    // the bubble's centre and the size of one unit, from the room we have (it needs about 232 x 232 units)
    private val cx get() = width / 2f
    private val cy get() = height / 2f
    private val unit get() = min(40 * dp / 42f, min(width, height) / 232f)

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val t = (now - bornAt) / 1000f
        val u = unit
        val r = 42 * u

        // Each wave has its own inertia: quick to rise with the voice, slower and slower to let go.
        val steps = ((now - lastFrame) / 16.7f).coerceIn(1f, 6f)
        lastFrame = now
        val heard = if (state == State.LISTENING) level else 0f
        open = follow(open, heard, 0.35f, 0.35f, steps)
        inner = follow(inner, heard, 0.50f, 0.10f, steps)
        middle = follow(middle, heard, 0.30f, 0.05f, steps)
        outer = follow(outer, heard, 0.18f, 0.028f, steps)

        when (state) {
            State.LISTENING -> {
                wave(c, t * 0.70f, outer, 4.1f, 0.20f, 2.4f * u, r + 40 * u, 30 * u, 0.22f)
                wave(c, t * 0.90f, middle, 2.5f, 0.45f, 3.0f * u, r + 23 * u, 32 * u, 0.34f)
                wave(c, t * 1.15f, inner, 0f, 1f, 3.8f * u, r + 7 * u, 34 * u, 0.50f)
                bubble(c, r, u, 0.3f + 0.7f * open)
                postInvalidateOnAnimation()
            }
            State.WORKING -> {
                val since = (now - changedAt) / 1000f
                val k = ease(since / 0.45f)
                if (k < 1f) {
                    val l = frozen * (1 - k)
                    wave(c, t * 0.90f, l, 2.5f, 0.45f * (1 - k), 3.0f * u, r + 23 * u * (1 - k) + 3 * u, 32 * u * (1 - k), 0.34f)
                    wave(c, t * 1.15f, l, 0f, 1 - k, 3.8f * u, r + 7 * u * (1 - k) + 3 * u, 34 * u * (1 - k), 0.50f)
                }
                bubble(c, r, u, 0f)
                for (i in 0..2) {
                    val bounce = max(0f, sin(since * 5.2f - i * 0.75f))
                    fill.clearShadowLayer()
                    fill.color = melon(k * (0.45f + 0.55f * bounce))
                    c.drawCircle(cx + (i - 1) * 20 * u, cy + r + 30 * u - 10 * u * bounce * bounce, 5.2f * u, fill)
                }
                postInvalidateOnAnimation()
            }
            State.IDLE -> bubble(c, r, u, 0f)
        }
    }

    private fun follow(now: Float, target: Float, up: Float, down: Float, steps: Float): Float {
        val rate = if (target > now) up else down
        return now + (target - now) * (1 - (1 - rate).pow(steps))
    }

    private fun ease(x: Float): Float { val v = x.coerceIn(0f, 1f); return 1 - (1 - v).pow(3) }

    private fun melon(alpha: Float) = Color.argb((alpha.coerceIn(0f, 1f) * 255).toInt(), 255, 152, 124)

    /** One closed wavy line round the bubble: a few slow sines, stretched by the voice level [l]. */
    private fun wave(c: Canvas, t: Float, l: Float, seed: Float, alpha: Float, width: Float, base: Float, reach: Float, drift: Float) {
        path.reset()
        val steps = 120
        for (i in 0..steps) {
            val a = i * (2 * Math.PI.toFloat()) / steps
            val ar = a + t * drift
            val amp = l * (0.55f + 0.45f * sin(5 * ar + t * 6 + seed)) * (0.6f + 0.4f * sin(3 * ar - t * 4.3f + seed * 2)) + 0.16f
            val rad = base + reach * amp
            val x = cx + cos(a) * rad; val y = cy + sin(a) * rad
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        line.color = melon(alpha); line.strokeWidth = width
        c.drawPath(path, line)
    }

    private fun bubble(c: Canvas, r: Float, u: Float, open: Float) {
        val rr = if (pressed) r * 0.96f else r
        fill.color = Brand.MELON
        fill.setShadowLayer(12 * u, 0f, 3 * u, Color.argb(66, 41, 35, 31))
        c.drawCircle(cx, cy, rr, fill)
        line.color = Brand.OAT; line.strokeWidth = 3 * u
        c.drawCircle(cx, cy, rr - 1.5f * u, line)
        bird.draw(c, cx, cy + 1.5f * u, 54 * u * (rr / r), Brand.INK, open)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val onBubble = hypot(e.x - cx, e.y - cy) < 42 * unit * 1.5f     // a generous target: it is the main button
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { if (!onBubble) return false; pressed = true; invalidate() }
            MotionEvent.ACTION_UP -> { val was = pressed; pressed = false; invalidate(); if (was && onBubble) onBirdTap?.invoke() }
            MotionEvent.ACTION_CANCEL -> { pressed = false; invalidate() }
        }
        return true
    }
}
