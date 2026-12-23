// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import java.io.ByteArrayOutputStream

/**
 * Myna: reads and writes the WebP container (RIFF: VP8X, ANIM, ANMF, ALPH, VP8, VP8L), because Android can encode only
 * still WebP files and WhatsApp shows an animated sticker only as a 512x512 animated WebP. Nothing is decoded here: the
 * compressed pictures are moved between containers as they are. Pure Kotlin, unit tested (MynaStickerWebpTest).
 *
 * WhatsApp's rules (github.com/WhatsApp/stickers): exactly 512x512, a still at most 100 KB, an animation at most
 * 500 KB and 10 s, every frame at least 8 ms.
 */
object MynaStickerWebp {
    const val SIDE = 512
    const val MAX_STILL_BYTES = 100 * 1024
    const val MAX_ANIMATED_BYTES = 500 * 1024
    const val MAX_TOTAL_MS = 10_000
    const val MIN_FRAME_MS = 8
    /** A frame shorter than [MIN_FRAME_MS] (GIFs say 0 for "as fast as you like") is shown this long, as browsers do. */
    const val DEFAULT_FRAME_MS = 100
    /** An animation up to this long is sped up to fit [MAX_TOTAL_MS] (its loop stays whole); a longer one is cut. */
    private const val SPEED_UP_MAX_MS = 15_000
    private const val MAX_FRAMES = 1000

    /** What a file is. [frames] is 1 for a still. */
    data class Info(val width: Int, val height: Int, val animated: Boolean, val frames: Int, val totalMs: Int, val minFrameMs: Int)

    /**
     * One frame of an animation. [image]: its ALPH / VP8 / VP8L chunks with their headers. [blend]: drawn over what is
     * there (else it replaces its rectangle); [clear]: its rectangle is cleared after it was shown.
     */
    class Frame(val x: Int, val y: Int, val width: Int, val height: Int, val durationMs: Int, val blend: Boolean,
                val clear: Boolean, val image: ByteArray)

    private class Chunk(val tag: String, val at: Int, val size: Int)

    /** The chunks of [b] between [from] and [to]; null when one runs past the end (a cut or broken file). */
    private fun chunks(b: ByteArray, from: Int, to: Int): List<Chunk>? {
        val out = ArrayList<Chunk>()
        var p = from
        while (p + 8 <= to) {
            val size = le32(b, p + 4)
            if (size < 0 || size > to - p - 8) return null
            out += Chunk(String(b, p, 4, Charsets.ISO_8859_1), p + 8, size)
            if (out.size > MAX_FRAMES + 16) return null
            p += 8 + size + (size and 1)
        }
        return out
    }

    private fun top(b: ByteArray): List<Chunk>? = if (isWebp(b)) chunks(b, 12, minOf(b.size, 8 + le32(b, 4).coerceAtLeast(0))) else null

    fun isWebp(b: ByteArray) = b.size >= 20 && String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP"

    fun info(b: ByteArray): Info? {
        val cs = top(b) ?: return null
        val x = cs.firstOrNull { it.tag == "VP8X" }?.takeIf { it.size >= 10 }
        val anim = cs.filter { it.tag == "ANMF" && it.size >= 16 }
        if (x != null && anim.isNotEmpty()) {
            val times = anim.map { le24(b, it.at + 12) }
            return Info(le24(b, x.at + 4) + 1, le24(b, x.at + 7) + 1, anim.size > 1, anim.size, times.sum(), times.min())
        }
        val (w, h) = cs.firstNotNullOfOrNull { pictureSize(b, it) } ?: return null
        return Info(w, h, false, 1, 0, 0)
    }

    private fun pictureSize(b: ByteArray, c: Chunk): Pair<Int, Int>? = when {
        c.tag == "VP8 " && c.size >= 10 && u8(b, c.at + 3) == 0x9D && u8(b, c.at + 4) == 0x01 && u8(b, c.at + 5) == 0x2A ->
            (le16(b, c.at + 6) and 0x3FFF) to (le16(b, c.at + 8) and 0x3FFF)
        c.tag == "VP8L" && c.size >= 5 && u8(b, c.at) == 0x2F -> le32(b, c.at + 1).let { (it and 0x3FFF) + 1 to ((it ushr 14) and 0x3FFF) + 1 }
        else -> null
    }

    /** The frames of an animation (empty for a still or a broken file). */
    fun frames(b: ByteArray): List<Frame> {
        val cs = top(b) ?: return emptyList()
        return cs.filter { it.tag == "ANMF" && it.size >= 16 }.mapNotNull { c ->
            val inner = chunks(b, c.at + 16, c.at + c.size) ?: return@mapNotNull null
            val pics = inner.filter { it.tag in PICTURE }
            if (pics.none { it.tag != "ALPH" }) return@mapNotNull null
            val flags = u8(b, c.at + 15)
            Frame(le24(b, c.at) * 2, le24(b, c.at + 3) * 2, le24(b, c.at + 6) + 1, le24(b, c.at + 9) + 1, le24(b, c.at + 12),
                blend = flags and 2 == 0, clear = flags and 1 != 0, image = join(b, pics))
        }
    }

    /** The picture chunks of a still WebP file, as an animation frame holds them; null when there are none. */
    fun imageChunks(b: ByteArray): ByteArray? {
        val pics = (top(b) ?: return null).filter { it.tag in PICTURE }
        return if (pics.none { it.tag != "ALPH" }) null else join(b, pics)
    }

    /** A still WebP file of one frame's picture, for the phone's own decoder. */
    fun stillFile(f: Frame): ByteArray {
        val out = ByteArrayOutputStream(f.image.size + 40)
        if (String(f.image, 0, 4, Charsets.ISO_8859_1) == "ALPH") out.chunk("VP8X", vp8x(FLAG_ALPHA, f.width, f.height))
        out.write(f.image)
        return riff(out.toByteArray())
    }

    /** An animated WebP of [width]x[height], transparent behind, looping for ever. Frame offsets must be even. */
    fun mux(width: Int, height: Int, frames: List<Frame>): ByteArray {
        require(frames.isNotEmpty() && width in 1..MAX_DIM && height in 1..MAX_DIM)
        val out = ByteArrayOutputStream(frames.sumOf { it.image.size + 32 } + 64)
        out.chunk("VP8X", vp8x(FLAG_ALPHA or FLAG_ANIMATION, width, height))
        out.chunk("ANIM", ByteArray(6)) // background: transparent; loop count 0: for ever
        for (f in frames) {
            require(f.x and 1 == 0 && f.y and 1 == 0 && f.x + f.width <= width && f.y + f.height <= height) { "frame outside the canvas" }
            val head = ByteArray(16)
            put24(head, 0, f.x / 2); put24(head, 3, f.y / 2)
            put24(head, 6, f.width - 1); put24(head, 9, f.height - 1)
            put24(head, 12, f.durationMs)
            head[15] = ((if (f.blend) 0 else 2) or (if (f.clear) 1 else 0)).toByte()
            out.chunk("ANMF", head + f.image)
        }
        return riff(out.toByteArray())
    }

    /**
     * The same animation centred on a transparent [side]x[side] canvas with WhatsApp's frame times: the pictures are not
     * encoded again, so nothing is lost and it takes no time. Null for a still, a broken or a bigger file.
     */
    fun recanvas(b: ByteArray, side: Int = SIDE): ByteArray? {
        val i = info(b) ?: return null
        if (!i.animated || i.width > side || i.height > side) return null
        val fs = frames(b)
        if (fs.size != i.frames) return null
        if (fs.any { it.x + it.width > i.width || it.y + it.height > i.height }) return null
        val dx = (side - i.width) / 2 and 1.inv()
        val dy = (side - i.height) / 2 and 1.inv()
        val times = fitTimes(fs.map { it.durationMs })
        return mux(side, side, times.mapIndexed { n, ms -> fs[n].let { Frame(it.x + dx, it.y + dy, it.width, it.height, ms, it.blend, it.clear, it.image) } })
    }

    /** WhatsApp takes [b] as a sticker as it is. */
    fun fitsWhatsApp(b: ByteArray): Boolean {
        val i = info(b) ?: return false
        if (i.width != SIDE || i.height != SIDE) return false
        return if (i.animated) b.size <= MAX_ANIMATED_BYTES && i.minFrameMs >= MIN_FRAME_MS && i.totalMs <= MAX_TOTAL_MS
        else i.frames == 1 && b.size <= MAX_STILL_BYTES && frames(b).isEmpty()
    }

    /**
     * Frame times inside WhatsApp's limits. The result may be shorter than [times]: the frames after 10 s are left out.
     */
    fun fitTimes(times: List<Int>): List<Int> {
        val t = times.map { if (it < MIN_FRAME_MS) DEFAULT_FRAME_MS else it }
        val total = t.sum()
        if (total <= MAX_TOTAL_MS) return t
        if (total <= SPEED_UP_MAX_MS) {
            val fast = t.map { (it.toLong() * MAX_TOTAL_MS / total).toInt().coerceAtLeast(MIN_FRAME_MS) }
            if (fast.sum() <= MAX_TOTAL_MS) return fast
        }
        val out = ArrayList<Int>()
        var sum = 0
        for (ms in t) {
            val left = MAX_TOTAL_MS - sum
            if (left < MIN_FRAME_MS) break
            out += minOf(ms, left)
            sum += out.last()
        }
        return out
    }

    /**
     * At most [fps] frames a second: which frames to keep, and how long each is then shown (a dropped frame's time goes
     * to the one before it, so the speed does not change).
     */
    fun thin(times: List<Int>, fps: Int): List<Pair<Int, Int>> {
        val gap = 1000f / fps.coerceAtLeast(1)
        val out = ArrayList<Pair<Int, Int>>()
        var start = 0
        var due = 0f // a steady clock, so 33 frames a second become 25 and not every second one
        times.forEachIndexed { i, ms ->
            if (out.isEmpty() || start >= due - 0.5f) { out += i to ms; due = maxOf(due + gap, start + gap / 2) }
            else out[out.size - 1] = out.last().let { it.first to it.second + ms }
            start += ms
        }
        return out
    }

    private val PICTURE = setOf("ALPH", "VP8 ", "VP8L")
    private const val FLAG_ANIMATION = 0x02
    private const val FLAG_ALPHA = 0x10
    private const val MAX_DIM = 16383

    private fun vp8x(flags: Int, w: Int, h: Int) = ByteArray(10).also { it[0] = flags.toByte(); put24(it, 4, w - 1); put24(it, 7, h - 1) }

    private fun riff(body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(body.size + 12)
        out.write("RIFF".toByteArray()); out.write(int32(body.size + 4)); out.write("WEBP".toByteArray()); out.write(body)
        return out.toByteArray()
    }

    private fun join(b: ByteArray, cs: List<Chunk>): ByteArray {
        val out = ByteArrayOutputStream(cs.sumOf { it.size + 9 })
        for (c in cs) out.chunk(c.tag, b, c.at, c.size)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.chunk(tag: String, b: ByteArray, at: Int = 0, size: Int = b.size) {
        write(tag.toByteArray(Charsets.ISO_8859_1)); write(int32(size)); write(b, at, size)
        if (size and 1 == 1) write(0) // chunks start at even places
    }

    private fun int32(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
    private fun put24(b: ByteArray, at: Int, v: Int) { b[at] = v.toByte(); b[at + 1] = (v ushr 8).toByte(); b[at + 2] = (v ushr 16).toByte() }
    private fun u8(b: ByteArray, at: Int) = b[at].toInt() and 0xFF
    private fun le16(b: ByteArray, at: Int) = u8(b, at) or (u8(b, at + 1) shl 8)
    private fun le24(b: ByteArray, at: Int) = le16(b, at) or (u8(b, at + 2) shl 16)
    private fun le32(b: ByteArray, at: Int) = le24(b, at) or (u8(b, at + 3) shl 24)
}

/** Myna: a GIF's size and frame times, which android.graphics.Movie does not tell. Pure Kotlin, unit tested. */
object MynaStickerGif {
    /** [timesMs]: how long each frame shows; [delayAt]: where each frame's delay is in the file (-1: it has none). */
    class Info(val width: Int, val height: Int, val timesMs: List<Int>, internal val delayAt: List<Int>) {
        val animated get() = timesMs.size > 1
    }

    fun info(b: ByteArray): Info? {
        if (b.size < 13 || b[0] != 'G'.code.toByte() || b[1] != 'I'.code.toByte() || b[2] != 'F'.code.toByte()) return null
        fun u(at: Int) = b[at].toInt() and 0xFF
        val times = ArrayList<Int>()
        val places = ArrayList<Int>()
        var p = 13 + if (u(10) and 0x80 != 0) 3 * (2 shl (u(10) and 7)) else 0
        var delayAt = -1
        fun skipBlocks() { while (p < b.size) { val n = u(p); p += 1 + n; if (n == 0) return } }
        while (p < b.size) {
            when (u(p)) {
                0x21 -> {
                    if (p + 7 < b.size && u(p + 1) == 0xF9 && u(p + 2) == 4) delayAt = p + 4
                    p += 2
                    skipBlocks()
                }
                0x2C -> {
                    if (p + 10 >= b.size) break
                    p += 10 + if (u(p + 9) and 0x80 != 0) 3 * (2 shl (u(p + 9) and 7)) else 0
                    p += 1 // the LZW code size
                    skipBlocks()
                    times += if (delayAt < 0) 0 else (u(delayAt) or (u(delayAt + 1) shl 8)) * 10
                    places += delayAt
                    delayAt = -1
                }
                else -> break // 0x3B, the end, or a broken file: what was read so far
            }
        }
        if (times.isEmpty()) return null
        return Info(u(6) or (u(7) shl 8), u(8) or (u(9) shl 8), times, places)
    }

    /**
     * [b] with every "0" or "1/100 s" delay written as 1/10 s, as every viewer plays it: Movie finds a frame by its time,
     * and could never show a frame that takes none.
     */
    fun withPlainDelays(b: ByteArray): ByteArray {
        val i = info(b) ?: return b
        if (i.timesMs.none { it <= 10 }) return b
        val out = b.copyOf()
        i.delayAt.forEachIndexed { n, at -> if (at >= 0 && i.timesMs[n] <= 10) { out[at] = 10; out[at + 1] = 0 } }
        return out
    }
}
