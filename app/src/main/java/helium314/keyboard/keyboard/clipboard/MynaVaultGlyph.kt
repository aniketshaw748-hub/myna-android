// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils

/**
 * Myna: the Vault page's icons (design B2), filled duotone in the Myna family: the shape in [color] at low alpha, the
 * detail in [color]. Drawn on a 24-unit grid scaled to [sizeDp]: key, text, picture, file, user, plus.
 */
internal class MynaVaultGlyph(private val kind: Int, color: Int, private val dp: Float, private val sizeDp: Float = 22f) : Drawable() {
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
    private val soft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = ColorUtils.setAlphaComponent(color, (android.graphics.Color.alpha(color) * 0.36f).toInt()); style = Paint.Style.FILL
    }
    private val r = RectF()
    private val path = Path()

    /** A new colour for the same icon (a row bound to another palette or state), without a new layout. */
    fun tint(color: Int) {
        if (solid.color == color) return
        solid.color = color
        soft.color = ColorUtils.setAlphaComponent(color, (android.graphics.Color.alpha(color) * 0.36f).toInt())
        invalidateSelf()
    }

    override fun getIntrinsicWidth() = (sizeDp * dp).toInt()
    override fun getIntrinsicHeight() = (sizeDp * dp).toInt()

    override fun draw(c: Canvas) {
        val s = minOf(bounds.width(), bounds.height()) / 24f
        c.save()
        c.translate(bounds.exactCenterX() - 12 * s, bounds.exactCenterY() - 12 * s)
        c.scale(s, s)
        when (kind) {
            KEY -> {
                c.drawCircle(8f, 12f, 6f, soft)
                rr(c, 12.5f, 10.6f, 22.7f, 13.8f, 1f, solid)
                rr(c, 17.8f, 12.6f, 20.4f, 17.2f, 1f, solid)
                c.drawCircle(7.6f, 12f, 2.2f, solid)
            }
            TEXT -> {
                rr(c, 2.5f, 3.5f, 21.5f, 20.5f, 3.5f, soft)
                rr(c, 6f, 8f, 18f, 10f, 1f, solid)
                rr(c, 6f, 11.6f, 18f, 13.6f, 1f, solid)
                rr(c, 6f, 15.2f, 13.5f, 17.2f, 1f, solid)
            }
            PICTURE -> {
                rr(c, 2.5f, 4f, 21.5f, 20f, 3.5f, soft)
                path.reset()
                path.moveTo(4.5f, 18f); path.lineTo(9.7f, 11.6f); path.lineTo(13.3f, 15.8f); path.lineTo(15.7f, 13.2f)
                path.lineTo(19.5f, 18f); path.close()
                c.drawPath(path, solid)
                c.drawCircle(16.4f, 8.6f, 1.9f, solid)
            }
            FILE -> {
                rr(c, 4.2f, 2.5f, 19.5f, 21.8f, 1.8f, soft)
                path.reset()
                path.moveTo(14f, 2.5f); path.lineTo(19.5f, 8f); path.lineTo(14f, 8f); path.close()
                c.drawPath(path, solid)
                rr(c, 7.4f, 12.4f, 16f, 14.3f, 0.9f, solid)
                rr(c, 7.4f, 16f, 13.4f, 17.9f, 0.9f, solid)
            }
            USER -> {
                c.save()
                c.clipRect(0f, 0f, 24f, 21f)
                r.set(3.5f, 13.4f, 20.5f, 28.6f); c.drawOval(r, soft)
                c.restore()
                c.drawCircle(12f, 7.6f, 4.4f, solid)
            }
            PLUS -> {
                c.drawCircle(12f, 12f, 10f, soft)
                rr(c, 10.9f, 6.5f, 13.1f, 17.5f, 1.1f, solid)
                rr(c, 6.5f, 10.9f, 17.5f, 13.1f, 1.1f, solid)
            }
            ARROW -> {
                rr(c, 5f, 10.8f, 17.5f, 13.2f, 1.2f, solid)
                path.reset()
                path.moveTo(12.2f, 6f); path.lineTo(19f, 12f); path.lineTo(12.2f, 18f); path.lineTo(12.2f, 15f)
                path.lineTo(15.6f, 12f); path.lineTo(12.2f, 9f); path.close()
                c.drawPath(path, solid)
            }
        }
        c.restore()
    }

    private fun rr(c: Canvas, l: Float, t: Float, rt: Float, b: Float, rad: Float, p: Paint) {
        r.set(l, t, rt, b); c.drawRoundRect(r, rad, rad, p)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        const val KEY = 0; const val TEXT = 1; const val PICTURE = 2; const val FILE = 3; const val USER = 4; const val PLUS = 5
        const val ARROW = 6
    }
}
