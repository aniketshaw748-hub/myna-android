// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.aniket.voicebubble.Brand
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/**
 * Myna: turns words, or a photo, into a sticker, drawn on the phone with the fonts Android and Myna already have.
 * Everything is laid out on a 512x512 canvas and scaled, so a small preview looks exactly like the sticker sent.
 * Emoji in the words are drawn by the phone's emoji font. Worker thread.
 */
object MynaStickerMake {
    const val MAX_CHARS = 90
    private const val S = 512f

    enum class Style { MEME, BUBBLE, NEON, NOTE, NEWS, FRIED }

    /** [text] on one line of thought: no double spaces, at most [MAX_CHARS]; of a longer text its last words. Pure. */
    fun tidy(text: String): String {
        val t = text.replace('\uFFFC', ' ').trim().replace(Regex("[ \t]+"), " ").replace(Regex("\\s*\n\\s*"), "\n")
        if (t.length <= MAX_CHARS) return t
        val end = t.substring(t.length - MAX_CHARS)
        // from a whole word on: never half a word, never half an emoji
        val cut = end.indexOfFirst { it.isWhitespace() }
        return (if (cut in 0 until end.length - 1) end.substring(cut + 1) else if (end.first().isLowSurrogate()) end.substring(1) else end).trim()
    }

    /** The sticker of [text] in [style], [side] pixels wide and high, transparent where nothing is drawn. */
    fun text(c: Context, style: Style, text: String, side: Int = 512): Bitmap {
        val b = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        canvas.scale(side / S, side / S)
        when (style) {
            Style.MEME -> outlined(canvas, text.uppercase(Locale.ROOT), RectF(14f, 14f, 498f, 498f), 300f, Color.WHITE, Color.BLACK)
            Style.BUBBLE -> bubble(c, canvas, text)
            Style.NEON -> neon(c, canvas, text)
            Style.NOTE -> note(canvas, text)
            Style.NEWS -> news(canvas, text)
            Style.FRIED -> return fried(text, side)
        }
        return b
    }

    // ---------------------------------------------------------------- letters

    /** Android's condensed bold: the closest it has to the meme letters everybody knows. */
    private val condensed: Typeface by lazy { Typeface.create("sans-serif-condensed", Typeface.BOLD) }
    private val hand: Typeface by lazy { Typeface.create("casual", Typeface.NORMAL) }

    private fun paint(face: Typeface, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { typeface = face; this.color = color }

    private fun layout(t: String, p: TextPaint, w: Float, tight: Float) =
        StaticLayout.Builder.obtain(t, 0, t.length, p, w.toInt().coerceAtLeast(1)).setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false).setLineSpacing(0f, tight).setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build()

    /** [t] as big as it fits into [w] x [h] without breaking a word (a very long word breaks once it is at [MIN_SIZE]). */
    private fun fit(t: String, p: TextPaint, w: Float, h: Float, max: Float, tight: Float = 1f): StaticLayout {
        val words = t.split(' ', '\n').filter { it.isNotEmpty() }
        var lo = MIN_SIZE
        var hi = max
        repeat(9) {
            val mid = (lo + hi) / 2
            p.textSize = mid
            if (words.all { p.measureText(it) <= w } && layout(t, p, w, tight).height <= h) lo = mid else hi = mid
        }
        p.textSize = lo
        return layout(t, p, w, tight)
    }
    private const val MIN_SIZE = 26f

    private fun Canvas.at(x: Float, y: Float, l: StaticLayout) { save(); translate(x, y); l.draw(this); restore() }

    /** Meme letters: [fill] inside a thick [edge] line, in the middle of [box]. */
    private fun outlined(c: Canvas, t: String, box: RectF, max: Float, fill: Int, edge: Int, gravity: Float = 0.5f) {
        val p = paint(condensed, fill).apply { textScaleX = 0.94f; letterSpacing = 0.01f }
        val pad = 10f
        val l = fit(t, p, box.width() - 2 * pad, box.height() - 2 * pad, max, 0.94f)
        val x = box.left + pad
        val y = box.top + pad + (box.height() - 2 * pad - l.height) * gravity
        p.style = Paint.Style.STROKE
        p.strokeJoin = Paint.Join.ROUND
        p.strokeWidth = (p.textSize * 0.17f).coerceIn(9f, 24f)
        p.color = edge
        c.at(x, y, l)
        p.style = Paint.Style.FILL
        p.color = fill
        c.at(x, y, l)
    }

    // ---------------------------------------------------------------- the styles

    private fun bubble(context: Context, c: Canvas, t: String) {
        val p = paint(Brand.typeface(context, 750), Brand.INK)
        val l = fit(t, p, 400f, 330f, 176f, 1.0f)
        val widest = (0 until l.lineCount).maxOf { l.getLineWidth(it) }
        val w = (widest + 84f).coerceIn(220f, 484f)
        val h = (l.height + 76f).coerceIn(150f, 410f)
        val top = (S - h - 62f) / 2
        val r = RectF((S - w) / 2, top, (S + w) / 2, top + h)
        val shape = Path().apply {
            addRoundRect(r, 58f, 58f, Path.Direction.CW)
            val tail = Path().apply {
                moveTo(r.left + w * 0.20f, r.bottom - 12f)
                quadTo(r.left + w * 0.20f, r.bottom + 42f, r.left + w * 0.09f, r.bottom + 60f)
                quadTo(r.left + w * 0.34f, r.bottom + 50f, r.left + w * 0.42f, r.bottom - 12f)
                close()
            }
            op(tail, Path.Op.UNION)
        }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Brand.INK; style = Paint.Style.STROKE; strokeWidth = 13f; strokeJoin = Paint.Join.ROUND }
        c.drawPath(shape, line)
        c.drawPath(shape, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        c.at((S - 400f) / 2, r.centerY() - l.height / 2f, l)
    }

    private fun neon(context: Context, c: Canvas, t: String) {
        val card = RectF(10f, 10f, 502f, 502f)
        c.drawRoundRect(card, 64f, 64f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, S, S, intArrayOf(0xFF2B0B4E.toInt(), 0xFF14062B.toInt(), 0xFF061B3A.toInt()), null, Shader.TileMode.CLAMP)
        })
        val p = paint(Brand.typeface(context, 700), Color.WHITE)
        val l = fit(t, p, 412f, 400f, 200f, 1.02f)
        val x = 50f
        val y = (S - l.height) / 2
        for ((radius, colour) in listOf(38f to 0xFFFF2BD6.toInt(), 20f to 0xFFFF2BD6.toInt(), 8f to 0xFFFF7BE9.toInt())) {
            p.maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL)
            p.color = colour
            c.at(x, y, l)
        }
        p.maskFilter = null
        p.color = 0xFFFFF0FC.toInt()
        c.at(x, y, l)
        // the tube around the card
        val tube = RectF(34f, 34f, 478f, 478f)
        val g = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 6f; color = 0xFF28E7FF.toInt() }
        g.maskFilter = BlurMaskFilter(14f, BlurMaskFilter.Blur.NORMAL); g.strokeWidth = 12f
        c.drawRoundRect(tube, 46f, 46f, g)
        g.maskFilter = null; g.strokeWidth = 5f; g.color = 0xFFC9FBFF.toInt()
        c.drawRoundRect(tube, 46f, 46f, g)
    }

    private fun note(c: Canvas, t: String) {
        c.save()
        c.rotate(-3.2f, S / 2, S / 2)
        val page = RectF(42f, 50f, 470f, 478f)
        c.drawRoundRect(RectF(page).apply { offset(5f, 9f) }, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000; maskFilter = BlurMaskFilter(10f, BlurMaskFilter.Blur.NORMAL)
        })
        c.drawRoundRect(page, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, page.top, 0f, page.bottom, 0xFFFFF3A6.toInt(), 0xFFFFE673.toInt(), Shader.TileMode.CLAMP)
        })
        val rule = Paint().apply { color = 0x2E2B5DA8; strokeWidth = 2.5f }
        var y = page.top + 96f
        while (y < page.bottom - 20f) { c.drawLine(page.left + 14f, y, page.right - 14f, y, rule); y += 52f }
        // a strip of tape
        c.save()
        c.rotate(2.5f, S / 2, page.top)
        c.drawRect(S / 2 - 72f, page.top - 24f, S / 2 + 72f, page.top + 22f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCEFE7D2.toInt() })
        c.restore()
        val p = paint(hand, 0xFF1D3A8A.toInt()).apply { isFakeBoldText = true }
        val l = fit(t, p, 372f, 352f, 180f, 1.05f)
        c.at(page.left + 28f, page.top + 40f + (page.height() - 56f - l.height) / 2, l)
        c.restore()
    }

    private fun news(c: Canvas, t: String) {
        val red = 0xFFD3131B.toInt()
        val p = paint(condensed, 0xFF111111.toInt()).apply { textScaleX = 0.96f }
        val l = fit(t.uppercase(Locale.ROOT), p, 460f, 270f, 170f, 0.96f)
        val body = l.height + 40f
        val whole = 84f + body + 46f
        val top = (S - whole) / 2
        val all = RectF(6f, top, 506f, top + whole)
        val clip = Path().apply { addRoundRect(all, 18f, 18f, Path.Direction.CW) }
        c.drawPath(clip, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 10f })
        c.save()
        c.clipPath(clip)
        c.drawRect(all, Paint().apply { color = Color.WHITE })
        c.drawRect(all.left, top, all.right, top + 84f, Paint().apply { color = red })
        val head = paint(condensed, Color.WHITE).apply { textSize = 56f; letterSpacing = 0.02f }
        c.drawText("BREAKING NEWS", 24f, top + 62f, head)
        // LIVE, in its own white box at the right
        val live = paint(condensed, red).apply { textSize = 30f }
        val lw = live.measureText("LIVE")
        val box = RectF(all.right - lw - 62f, top + 22f, all.right - 18f, top + 64f)
        if (24f + head.measureText("BREAKING NEWS") < box.left - 8f) {
            c.drawRoundRect(box, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            c.drawCircle(box.left + 16f, box.centerY(), 7f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = red })
            c.drawText("LIVE", box.left + 29f, box.centerY() + 11f, live)
        }
        c.at(all.left + 20f, top + 84f + 20f, l)
        c.drawRect(all.left, all.bottom - 46f, all.right, all.bottom, Paint().apply { color = 0xFF14171F.toInt() })
        c.drawRect(all.left, all.bottom - 46f, all.left + 12f, all.bottom, Paint().apply { color = red })
        val foot = paint(condensed, 0xFFFFD84A.toInt()).apply { textSize = 28f }
        c.drawText("SOURCES: TRUST ME BRO", all.left + 30f, all.bottom - 14f, foot)
        c.restore()
    }

    /** Deep-fried: too much colour, too much contrast, grain, and a picture saved far too often. */
    private fun fried(t: String, side: Int): Bitmap {
        val n = 512
        val base = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(base)
        val star = Path()
        val r = Random(7)
        val spikes = 22
        for (i in 0 until spikes * 2) {
            val a = Math.PI * i / spikes
            val d = if (i % 2 == 0) 236f + r.nextInt(18) else 178f + r.nextInt(16)
            val x = S / 2 + (d * cos(a)).toFloat()
            val y = S / 2 + (d * sin(a)).toFloat()
            if (i == 0) star.moveTo(x, y) else star.lineTo(x, y)
        }
        star.close()
        c.drawPath(star, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(S / 2, S / 2, 250f, intArrayOf(0xFFFFE95A.toInt(), 0xFFFF9A1F.toInt(), 0xFFE0340E.toInt()), null, Shader.TileMode.CLAMP)
        })
        c.drawPath(star, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 9f; strokeJoin = Paint.Join.ROUND; color = 0xFF5A0B00.toInt() })
        outlined(c, t.uppercase(Locale.ROOT), RectF(66f, 96f, 446f, 416f), 210f, 0xFFFFF7C9.toInt(), 0xFF7A0F00.toInt())

        // the frying: colour and contrast up, saved as a very bad JPEG at half size, blown up again, grain on top
        val k = 1.75f
        val off = -88f
        val hot = ColorMatrix().apply { setSaturation(2.6f) }
        hot.postConcat(ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, off + 14f, 0f, k, 0f, 0f, off, 0f, 0f, k, 0f, off - 16f, 0f, 0f, 0f, 1f, 0f)))
        val flat = Bitmap.createBitmap(n / 2, n / 2, Bitmap.Config.ARGB_8888)
        Canvas(flat).apply {
            drawColor(0xFFFF9A1F.toInt())
            drawBitmap(base, null, RectF(0f, 0f, n / 2f, n / 2f), Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(hot) })
        }
        val jpeg = ByteArrayOutputStream().also { flat.compress(Bitmap.CompressFormat.JPEG, 11, it) }.toByteArray()
        val bad = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: flat
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val o = Canvas(out)
        o.scale(side / S, side / S)
        val all = RectF(0f, 0f, S, S)
        o.drawBitmap(bad, null, all, Paint(Paint.FILTER_BITMAP_FLAG))
        val grain = Paint()
        repeat(2600) {
            grain.color = if (r.nextBoolean()) 0x44FFFFFF else 0x4A4A0000
            val x = r.nextInt(n).toFloat()
            val y = r.nextInt(n).toFloat()
            o.drawRect(x, y, x + 3f, y + 3f, grain)
        }
        // cut out along the star again
        o.drawBitmap(base, null, all, Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
        return out
    }

    // ---------------------------------------------------------------- from a photo

    /** Some of [b] is see-through: it can have the white sticker edge. Looks at a grid of points. */
    fun seeThrough(b: Bitmap): Boolean {
        if (!b.hasAlpha()) return false
        for (y in 0 until 24) for (x in 0 until 24)
            if (Color.alpha(b.getPixel((b.width - 1) * x / 23, (b.height - 1) * y / 23)) < 128) return true
        return false
    }

    /**
     * The sticker of a photo: [place] says where the whole photo lies on the 512x512 canvas (what is outside is cut off),
     * [top] and [bottom] are meme lines, [edge] draws the white sticker edge around a see-through picture.
     */
    fun photo(photo: Bitmap, place: RectF, top: String, bottom: String, edge: Boolean): Bitmap {
        val n = S.toInt()
        val pic = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(pic)
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val clear = seeThrough(photo)
        if (!clear) c.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, S, S), 40f, 40f, Path.Direction.CW) })
        c.drawBitmap(photo, null, place, p)
        val out = if (clear && edge) withEdge(pic) else pic
        lines(Canvas(out), top, bottom)
        return out
    }

    fun lines(c: Canvas, top: String, bottom: String) {
        if (top.isNotBlank()) outlined(c, tidy(top).uppercase(Locale.ROOT), RectF(10f, 8f, 502f, 176f), 104f, Color.WHITE, Color.BLACK, gravity = 0f)
        if (bottom.isNotBlank()) outlined(c, tidy(bottom).uppercase(Locale.ROOT), RectF(10f, 336f, 502f, 504f), 104f, Color.WHITE, Color.BLACK, gravity = 1f)
    }

    /** [pic] with the white edge stickers have: its shape in white, drawn all around, under it. */
    private fun withEdge(pic: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(pic.width, pic.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val white = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN) }
        // a little smaller, so the edge fits on the canvas where the picture touches its side
        val room = RectF(EDGE, EDGE, S - EDGE, S - EDGE)
        for (i in 0 until 28) {
            val a = 2 * Math.PI * i / 28
            c.drawBitmap(pic, null, RectF(room).apply { offset((EDGE * cos(a)).toFloat(), (EDGE * sin(a)).toFloat()) }, white)
        }
        c.drawBitmap(pic, null, room, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
    private const val EDGE = 11f
}
