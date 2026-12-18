// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import helium314.keyboard.latin.LatinIME
import java.nio.ByteBuffer

/**
 * Myna: meme previews for the strip's meme cell, its tray and the Meme Finder's lanes, and sending a meme.
 *
 * Where a preview's bytes come from, in order: the library's stored preview ([MynaMemeLibrary]: memes the user sent or
 * saved), the in-memory / disk preview cache ([MynaGif.cache]), and only then the service, when a [MynaGifGate.Cause]
 * is given and the gate allows it. The strip's LOCAL offer passes no cause: it never asks the internet.
 */
object MynaMemePreview {
    private const val MAX_PREVIEW_BYTES = MynaGifFormats.MAX_PREVIEW_BYTES.toInt()

    /** The preview bytes of [item] (worker thread). [cause] null: local only. */
    fun bytes(c: Context, item: MynaGifItem, cause: MynaGifGate.Cause?, cancelled: () -> Boolean = { false },
              fetch: (String, MynaGifGate.Cause) -> ByteArray = { url, why -> MynaGifClient.get(c.applicationContext, url, why, MAX_PREVIEW_BYTES, cancelled) }): ByteArray? {
        val app = c.applicationContext
        val url = item.previewUrl
        MynaMemeFinder.library(app).previewFile(url)?.takeIf { it.isFile }?.let { f -> runCatching { f.readBytes() }.getOrNull()?.let { return it } }
        val cache = MynaGif.cacheFor(app, url)
        cache.get(url)?.let { return it }
        if (cause == null) return null
        return runCatching { fetch(url, cause) }.getOrNull()?.also { cache.put(url, it) }
    }

    /**
     * A preview loops for as long as it is shown, whatever loop count its file asks for (QA-device-4: many KLIPY
     * previews play once or a few times, so most of a lane stood still while one tile moved).
     */
    fun loopForever(d: Drawable): Drawable {
        if (d is AnimatedImageDrawable) d.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
        return d
    }

    /** Decodes [bytes] (a GIF or animated WebP plays) at about [widthPx] wide. */
    fun decode(bytes: ByteArray, widthPx: Int): Drawable? = runCatching {
        loopForever(ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val w = info.size.width
            if (widthPx > 0 && w > widthPx * 2) decoder.setTargetSampleSize((w / widthPx).coerceAtLeast(1))
        })
    }.getOrNull() ?: runCatching { // a still picture ImageDecoder could not take: the plain bitmap decoder
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { android.graphics.drawable.BitmapDrawable(null, it) }
    }.getOrNull()

    /**
     * Loads [item]'s preview into [view] (the view's tag guards against a recycled view). Animated previews play unless
     * the data saver is on.
     */
    fun into(view: ImageView, item: MynaGifItem, cause: MynaGifGate.Cause?, widthPx: Int, done: ((Drawable?) -> Unit)? = null) {
        val key = item.id + "|" + item.previewUrl
        view.tag = key
        val app = view.context.applicationContext
        MynaGif.worker.execute {
            val b = bytes(app, item, cause, cancelled = { view.tag != key })
            val d = b?.let { decode(it, widthPx) }
            MynaGif.main.post {
                if (view.tag != key) return@post
                (view.drawable as? AnimatedImageDrawable)?.stop()
                view.setImageDrawable(d)
                if (d is AnimatedImageDrawable && !MynaGif.dataSaver(app)) d.start()
                done?.invoke(d)
            }
        }
    }

    /**
     * Sends [item] (found with [angle]) through the insert ladder ([MynaGifInsert]: commitContent, else the clipboard);
     * when it went, the library keeps it with its preview and the taste learns ([MynaMemeFinder.recordSent]).
     */
    fun send(ime: LatinIME, item: MynaGifItem, angle: MynaMemeAngles.Angle?, done: (MynaGifInsert.Outcome) -> Unit) {
        if (!MynaGif.mayRequest(ime, MynaGifGate.Cause.PICKED_GIF)) return done(MynaGifInsert.Outcome.Failed)
        MynaGifInsert.sendWithOutcome(ime, item, { false }) { o ->
            if (o !== MynaGifInsert.Outcome.Failed) {
                val app = ime.applicationContext
                // the preview is kept with the meme for the strip's LOCAL offers, which never ask the internet: fetched
                // here once if it is no longer in memory (QA-device-4: memes sent from the strip had no stored preview,
                // so their later LOCAL offer was an empty grey tile)
                MynaGif.worker.execute { MynaMemeFinder.recordSent(app, item, angle, bytes(app, item, MynaGifGate.Cause.PICKED_GIF)) }
            }
            done(o)
        }
    }

    /** "Save to favourites" with its preview. */
    fun favourite(c: Context, item: MynaGifItem, angle: MynaMemeAngles.Angle?) {
        val app = c.applicationContext
        MynaGif.worker.execute { MynaMemeFinder.favourite(app, item, angle, bytes(app, item, null)) }
    }
}
