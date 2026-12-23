// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Myna: the small pictures of the user's own stickers (his folder's and the ones he made), so a page of them shows at
 * once: at most 60 MB in `cacheDir/sticker/thumbs`, the ones not seen for longest out first ([MynaGifCache]). KLIPY's
 * pictures are never put here ([MynaMemePreview] keeps those in memory only).
 */
class MynaStickerThumbs(private val app: Context) {
    private val cache = MynaGifCache(File(app.cacheDir, "sticker/thumbs"), 6L * 1024 * 1024, 60L * 1024 * 1024)

    fun trimMemory() = cache.clearMemory()
    fun clear() = cache.clearAll()

    /** The whole file of a sticker of the user's own (worker thread); null when it can't be read now. */
    fun file(s: MynaSticker): ByteArray? = runCatching {
        when (s.kind) {
            MynaSticker.Kind.FOLDER -> app.contentResolver.openInputStream(Uri.parse(s.ref))?.use { MynaStickerFolder.readAtMost(it) }
            MynaSticker.Kind.MADE -> MynaStickers.store(app).madeFile(s.ref)?.takeIf { it.isFile }?.readBytes()
            MynaSticker.Kind.KLIPY -> null
        }
    }.getOrNull()

    /** What came of a cell's picture: [animated] ones can be played; [broken]: the file is no picture. */
    class Thumb(val picture: Drawable?, val animated: Boolean, val broken: Boolean)

    /** The small picture of [s] at about [px] pixels, from the cache or made now (worker thread). */
    fun thumb(s: MynaSticker, px: Int): Thumb {
        val key = "${s.key}|${s.time}|$px"
        cache.get(key)?.let { b ->
            BitmapFactory.decodeByteArray(b, 1, b.size - 1)?.let { return Thumb(BitmapDrawable(app.resources, it), b[0] == 1.toByte(), false) }
        }
        val bytes = file(s) ?: return Thumb(null, animated = false, broken = false)
        val pic = MynaStickerFit.decode(bytes, px) ?: return Thumb(null, animated = false, broken = true)
        val animated = MynaStickerFit.isAnimated(bytes)
        val out = ByteArrayOutputStream()
        out.write(if (animated) 1 else 0)
        @Suppress("DEPRECATION")
        pic.compress(if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP, 82, out)
        cache.put(key, out.toByteArray())
        return Thumb(BitmapDrawable(app.resources, pic), animated, false)
    }

    /**
     * Puts [s] into [view] (its tag guards against a recycled view): the small picture, then the moving one when it is
     * an animation and [play] is still true. [done] gets the thumb and, later, the moving picture.
     */
    fun into(view: ImageView, s: MynaSticker, px: Int, play: () -> Boolean, done: (Thumb, AnimatedImageDrawable?) -> Unit) {
        val tag = s.key
        view.tag = tag
        MynaStickers.worker.execute {
            if (view.tag != tag) return@execute // scrolled past already
            val t = thumb(s, px)
            MynaGif.main.post {
                if (view.tag != tag) return@post
                view.setImageDrawable(t.picture)
                done(t, null)
                if (!t.animated || !play()) return@post
                view.postDelayed({ if (view.tag == tag && play()) MynaStickers.worker.execute { move(view, s, px, t, play, done) } }, SETTLE_MS)
            }
        }
    }

    private fun move(view: ImageView, s: MynaSticker, px: Int, t: Thumb, play: () -> Boolean, done: (Thumb, AnimatedImageDrawable?) -> Unit) {
        if (view.tag != s.key) return
        val moving = file(s)?.let { MynaMemePreview.decode(it, px) } as? AnimatedImageDrawable ?: return
        MynaGif.main.post { if (view.tag == s.key && play()) { view.setImageDrawable(moving); done(t, moving) } }
    }

    private companion object {
        /** A cell plays only once it stayed this long: a fling through hundreds of stickers decodes no animation. */
        const val SETTLE_MS = 220L
    }
}
