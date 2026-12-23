// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.os.Build
import com.aniket.voicebubble.VaultInsert
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Myna: makes any picture or animation a sticker WhatsApp takes ([MynaStickerWebp]'s rules). In order:
 * 1. a file that already fits goes as it is, byte for byte (the user's own WhatsApp stickers);
 * 2. an animated WebP of nearly the right size only gets a 512x512 canvas, its pictures are not encoded again;
 * 3. everything else is drawn on a transparent 512x512 canvas and encoded, with less quality and fewer frames a second
 *    until it is small enough.
 * Runs on a worker thread; it can take a second or two for a long animation.
 */
object MynaStickerFit {
    /** Below this an animation would look small on the 512 canvas: it is scaled up and encoded again. */
    private const val RECANVAS_MIN_SIDE = 380
    private const val SAFETY = 0.97f
    private const val MAX_DECODE_SIDE = 2048

    /** Quality and frames a second, best first. */
    private class Step(val quality: Int, val fps: Int)
    private val STEPS = listOf(Step(80, 30), Step(70, 25), Step(60, 20), Step(50, 15), Step(40, 12), Step(30, 10), Step(20, 8), Step(10, 6), Step(5, 4))

    /** The file is an animation (a WebP or GIF with more than one frame). */
    fun isAnimated(b: ByteArray): Boolean = MynaStickerWebp.info(b)?.animated ?: MynaStickerGif.info(b)?.animated ?: false

    /** [b] as a sticker for WhatsApp; null when it is no picture this phone can read. */
    fun forWhatsApp(b: ByteArray, crisp: Boolean = false): ByteArray? {
        if (MynaStickerWebp.fitsWhatsApp(b) && readable(b)) return b
        val webp = MynaStickerWebp.info(b)
        if (webp?.animated == true) {
            if (maxOf(webp.width, webp.height) >= RECANVAS_MIN_SIDE)
                MynaStickerWebp.recanvas(b)?.takeIf { MynaStickerWebp.fitsWhatsApp(it) }?.let { return it }
            return encode(WebpFrames(b, webp))
        }
        if (MynaStickerGif.info(b)?.animated == true) return gifFrames(b)?.let { encode(it) }
        return still(decode(b) ?: return null, crisp)
    }

    /** A still PNG of [b] (the first frame of an animation) for boxes that take no WebP. */
    fun png(b: ByteArray): ByteArray? {
        val src = decode(b) ?: return null
        return ByteArrayOutputStream().also { square(src).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** The header can lie: the phone's decoder reads the first frame. */
    private fun readable(b: ByteArray) = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        o.outWidth > 0
    }.getOrDefault(false)

    /** The picture (or first frame) of [b] as a plain bitmap, at most [maxSide] pixels on its longer side. */
    fun decode(b: ByteArray, maxSide: Int = 1024): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(b))) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val long = maxOf(info.size.width, info.size.height)
            if (long > maxSide) d.setTargetSize((info.size.width.toLong() * maxSide / long).toInt().coerceAtLeast(1),
                (info.size.height.toLong() * maxSide / long).toInt().coerceAtLeast(1))
        }
    }.getOrNull() ?: runCatching { BitmapFactory.decodeByteArray(b, 0, b.size) }.getOrNull()

    /** [src] in the middle of a transparent 512x512 picture, as big as it fits. */
    private fun square(src: Bitmap): Bitmap {
        if (src.width == MynaStickerWebp.SIDE && src.height == MynaStickerWebp.SIDE && src.config == Bitmap.Config.ARGB_8888) return src
        return Bitmap.createBitmap(MynaStickerWebp.SIDE, MynaStickerWebp.SIDE, Bitmap.Config.ARGB_8888).also { drawFitted(src, Canvas(it)) }
    }

    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

    private fun drawFitted(src: Bitmap, c: Canvas) {
        val side = MynaStickerWebp.SIDE.toFloat()
        val k = side / maxOf(src.width, src.height)
        val w = src.width * k
        val h = src.height * k
        c.drawBitmap(src, null, RectF((side - w) / 2, (side - h) / 2, (side + w) / 2, (side + h) / 2), smooth)
    }

    /** A still sticker of at most 100 KB. [crisp]: flat art and letters, kept without loss when that is small enough. */
    fun still(src: Bitmap, crisp: Boolean = false): ByteArray? {
        val pic = square(src)
        val limit = (MynaStickerWebp.MAX_STILL_BYTES * SAFETY).toInt()
        if (crisp && Build.VERSION.SDK_INT >= 30) {
            val out = ByteArrayOutputStream()
            if (pic.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 60, out) && out.size() in 1..limit) return out.toByteArray()
        }
        for (q in intArrayOf(95, 88, 80, 70, 60, 50, 40, 30, 20, 10, 1)) {
            val b = lossy(pic, q) ?: return null
            if (b.size <= limit) return b
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun lossy(b: Bitmap, quality: Int): ByteArray? {
        val out = ByteArrayOutputStream(32 * 1024)
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        return if (b.compress(format, quality, out) && out.size() > 0) out.toByteArray() else null
    }

    // ---------------------------------------------------------------- animations

    /** An animation's frames as whole pictures, in order. */
    private interface Frames {
        val times: List<Int>
        /** Calls [each] with every frame's index and picture (valid only during the call) until it returns false. */
        fun walk(each: (Int, Bitmap) -> Boolean)
    }

    /** Frames of an animated WebP: each compressed picture is decoded alone and put on the canvas as the file says. */
    private class WebpFrames(b: ByteArray, private val info: MynaStickerWebp.Info) : Frames {
        private val frames = MynaStickerWebp.frames(b)
        override val times = frames.map { it.durationMs }

        override fun walk(each: (Int, Bitmap) -> Boolean) {
            if (info.width > MAX_DECODE_SIDE || info.height > MAX_DECODE_SIDE) return
            val canvas = Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888)
            val c = Canvas(canvas)
            val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
            val wipe = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
            for ((i, f) in frames.withIndex()) {
                val file = MynaStickerWebp.stillFile(f)
                val pic = BitmapFactory.decodeByteArray(file, 0, file.size)
                if (pic != null) c.drawBitmap(pic, f.x.toFloat(), f.y.toFloat(), if (f.blend) null else replace)
                if (!each(i, canvas)) return
                if (f.clear) c.drawRect(f.x.toFloat(), f.y.toFloat(), (f.x + f.width).toFloat(), (f.y + f.height).toFloat(), wipe)
            }
        }
    }

    /** Frames of a GIF, drawn by android.graphics.Movie (it keeps the transparency). */
    @Suppress("DEPRECATION")
    private fun gifFrames(b: ByteArray): Frames? {
        val plain = MynaStickerGif.withPlainDelays(b)
        val info = MynaStickerGif.info(plain) ?: return null
        val movie = Movie.decodeByteArray(plain, 0, plain.size) ?: return null
        val w = movie.width()
        val h = movie.height()
        if (w !in 1..MAX_DECODE_SIDE || h !in 1..MAX_DECODE_SIDE) return null
        return object : Frames {
            override val times = info.timesMs
            override fun walk(each: (Int, Bitmap) -> Boolean) {
                val pic = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(pic)
                var start = 0
                for ((i, ms) in times.withIndex()) {
                    movie.setTime(start + maxOf(1, ms / 2))
                    start += ms
                    c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    movie.draw(c, 0f, 0f)
                    if (!each(i, pic)) return
                }
            }
        }
    }

    private fun encode(src: Frames): ByteArray? {
        val times = MynaStickerWebp.fitTimes(src.times)
        if (times.isEmpty()) return null
        val limit = (MynaStickerWebp.MAX_ANIMATED_BYTES * SAFETY).toInt()
        // three frames tell about how big each step will be, so the steps that can't fit are not tried
        val wanted = setOf(times.size / 6, times.size / 2, times.size * 5 / 6)
        val samples = ArrayList<Bitmap>()
        src.walk { i, pic -> if (i in wanted) samples += square(pic).let { if (it === pic) pic.copy(Bitmap.Config.ARGB_8888, false) else it }; i < wanted.max() }
        if (samples.isEmpty()) return null
        val first = STEPS.indexOfFirst { s ->
            val each = samples.sumOf { (lossy(it, s.quality)?.size ?: 0) + 24 } / samples.size
            each.toLong() * MynaStickerWebp.thin(times, s.fps).size <= limit * 1.05
        }.let { if (it < 0) STEPS.size - 1 else it }
        for (s in STEPS.drop(first)) encodeStep(src, times, s, limit)?.let { return it }
        return still(samples.first()) // even the smallest moving version is too big: its picture
    }

    /** One try at [s]; null as soon as it is over [limit]. */
    private fun encodeStep(src: Frames, times: List<Int>, s: Step, limit: Int): ByteArray? {
        val keep = MynaStickerWebp.thin(times, s.fps).toMap()
        val side = MynaStickerWebp.SIDE
        val out = ArrayList<MynaStickerWebp.Frame>()
        var now = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        var before = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        var size = 64
        var ok = true
        src.walk { i, pic ->
            if (i >= times.size) return@walk false
            val ms = keep[i] ?: return@walk true
            now.eraseColor(Color.TRANSPARENT)
            drawFitted(pic, Canvas(now))
            if (out.isNotEmpty() && now.sameAs(before)) { // nothing moved: the frame before stays longer
                val l = out.removeAt(out.size - 1)
                out += MynaStickerWebp.Frame(0, 0, side, side, l.durationMs + ms, l.blend, l.clear, l.image)
                return@walk true
            }
            val image = lossy(now, s.quality)?.let { MynaStickerWebp.imageChunks(it) }
            if (image == null) { ok = false; return@walk false }
            // every frame is a whole picture that replaces the one before
            out += MynaStickerWebp.Frame(0, 0, side, side, ms, blend = false, clear = false, image = image)
            size += image.size + 24
            val swap = before; before = now; now = swap
            if (size > limit) ok = false
            ok
        }
        if (!ok || out.isEmpty()) return null
        if (out.size == 1) return still(before)
        return MynaStickerWebp.mux(side, side, out)
    }

    /** The type of [b] from its first bytes. */
    fun mime(b: ByteArray): String? = VaultInsert.sniff(b.copyOf(minOf(b.size, 16)))
}
