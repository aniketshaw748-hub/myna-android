// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import com.aniket.voicebubble.Brand
import helium314.keyboard.latin.utils.prefs
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Myna: "Playful touches" (Settings > Appearance, on by default): a melon glow that fades out of each key as the finger
 * leaves it, and a small shower of the emoji picked in the strip (more of it for a celebration).
 *
 * Everything is drawn in a view's overlay: the keyboard itself is not drawn again for it, no touch ever lands on it and
 * nothing waits for it, so typing is as fast as without. Off when the phone's animations are off or it is saving power.
 */
object MynaFun {
    const val PREF = "myna_playful"
    const val DEFAULT = true
    private const val GLOW_MS = 190f
    private const val MAX_GLOWS = 6
    private const val SHOWER_MS = 1100f
    private const val FEW = 9
    private const val MANY = 26
    private val CELEBRATIONS = setOf("🎉", "🎂", "🥳", "🎊", "🏆", "🎁", "💯", "🔥")

    @Volatile private var on: Boolean? = null
    private var checkedAt = 0L

    /** The switch and the phone's own settings, looked up at most every two seconds (this is on the typing path). */
    private fun allowed(c: Context): Boolean {
        val now = SystemClock.uptimeMillis()
        on?.let { if (now - checkedAt < 2000) return it }
        checkedAt = now
        return (c.prefs().getBoolean(PREF, DEFAULT) && ValueAnimator.areAnimatorsEnabled()
            && c.getSystemService(PowerManager::class.java)?.isPowerSaveMode != true).also { on = it }
    }

    // ---- the glow

    private var glow: Glow? = null

    /** The finger left [key] of [view]. */
    @JvmStatic
    fun released(view: View, key: Key) {
        if (key.isSpacer || !allowed(view.context)) return
        val g = glow?.takeIf { it.view === view } ?: Glow(view).also { glow?.stop(); glow = it }
        g.add(key.drawX + view.paddingLeft, key.y + view.paddingTop, key.drawWidth, key.height)
    }

    /** The keyboard's view goes: nothing keeps it. */
    @JvmStatic
    fun release() { glow?.stop(); glow = null }

    private abstract class Playing(val view: View) : Drawable() {
        private var running = false
        /** Draws the frame at [now] (uptime ms); false when all is over. */
        abstract fun frame(c: Canvas, now: Long): Boolean
        protected fun play() {
            setBounds(0, 0, view.width, view.height)
            if (!running) { running = true; view.overlay.add(this) }
            invalidateSelf()
        }
        fun stop() { if (running) { running = false; view.overlay.remove(this) } }
        override fun draw(canvas: Canvas) {
            if (frame(canvas, SystemClock.uptimeMillis())) view.postOnAnimation { invalidateSelf() }
            else view.post { if (!frameLeft()) stop() }
        }
        protected abstract fun frameLeft(): Boolean
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private class Glow(view: View) : Playing(view) {
        private val x = IntArray(MAX_GLOWS); private val y = IntArray(MAX_GLOWS)
        private val w = IntArray(MAX_GLOWS); private val h = IntArray(MAX_GLOWS)
        private val at = LongArray(MAX_GLOWS)
        private var next = 0
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Brand.MELON }
        private val density = view.resources.displayMetrics.density

        fun add(kx: Int, ky: Int, kw: Int, kh: Int) {
            x[next] = kx; y[next] = ky; w[next] = kw; h[next] = kh; at[next] = SystemClock.uptimeMillis()
            next = (next + 1) % MAX_GLOWS
            play()
        }

        override fun frameLeft(): Boolean { val now = SystemClock.uptimeMillis(); return at.any { now - it < GLOW_MS } }

        override fun frame(c: Canvas, now: Long): Boolean {
            var left = false
            for (i in 0 until MAX_GLOWS) {
                val t = (now - at[i]) / GLOW_MS
                if (t >= 1f) continue
                left = true
                val gone = 1f - (1f - t) * (1f - t) // fast at first, then soft
                paint.alpha = (90 * (1f - gone)).toInt()
                val inset = density * (2f - 2.5f * gone) // it opens a little as it fades
                val r = min(w[i], h[i]) * 0.24f
                c.drawRoundRect(x[i] + inset, y[i] + inset, x[i] + w[i] - inset, y[i] + h[i] - inset, r, r, paint)
            }
            return left
        }
    }

    // ---- the shower

    /** [emoji] was picked from its cell at the right of the suggestion [strip]: it falls over the keys. */
    @JvmStatic
    fun shower(strip: View?, emoji: String) {
        val root = strip?.takeIf { it.isAttachedToWindow }?.rootView ?: return
        if (root.width == 0 || !allowed(root.context)) return
        val a = IntArray(2); val b = IntArray(2)
        root.getLocationInWindow(a); strip.getLocationInWindow(b)
        val fromEdge = 72 * root.resources.displayMetrics.density // the bird key and half the emoji cell
        val x = b[0] - a[0] + (if (strip.layoutDirection == View.LAYOUT_DIRECTION_RTL) fromEdge else strip.width - fromEdge)
        Shower(root, emoji, x, b[1] - a[1] + strip.height * 0.6f, if (emoji in CELEBRATIONS) MANY else FEW).start()
    }

    private class Shower(view: View, private val emoji: String, private val x: Float, private val y: Float, n: Int) : Playing(view) {
        private val d = view.resources.displayMetrics.density
        private val start = SystemClock.uptimeMillis()
        private val random = Random()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        // out of the cell in a fan towards the keys; speeds in dp/s
        private val angle = FloatArray(n) { (PI * (0.12 + 0.76 * (it + random.nextFloat()) / n)).toFloat() }
        private val speed = FloatArray(n) { 130f + 210f * random.nextFloat() }
        private val size = FloatArray(n) { 13f + 13f * random.nextFloat() }
        private val spin = FloatArray(n) { (random.nextFloat() - 0.5f) * 260f }

        fun start() = play()
        override fun frameLeft() = SystemClock.uptimeMillis() - start < SHOWER_MS

        override fun frame(c: Canvas, now: Long): Boolean {
            val t = (now - start) / SHOWER_MS
            if (t >= 1f) return false
            val s = t * SHOWER_MS / 1000f
            paint.alpha = (255 * (1f - t) * min(1f, t * 12f)).toInt()
            for (i in angle.indices) {
                val px = x + (view.width / 2f - x) * 0.45f * t + cos(angle[i]) * speed[i] * s * d // towards the middle: the cell is at the edge
                val py = y + (sin(angle[i]) * speed[i] * 0.35f * s + 260f * s * s) * d
                paint.textSize = size[i] * d
                c.save()
                c.rotate(spin[i] * s, px, py)
                c.drawText(emoji, px, py, paint)
                c.restore()
            }
            return true
        }
    }
}
