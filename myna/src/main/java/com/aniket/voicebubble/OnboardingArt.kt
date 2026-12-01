// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * The pictures on the first-run screens ([Onboarding]), drawn in code so they move: the bird that fills while
 * Myna downloads, the keyboard list, the word chips, the keyboard with a swipe or a screenshot, the shared clip.
 * Sizes are the design's (design/onboarding/mockup.html) in dp. With animations off in the phone's settings each
 * one shows its still frame, which is the frame drawn in the design.
 */
internal object Art {
    // Day and night like Brand's roles (the design's tokens: --key, --key2, --quiet, --mut).
    val key get() = Brand.raised                // a letter key
    val key2 get() = if (Brand.dark) Color.rgb(52, 44, 39) else Color.rgb(231, 223, 209)   // a function key
    val quiet get() = Brand.text(102)           // text at 40%: steps to come, quiet outlines
    val muted get() = Brand.text(if (Brand.dark) 189 else 204)   // the line under a heading: ink 80% on melon (4.9:1), oat 74% on ink
    val shade get() = if (Brand.dark) Color.argb(60, 0, 0, 0) else Color.argb(33, 41, 35, 31)   // the edge under a key

    /** [color] with its alpha scaled by [a] 0..255. */
    fun alpha(color: Int, a: Int) = Color.argb(a * Color.alpha(color) / 255, Color.red(color), Color.green(color), Color.blue(color))

    fun seg(t: Float, a: Float, b: Float) = ((t - a) / (b - a)).coerceIn(0f, 1f)
    fun ease(x: Float) = 1f - (1f - x) * (1f - x) * (1f - x)

    /** True unless the phone's "remove animations" (animator duration scale 0) is on. */
    fun motion() = ValueAnimator.areAnimatorsEnabled()

    /** A small line icon from the design's 24-unit set, [size] px across, centred on ([cx], [cy]). */
    fun glyph(c: Canvas, kind: String, cx: Float, cy: Float, size: Float, color: Int, p: Paint) {
        val u = size / 24f
        fun x(v: Float) = cx + (v - 12f) * u
        fun y(v: Float) = cy + (v - 12f) * u
        val path = Path()
        p.color = color; p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        fun rr(l: Float, t: Float, w: Float, h: Float, r: Float) = path.addRoundRect(RectF(x(l), y(t), x(l + w), y(t + h)), r * u, r * u, Path.Direction.CW)
        when (kind) {
            "grid" -> {
                p.style = Paint.Style.FILL
                for ((l, t) in listOf(3f to 3f, 13f to 3f, 3f to 13f, 13f to 13f)) rr(l, t, 8f, 8f, 2.2f)
            }
            "shift" -> { p.strokeWidth = 2.2f * u
                path.moveTo(x(12f), y(4f)); path.lineTo(x(4f), y(12.5f)); path.lineTo(x(8.5f), y(12.5f)); path.lineTo(x(8.5f), y(19f))
                path.lineTo(x(15.5f), y(19f)); path.lineTo(x(15.5f), y(12.5f)); path.lineTo(x(20f), y(12.5f)); path.close() }
            "del" -> { p.strokeWidth = 2.2f * u
                path.moveTo(x(9f), y(6f)); path.lineTo(x(19f), y(6f)); path.quadTo(x(21f), y(6f), x(21f), y(8f)); path.lineTo(x(21f), y(16f))
                path.quadTo(x(21f), y(18f), x(19f), y(18f)); path.lineTo(x(9f), y(18f)); path.lineTo(x(3f), y(12f)); path.close()
                path.moveTo(x(12f), y(10f)); path.lineTo(x(16f), y(14f)); path.moveTo(x(16f), y(10f)); path.lineTo(x(12f), y(14f)) }
            "enter" -> { p.strokeWidth = 2.4f * u
                path.moveTo(x(19f), y(6f)); path.lineTo(x(19f), y(12f)); path.quadTo(x(19f), y(14f), x(17f), y(14f)); path.lineTo(x(6f), y(14f))
                path.moveTo(x(10f), y(10f)); path.lineTo(x(6f), y(14f)); path.lineTo(x(10f), y(18f)) }
            "clip" -> { p.strokeWidth = 2.4f * u; rr(5f, 5f, 14f, 16f, 3f)
                path.moveTo(x(9f), y(5f)); path.lineTo(x(9f), y(3.5f)); path.lineTo(x(15f), y(3.5f)); path.lineTo(x(15f), y(5f)) }
            "x" -> { p.strokeWidth = 2.8f * u
                path.moveTo(x(6f), y(6f)); path.lineTo(x(18f), y(18f)); path.moveTo(x(18f), y(6f)); path.lineTo(x(6f), y(18f)) }
            "lock" -> { p.strokeWidth = 2.4f * u; rr(4.5f, 10.5f, 15f, 10f, 3f)
                path.moveTo(x(8f), y(10.5f)); path.lineTo(x(8f), y(8f)); path.arcTo(RectF(x(8f), y(4f), x(16f), y(12f)), 180f, 180f); path.lineTo(x(16f), y(10.5f)) }
            "bin" -> { p.strokeWidth = 2.4f * u
                path.moveTo(x(4.5f), y(7f)); path.lineTo(x(19.5f), y(7f))
                path.moveTo(x(9.5f), y(7f)); path.lineTo(x(9.5f), y(4.5f)); path.lineTo(x(14.5f), y(4.5f)); path.lineTo(x(14.5f), y(7f))
                path.moveTo(x(6.5f), y(7f)); path.lineTo(x(7.5f), y(20f)); path.lineTo(x(16.5f), y(20f)); path.lineTo(x(17.5f), y(7f)) }
            "mic" -> { p.strokeWidth = 2.4f * u; rr(9f, 3f, 6f, 11f, 3f)
                path.moveTo(x(5.5f), y(11.5f)); path.arcTo(RectF(x(5.5f), y(5f), x(18.5f), y(18f)), 180f, -180f)
                path.moveTo(x(12f), y(18f)); path.lineTo(x(12f), y(21f)) }
            "back" -> { p.strokeWidth = 2.6f * u
                path.moveTo(x(14.5f), y(5.5f)); path.lineTo(x(8f), y(12f)); path.lineTo(x(14.5f), y(18.5f)) }
        }
        c.drawPath(path, p)
        p.style = Paint.Style.FILL
    }
}

/**
 * The base of every picture: dp helpers, a text paint in Bricolage, and one animator ([cycleMs], [loop]) that runs
 * while the picture is on screen and moves [t] from 0 to 1. [still] is true when animations are off.
 */
internal abstract class ArtView(c: Context) : View(c) {
    protected val d = resources.displayMetrics.density
    protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
    protected var t = 1f
    protected val still = !Art.motion()
    protected open val cycleMs = 0L
    protected open val loop = false
    private var anim: ValueAnimator? = null
    private val font = resources.getFont(R.font.bricolage)

    protected fun dp(v: Float) = v * d

    /** Bricolage at [weight] with the optical size for [sizeDp], the same as [Brand.type] gives a TextView. */
    protected fun text(weight: Int, sizeDp: Float, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = font
        fontVariationSettings = "'wght' $weight, 'opsz' ${sizeDp.coerceIn(12f, 96f)}"
        textSize = sizeDp * d; this.color = color
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (cycleMs > 0 && !still) play()
    }

    override fun onDetachedFromWindow() { anim?.cancel(); anim = null; super.onDetachedFromWindow() }

    fun play() {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = cycleMs; interpolator = LinearInterpolator()
            if (loop) repeatCount = ValueAnimator.INFINITE
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    protected fun size(wDp: Float, hDp: Float) = setMeasuredDimension(dp(wDp).toInt(), dp(hDp).toInt())
}

/**
 * The Myna mark as a line drawing that inks in from the bottom while the model downloads. [kitW] is the design's
 * picture width in dp (the bird itself is 921/980 of it). [level] eases to its new value; [open] is the bill.
 */
internal class LevelBird(c: Context, private val kitW: Float, private val stroke: Float = 20f, start: Float = 0f) : ArtView(c) {
    private val bird = Bird()
    private var shown = start
    var target = start; private set
    var open = 0f; set(v) { field = v; invalidate() }
    var color = Brand.text
    private var easing: ValueAnimator? = null

    fun level(v: Float, animate: Boolean = true) {
        val to = v.coerceIn(0f, 1f)
        if (to == target) return
        target = to
        easing?.cancel()
        if (!animate || still || !isAttachedToWindow) { shown = to; invalidate(); return }
        easing = ValueAnimator.ofFloat(shown, to).apply {
            duration = 700; addUpdateListener { shown = it.animatedValue as Float; invalidate() }; start()
        }
    }

    override fun onMeasure(w: Int, h: Int) = size(kitW, kitW * 680f / 980f)
    override fun onDetachedFromWindow() { easing?.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        bird.drawLevel(c, width / 2f, height / 2f, width * 921f / 980f, color, shown, stroke, open)
    }
}

/** Microphone: the bird with its bill open and four sound bars in front of it. The bill opens and shuts, the bars pulse. */
internal class MicArt(c: Context, level: Float) : ArtView(c) {
    override val cycleMs = 2400L
    override val loop = true
    private val bird = Bird()
    var level = level; set(v) { field = v; invalidate() }
    private val bars = floatArrayOf(22f, 58f, 96f, 44f)

    override fun onMeasure(w: Int, h: Int) = size(57f + 16f + 250f, 250f * 680f / 980f)
    override fun onDraw(c: Canvas) {
        val cy = height / 2f
        p.color = if (Brand.dark) Brand.MELON else Brand.OAT     // by night the sound is the accent: oat bars would fight the oat bird
        for (i in bars.indices) {
            val pulse = if (still) 1f else 0.72f + 0.28f * abs(sin(2f * PI.toFloat() * (2f * t) + i * 1.3f))
            val h = dp(bars[i]) * pulse
            val x = dp(i * 16f)
            c.drawRoundRect(x, cy - h / 2, x + dp(9f), cy + h / 2, dp(5f), dp(5f), p)
        }
        val open = if (still) 0.7f else 0.35f + 0.35f * cos(2f * PI.toFloat() * t)
        val kit = dp(250f)
        bird.drawLevel(c, dp(73f) + kit / 2f, cy, kit * 921f / 980f, Brand.text, level, 20f, open)
    }
}

/**
 * Android's keyboard list ([pick] false: "On-screen keyboard", Myna's switch flips on) or its input method picker
 * ([pick] true: Myna's radio fills). [other] is the keyboard the person uses now; a ring pulses around Myna's control.
 */
internal class ImeArt(c: Context, private val pick: Boolean, private val other: String) : ArtView(c) {
    override val cycleMs = if (pick) 2200L else 2800L
    override val loop = true
    private val bird = Bird()
    private val rows = if (pick) 2 else 3

    override fun onMeasure(w: Int, h: Int) = size(368f, 8f + 45f + 74f * rows + 8f)
    override fun onDraw(c: Canvas) {
        p.color = Brand.card
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), dp(28f), dp(28f), p)
        c.drawText(if (pick) "Choose input method" else "On-screen keyboard", dp(24f), dp(8f + 16f + 12f), text(650, 15f, Art.muted))
        val names = if (pick) listOf(other, "Myna") else listOf(other, "Myna", "Voice typing")
        names.forEachIndexed { i, name -> row(c, i, name, me = name == "Myna" && i == 1) }
    }

    private fun row(c: Canvas, i: Int, name: String, me: Boolean) {
        val top = dp(8f + 45f + 74f * i)
        val cy = top + dp(37f)
        val alpha = if (me) 255 else 102
        if (me) { p.color = Art.key; c.drawRoundRect(dp(8f), top, width - dp(8f), top + dp(74f), dp(22f), dp(22f), p) }
        // the round picture on the left
        val ax = dp(24f + 22f)
        if (me) {
            p.color = Brand.MELON; c.drawCircle(ax, cy, dp(22f), p)
            bird.draw(c, ax, cy + dp(1f), dp(22.5f), Brand.INK)
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = dp(2f); p.color = withAlpha(Brand.text, alpha)
            c.drawCircle(ax, cy, dp(21f), p); p.style = Paint.Style.FILL
            if (i == 0) {
                val tp = text(800, 17f, withAlpha(Brand.text, alpha)).apply { textAlign = Paint.Align.CENTER }
                c.drawText(name.take(1).uppercase(), ax, cy - (tp.ascent() + tp.descent()) / 2, tp)
            } else Art.glyph(c, "mic", ax, cy, dp(18f), withAlpha(Brand.text, alpha), p)
        }
        val tp = text(700, 21f, withAlpha(Brand.text, alpha))
        c.drawText(name, dp(84f), cy - (tp.ascent() + tp.descent()) / 2, tp)

        val right = width - dp(24f)
        if (pick) {
            val r = dp(13f); val rx = right - r
            p.style = Paint.Style.STROKE; p.strokeWidth = dp(2.5f); p.color = withAlpha(Brand.text, alpha)
            c.drawCircle(rx, cy, r - dp(1.25f), p); p.style = Paint.Style.FILL
            val fill = if (!me) 0f else if (still) 1f else Art.ease(Art.seg(t, 0.12f, 0.3f)) * (1f - Art.seg(t, 0.9f, 0.98f))
            if (fill > 0f) c.drawCircle(rx, cy, dp(9f) * fill, p)
            if (me) ring(c, rx - r, cy - r, rx + r, cy + r)
        } else {
            val on = if (!me) 1f else if (still) 0f else Art.ease(Art.seg(t, 0.3f, 0.42f)) * (1f - Art.ease(Art.seg(t, 0.82f, 0.94f)))
            val l = right - dp(54f); val tp2 = cy - dp(16f)
            p.color = if (me) blend(Brand.text(77), Brand.text, on) else withAlpha(Brand.text, alpha)
            c.drawRoundRect(l, tp2, right, tp2 + dp(32f), dp(16f), dp(16f), p)
            p.color = Brand.onSolid
            val kx = l + dp(16f) + (dp(54f) - dp(32f)) * on
            c.drawCircle(kx, cy, dp(12f), p)
            if (me) ring(c, l, tp2, right, tp2 + dp(32f))
        }
    }

    /** The melon ring 9 dp outside Myna's control, pulsing. */
    private fun ring(c: Canvas, l: Float, t0: Float, r: Float, b: Float) {
        val pulse = if (still) 0f else (1f - cos(2f * PI.toFloat() * t * 2f)) / 2f
        val grow = dp(9f) + dp(3f) * pulse
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(3f); p.color = withAlpha(Brand.MELON, (255 * (1f - 0.5f * pulse)).toInt())
        val rect = RectF(l - grow, t0 - grow, r + grow, b + grow)
        c.drawRoundRect(rect, rect.height() / 2, rect.height() / 2, p)
        p.style = Paint.Style.FILL
    }

    private fun withAlpha(color: Int, a: Int) = Art.alpha(color, a)
    private fun blend(a: Int, b: Int, k: Float) = Color.argb(
        (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * k).toInt(), (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(), (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt())
}

/**
 * The words from the old keyboard as a loose pile of chips. Dashed while they wait ([filled] false; they bob a little),
 * filled with ink once they moved in (they fill one by one).
 */
internal class WordsArt(c: Context, private val words: List<String>, private val filled: Boolean) : ArtView(c) {
    override val cycleMs = if (filled) 160L * words.size + 200 else 3200L
    override val loop = !filled
    private val tilt = floatArrayOf(-3f, 2f, -1f, 3f, -2f, 1f, -2f, 2f, -1f, 2f, -3f)
    private val font = text(650, 18f, Brand.text)
    private val labels = words.map { w -> TextUtilsEllipsize.fit(w, font, dp(366f - 38f)) }
    private val widths = labels.map { font.measureText(it) + dp(34f + 4f) }
    private val rows = ArrayList<List<Int>>()

    private fun layoutRows(): List<List<Int>> {
        if (rows.isNotEmpty()) return rows
        var cur = ArrayList<Int>(); var w = 0f
        widths.forEachIndexed { i, cw ->
            val add = if (cur.isEmpty()) cw else cw + dp(8f)
            if (cur.isNotEmpty() && w + add > dp(366f)) { rows += cur; cur = ArrayList(); w = 0f }
            w += if (cur.isEmpty()) cw else cw + dp(8f); cur += i
        }
        if (cur.isNotEmpty()) rows += cur
        return rows
    }

    override fun onMeasure(w: Int, h: Int) {
        val n = layoutRows().size
        setMeasuredDimension(dp(366f).toInt(), (dp(46f) * n + dp(10f) * (n - 1) + dp(8f)).toInt())
    }

    override fun onDraw(c: Canvas) {
        val dash = DashPathEffect(floatArrayOf(dp(6f), dp(4.5f)), 0f)
        val fillCount = if (!filled) 0f else if (still) words.size.toFloat() else t * words.size
        layoutRows().forEachIndexed { r, row ->
            val total = row.sumOf { widths[it].toDouble() }.toFloat() + dp(8f) * (row.size - 1)
            var x = (width - total) / 2
            val top = dp(4f) + r * dp(56f)
            for (i in row) {
                val cw = widths[i]
                val bob = if (filled || still) 0f else dp(2.5f) * sin(2f * PI.toFloat() * t + i * 0.9f)
                val ink = (fillCount - i).coerceIn(0f, 1f)
                c.save()
                c.rotate(tilt[i % tilt.size], x + cw / 2, top + dp(23f) + bob)
                val rect = RectF(x + dp(1f), top + dp(1f) + bob, x + cw - dp(1f), top + dp(45f) + bob)
                if (ink > 0f) {
                    p.color = Brand.text((255 * ink).toInt())
                    c.drawRoundRect(rect, dp(22f), dp(22f), p)
                }
                if (ink < 1f) {
                    p.style = Paint.Style.STROKE; p.strokeWidth = dp(2f); p.pathEffect = dash
                    p.color = Brand.text((158 * (1f - ink)).toInt())
                    c.drawRoundRect(rect, dp(22f), dp(22f), p)
                    p.style = Paint.Style.FILL; p.pathEffect = null
                }
                font.color = if (ink > 0.5f) Brand.onSolid else Brand.text
                font.textAlign = Paint.Align.CENTER
                c.drawText(labels[i], x + cw / 2, rect.centerY() - (font.ascent() + font.descent()) / 2, font)
                c.restore()
                x += cw + dp(8f)
            }
        }
    }
}

/** Fits a word in [max] px with an ellipsis (a long phrase from an import must not break the pile). */
internal object TextUtilsEllipsize {
    fun fit(s: String, p: Paint, max: Float): String =
        android.text.TextUtils.ellipsize(s, TextPaint(p), max, android.text.TextUtils.TruncateAt.END).toString()
}

/**
 * A picture of Myna's keyboard. [shot] false: a finger glides h, e, y and "hey" appears above the keys (loops).
 * [shot] true: a screenshot drops in above the keyboard and waits as a chip to paste.
 */
internal class KeysArt(c: Context, private val shot: Boolean) : ArtView(c) {
    override val cycleMs = if (shot) 1300L else 3000L
    override val loop = !shot
    private val bird = Bird()
    private val room = if (shot) 100f else 0f       // space above (and below, to stay centred) for the screenshot
    private val W = 368f; private val pad = 7f; private val gap = 5f; private val kh = 44f; private val rg = 8f; private val top = 52f
    private val kw = (W - 2 * pad - 9 * gap) / 10; private val step = kw + gap
    private val H = top + 4 * (kh + rg)
    private val letter = text(500, 19f, Brand.text).apply { textAlign = Paint.Align.CENTER }
    private val fn = text(650, 15f, Brand.text).apply { textAlign = Paint.Align.CENTER }
    private val centres = HashMap<Char, Pair<Float, Float>>()

    override fun onMeasure(w: Int, h: Int) = size(W, H + 2 * room)

    private fun rowY(r: Int) = top + r * (kh + rg)

    override fun onDraw(c: Canvas) {
        c.save(); c.translate(0f, dp(room))
        p.color = Brand.card
        c.drawRoundRect(0f, 0f, dp(W), dp(H), dp(28f), dp(28f), p)
        Art.glyph(c, "grid", dp(14f + 12f), dp(top / 2), dp(24f), Brand.text, p)
        p.color = Brand.MELON; c.drawCircle(dp(W - 14f - 19f), dp(top / 2), dp(19f), p)
        bird.draw(c, dp(W - 14f - 19f), dp(top / 2 + 1f), dp(24f * 921f / 980f), Brand.INK)

        val glide = !shot
        val trail = if (!glide) 0f else if (still) 1f else Art.ease(Art.seg(t, 0.06f, 0.5f))
        val fade = if (!glide || still) 1f else 1f - Art.seg(t, 0.88f, 0.97f)

        "qwertyuiop".forEachIndexed { i, ch -> key(c, pad + i * step, rowY(0), kw, ch) }
        "asdfghjkl".forEachIndexed { i, ch -> key(c, pad + step / 2 + i * step, rowY(1), kw, ch) }
        fnKey(c, pad, rowY(2), kw * 1.5f, Art.key2, 22f) { cx, cy -> Art.glyph(c, "shift", cx, cy, dp(20f), Brand.text, p) }
        "zxcvbnm".forEachIndexed { i, ch -> key(c, pad + step * 1.5f + i * step, rowY(2), kw, ch) }
        fnKey(c, W - pad - kw * 1.5f, rowY(2), kw * 1.5f, Art.key2, 22f) { cx, cy -> Art.glyph(c, "del", cx, cy, dp(22f), Brand.text, p) }
        fnKey(c, pad, rowY(3), kw * 1.5f, Art.key2, 22f) { cx, cy -> c.drawText("?123", cx, cy - (fn.ascent() + fn.descent()) / 2, fn) }
        fnKey(c, pad + step * 1.5f, rowY(3), kw, Art.key2, 22f) { cx, cy -> c.drawText(",", cx, cy - (fn.ascent() + fn.descent()) / 2, fn) }
        fnKey(c, pad + step * 2.5f, rowY(3), W - 2 * pad - step * 5f, Art.key, 8f) { _, _ -> }
        fnKey(c, W - pad - kw * 1.5f - step, rowY(3), kw, Art.key2, 22f) { cx, cy -> c.drawText(".", cx, cy - (fn.ascent() + fn.descent()) / 2, fn) }
        fnKey(c, W - pad - kw * 1.5f, rowY(3), kw * 1.5f, Brand.MELON, 24f) { cx, cy -> Art.glyph(c, "enter", cx, cy, dp(22f), Brand.INK, p) }

        if (glide && trail > 0f) drawTrail(c, trail, fade)
        // the letters go over the trail, like the design's darken blend
        for ((ch, xy) in centres) c.drawText(ch.toString(), dp(xy.first), dp(xy.second) - (letter.ascent() + letter.descent()) / 2, letter)
        if (glide) {
            val word = if (still) 1f else Art.seg(t, 0.5f, 0.58f) * fade
            if (word > 0f) {
                val tp = text(700, 18f, Brand.text((255 * word).toInt())).apply { textAlign = Paint.Align.CENTER }
                c.drawText("hey", dp(W / 2), dp(top / 2) - (tp.ascent() + tp.descent()) / 2, tp)
            }
        } else drawShot(c)
        c.restore()
    }

    private fun key(c: Canvas, x: Float, y: Float, w: Float, ch: Char) {
        p.color = Art.shade
        c.drawRoundRect(dp(x), dp(y + 1f), dp(x + w), dp(y + kh + 1f), dp(8f), dp(8f), p)
        p.color = Art.key
        c.drawRoundRect(dp(x), dp(y), dp(x + w), dp(y + kh), dp(8f), dp(8f), p)
        centres[ch] = (x + w / 2) to (y + kh / 2)
    }

    private fun fnKey(c: Canvas, x: Float, y: Float, w: Float, color: Int, r: Float, label: (Float, Float) -> Unit) {
        p.color = Art.shade
        c.drawRoundRect(dp(x), dp(y + 1f), dp(x + w), dp(y + kh + 1f), dp(r), dp(r), p)
        p.color = color
        c.drawRoundRect(dp(x), dp(y), dp(x + w), dp(y + kh), dp(r), dp(r), p)
        label(dp(x + w / 2), dp(y + kh / 2))
    }

    private fun drawTrail(c: Canvas, k: Float, fade: Float) {
        val pts = "hey".map { centres[it]!! }
        val path = Path().apply {
            moveTo(dp(pts[0].first), dp(pts[0].second))
            for (i in 1 until pts.size) lineTo(dp(pts[i].first), dp(pts[i].second))
        }
        val pm = PathMeasure(path, false)
        val part = Path(); pm.getSegment(0f, pm.length * k, part, true)
        val a = (255 * fade).toInt()
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(9f); p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        p.color = Color.argb((217 * fade).toInt(), 255, 152, 124)
        c.drawPath(part, p)
        p.style = Paint.Style.FILL
        p.color = Color.argb(a, 255, 152, 124)
        c.drawCircle(dp(pts[0].first), dp(pts[0].second), dp(7f), p)
        if (k >= 1f) {
            val (ex, ey) = pts.last()
            p.color = Color.argb((89 * fade).toInt(), 255, 152, 124); c.drawCircle(dp(ex), dp(ey), dp(19f), p)
            p.style = Paint.Style.STROKE; p.strokeWidth = dp(4f); p.color = Color.argb(a, 255, 152, 124)
            c.drawCircle(dp(ex), dp(ey), dp(19f), p); p.style = Paint.Style.FILL
        }
    }

    /** The screenshot card above the keyboard and the "Screenshot" chip in the strip. */
    private fun drawShot(c: Canvas) {
        val drop = if (still) 1f else Art.ease(Art.seg(t, 0f, 0.5f))
        val chip = if (still) 1f else Art.ease(Art.seg(t, 0.42f, 0.75f))
        // the card: 66 x 92, tilted -7 degrees, centred, its top 90 dp above the keyboard
        c.save()
        val cx = dp(W / 2); val cardTop = dp(-90f) - dp(60f) * (1f - drop)
        c.rotate(-7f, cx, cardTop + dp(46f))
        val a = (255 * Art.seg(drop, 0f, 0.4f)).toInt()
        miniShot(c, cx - dp(33f), cardTop, dp(66f), dp(92f), a, dp(12f))
        c.restore()
        if (chip <= 0f) return
        val label = text(600, 16f, Brand.text((255 * chip).toInt()))
        val lw = label.measureText("Screenshot")
        val w = dp(12f) + dp(19f) + dp(8f) + lw + dp(8f) + dp(26f) + dp(8f) + dp(16f) + dp(10f)
        val l = (width - w) / 2; val t0 = dp(top / 2 - 19f)
        c.save(); c.scale(0.94f + 0.06f * chip, 0.94f + 0.06f * chip, width / 2f, dp(top / 2))
        p.color = Art.alpha(Art.key2, (255 * chip).toInt())
        c.drawRoundRect(l, t0, l + w, t0 + dp(38f), dp(19f), dp(19f), p)
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(1.5f); p.color = Brand.text((102 * chip).toInt())
        c.drawRoundRect(l, t0, l + w, t0 + dp(38f), dp(19f), dp(19f), p); p.style = Paint.Style.FILL
        var x = l + dp(12f)
        val cy = dp(top / 2)
        val ink = Brand.text((255 * chip).toInt())
        Art.glyph(c, "clip", x + dp(9.5f), cy, dp(19f), ink, p); x += dp(19f + 8f)
        c.drawText("Screenshot", x, cy - (label.ascent() + label.descent()) / 2, label); x += lw + dp(8f)
        miniShot(c, x, cy - dp(15f), dp(26f), dp(30f), (255 * chip).toInt(), dp(5f)); x += dp(26f + 8f)
        Art.glyph(c, "x", x + dp(8f), cy, dp(16f), ink, p)
        c.restore()
    }

    /** A tiny screenshot: a light card with two melon bars and an ink block. */
    private fun miniShot(c: Canvas, l: Float, t0: Float, w: Float, h: Float, a: Int, r: Float) {
        val s = w / 30f
        p.color = Color.argb(a, 255, 253, 248); c.drawRoundRect(l, t0, l + w, t0 + h, r, r, p)
        p.color = Color.argb(a, 255, 152, 124)
        c.drawRoundRect(l + 4 * s, t0 + 6 * s, l + 18 * s, t0 + 11 * s, 2 * s / 1.5f, 2 * s / 1.5f, p)
        c.drawRoundRect(l + 4 * s, t0 + 25 * s, l + 15 * s, t0 + 30 * s, 2 * s / 1.5f, 2 * s / 1.5f, p)
        p.color = Color.argb(a, 41, 35, 31)
        c.drawRoundRect(l + w - 4 * s - 17 * s, t0 + 14 * s, l + w - 4 * s, t0 + 22 * s, 2 * s / 1.5f, 2 * s / 1.5f, p)
    }
}

/** One dictation as it would be shared: its sound, its words, and two facts. The wave plays once as the words type in. */
internal class ClipArt(c: Context) : ArtView(c) {
    override val cycleMs = 2400L
    private val sentence = "Running ten minutes late, start without me."
    private val body = text(600, 21f, Brand.text).apply { letterSpacing = -0.01f }
    private val small = text(650, 15f, Brand.text)
    private val inner = 320f
    private val full = layout(sentence)
    private val n = 38
    private val heights = FloatArray(n) { i ->
        val env = sin((i + 1f) / (n + 1f) * PI.toFloat()) * 0.55f + 0.45f
        val v = abs(sin(i * 1.9f) * cos(i * 0.63f + 1f))
        8f + 56f * env * (0.25f + 0.75f * v)
    }

    private fun layout(s: String) = StaticLayout.Builder.obtain(s, 0, s.length, body, dp(inner).toInt())
        .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.3f).setIncludePad(false).build()

    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(dp(368f).toInt(), (dp(24f + 64f + 18f) + full.height + dp(20f + 1.5f + 16f + 19f + 22f)).toInt())

    override fun onDraw(c: Canvas) {
        p.color = Brand.card
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), dp(28f), dp(28f), p)
        val play = if (still) 1f else Art.seg(t, 0.05f, 0.95f)
        // the wave: 38 bars over the full width, the played part in ink
        val bw = (dp(inner) - dp(4f) * (n - 1)) / n
        for (i in 0 until n) {
            val x = dp(24f) + i * (bw + dp(4f))
            val h = dp(heights[i]); val cy = dp(24f + 32f)
            p.color = if ((i + 0.5f) / n <= play) Brand.text else Brand.text(64)
            c.drawRoundRect(x, cy - h / 2, x + bw, cy + h / 2, dp(3f), dp(3f), p)
        }
        val typed = sentence.substring(0, (sentence.length * play).toInt().coerceIn(0, sentence.length))
        c.save(); c.translate(dp(24f), dp(24f + 64f + 18f))
        (if (typed.length == sentence.length) full else layout(typed)).draw(c)
        c.restore()
        val lineY = dp(24f + 64f + 18f) + full.height + dp(20f)
        p.color = Brand.text(36)
        c.drawRect(dp(24f), lineY, width - dp(24f), lineY + dp(1.5f), p)
        val fy = lineY + dp(1.5f + 16f + 9.5f)
        val ty = fy - (small.ascent() + small.descent()) / 2
        Art.glyph(c, "lock", dp(24f + 9.5f), fy, dp(19f), Brand.text, p)
        c.drawText("Stored privately", dp(24f + 19f + 7f), ty, small)
        val dw = small.measureText("Delete anytime")
        c.drawText("Delete anytime", width - dp(24f) - dw, ty, small)
        Art.glyph(c, "bin", width - dp(24f) - dw - dp(7f + 9.5f), fy, dp(19f), Brand.text, p)
    }
}

/** The six steps as dots; the current one is a 20 dp bar and grows into place when the step changes. */
internal class StepDots(c: Context) : ArtView(c) {
    private var at = 0f
    private var anim: ValueAnimator? = null

    fun step(n: Int) {
        val to = n.toFloat()
        if (to == at) return
        anim?.cancel()
        if (still || !isAttachedToWindow || at == 0f) { at = to; invalidate(); return }
        anim = ValueAnimator.ofFloat(at, to).apply { duration = 320; addUpdateListener { at = it.animatedValue as Float; invalidate() }; start() }
    }

    override fun onMeasure(w: Int, h: Int) = size(6f * 5 + 20f + 6f * 5, 6f)
    override fun onDraw(c: Canvas) {
        var x = 0f
        for (i in 1..6) {
            val on = max(0f, 1f - abs(at - i))
            val w = dp(6f) + dp(14f) * on
            p.color = if (i <= at + 0.5f) Brand.text else Art.quiet
            c.drawRoundRect(x, 0f, x + w, dp(6f), dp(3f), dp(3f), p)
            x += w + dp(6f)
        }
    }

    override fun onDetachedFromWindow() { anim?.cancel(); super.onDetachedFromWindow() }
}
