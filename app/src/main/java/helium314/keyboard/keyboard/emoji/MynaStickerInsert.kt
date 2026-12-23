// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.net.Uri
import android.view.inputmethod.EditorInfo
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import com.aniket.voicebubble.VaultInsert
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.suggestions.MynaMemeStrip
import java.io.File
import java.util.UUID

/**
 * Myna: a sticker goes into the app. WhatsApp shows a file from a keyboard as a sticker only when it comes as
 * [WASTICKER], which its box lists by name, and only when the file keeps its rules ([MynaStickerFit]). Other apps get the
 * best type they list ([routes]); a box that takes no pictures gets the clipboard, as for GIFs ([MynaGifInsert]).
 *
 * A sticker only ever goes into the box that was focused when it was tapped, once: getting it ready can take a moment,
 * and when another box has the cursor by then, or the keyboard is gone, nothing is sent.
 */
object MynaStickerInsert {
    /** WhatsApp's own name for a sticker file. */
    const val WASTICKER = "image/webp.wasticker"
    private const val KEEP_MS = 60 * 60 * 1000L
    private const val MAX_DOWNLOAD = 8 * 1024 * 1024

    enum class Route(val mime: String, val ext: String) {
        WHATSAPP(WASTICKER, ".webp"), WEBP("image/webp", ".webp"), GIF("image/gif", ".gif"), PNG("image/png", ".png"),
        /** On the clipboard, as a PNG (or the GIF it is). */
        CLIPBOARD("image/png", ".png"), CLIPBOARD_GIF("image/gif", ".gif");
        val clipboard get() = this == CLIPBOARD || this == CLIPBOARD_GIF
    }

    /**
     * The ways to send a sticker to a box that lists [declared] types, best first. Pure, unit tested.
     * - WhatsApp's type counts only when it is listed by name: a wildcard for all pictures says nothing about stickers;
     * - an animation with a GIF of itself ([hasGif]) goes as the GIF before a plain WebP: apps other than WhatsApp take
     *   an animated WebP but show only its first frame.
     */
    fun routes(declared: Collection<String>, animated: Boolean, hasGif: Boolean): List<Route> {
        val out = ArrayList<Route>()
        if (declared.any { it.substringBefore(';').trim().equals(WASTICKER, ignoreCase = true) }) out += Route.WHATSAPP
        val gif = hasGif && VaultInsert.accepts(declared, Route.GIF.mime)
        if (animated && gif) out += Route.GIF
        if (VaultInsert.accepts(declared, Route.WEBP.mime)) out += Route.WEBP
        if (VaultInsert.accepts(declared, Route.PNG.mime)) out += Route.PNG
        if (!animated && gif) out += Route.GIF
        out += if (animated && hasGif) Route.CLIPBOARD_GIF else Route.CLIPBOARD
        return out
    }

    enum class Outcome { SENT, COPIED, FAILED }

    // ---------------------------------------------------------------- the copies handed to apps

    private fun dir(c: Context) = File(c.cacheDir, "sticker/send")

    /** Stickers made ready in this session, by what they are and how they are sent; and whether each one moves. */
    private val ready = object : LinkedHashMap<String, File>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, File>?) = size > 60
    }
    private val moves = HashMap<String, Boolean>()

    /** True for a sticker this class put on the clipboard: kept out of the clipboard history. */
    fun isStickerUri(uri: Uri?) = uri?.pathSegments?.firstOrNull() == "sticker_send"

    fun clear(c: Context) {
        synchronized(ready) { ready.clear(); moves.clear() }
        dir(c).listFiles()?.forEach { it.delete() }
    }

    /** A sticker's own bytes, read or downloaded at most once for a send. */
    private class Source(private val c: Context, private val s: MynaSticker) {
        val bytes: ByteArray? by lazy {
            val item = s.klipy
            when {
                s.kind != MynaSticker.Kind.KLIPY -> MynaStickers.thumbs(c).file(s)
                item == null -> null
                else -> item.webpUrl?.let { download(c, it) } ?: gif
            }
        }
        val gif: ByteArray? by lazy {
            val b = if (s.klipy != null) download(c, s.klipy.gifUrl) else bytes
            b?.takeIf { MynaStickerFit.mime(it) == Route.GIF.mime }
        }
    }

    /** The user picked it: allowed only with the internet feature on ([MynaGifClient.get] asks the gate). */
    private fun download(c: Context, url: String): ByteArray? {
        val cache = MynaGif.cacheFor(c, url)
        return cache.get(url) ?: runCatching { MynaGifClient.get(c, url, MynaGifGate.Cause.PICKED_GIF, MAX_DOWNLOAD) }
            .onFailure { MynaGifBusy.note(it) }.getOrNull()?.also { cache.put(url, it) }
    }

    private fun id(s: MynaSticker) = if (s.kind == MynaSticker.Kind.FOLDER) "${s.key}|${s.time}" else s.key

    /** [s] as a file for [route]: made once a session (worker thread). */
    private fun file(c: Context, s: MynaSticker, route: Route, src: Source): File? {
        val key = id(s) + "|" + route.ext
        synchronized(ready) { ready[key] }?.takeIf { it.isFile }?.let { it.setLastModified(System.currentTimeMillis()); return it }
        val bytes = when (route) {
            Route.WHATSAPP, Route.WEBP -> src.bytes?.let { MynaStickerFit.forWhatsApp(it) }
            Route.PNG, Route.CLIPBOARD -> src.bytes?.let { MynaStickerFit.png(it) }
            Route.GIF, Route.CLIPBOARD_GIF -> src.gif
        } ?: return null
        val d = dir(c)
        d.mkdirs()
        val old = System.currentTimeMillis() - KEEP_MS
        d.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
        val f = File(d, UUID.randomUUID().toString().take(12) + route.ext) // the name says nothing about the sticker
        f.writeBytes(bytes)
        synchronized(ready) { ready[key] = f }
        return f
    }

    // ---------------------------------------------------------------- sending

    private var sending = false
    @Synchronized private fun begin(): Boolean { if (sending) return false; sending = true; return true }
    @Synchronized private fun end() { sending = false }

    /** Sends [s] into the box focused now. False: another one is on its way, this tap counts for nothing. */
    fun send(ime: LatinIME, s: MynaSticker, done: (Outcome) -> Unit): Boolean {
        val box = ime.currentInputEditorInfo ?: return false
        if (!begin()) return false
        val app = ime.applicationContext
        val began = System.currentTimeMillis()
        val declared = EditorInfoCompat.getContentMimeTypes(box).toList()
        val src = Source(app, s)
        fun finish(o: Outcome) { end(); done(o) }

        /** The next way in [left] that works (worker thread for the file, main thread for the app). */
        fun next(left: List<Route>) {
            val route = left.firstOrNull()
            val f = route?.let { r -> runCatching { file(app, s, r, src) }.getOrNull() }
            if (route != null && f == null) return next(left.drop(1))
            MynaGif.main.post {
                // only the very box he tapped for, and only while he sees the keyboard
                if (route == null || f == null || !MynaMemeStrip.sameField(box, ime.currentInputEditorInfo) || !ime.isInputViewShown) {
                    finish(Outcome.FAILED)
                    return@post
                }
                val uri = runCatching { FileProvider.getUriForFile(ime, ime.getString(R.string.clipboard_provider_authority), f) }.getOrNull()
                val label = ime.getString(R.string.myna_sticker)
                val ok = uri != null && if (route.clipboard) MynaGifInsert.toClipboard(ime, uri, box, label, route.mime,
                    R.string.myna_sticker_not_taken, R.string.myna_sticker_not_taken_no_copy)
                else MynaGifInsert.commit(ime, box, uri, label, route.mime)
                report(box, route, f, ok, began, declared)
                when {
                    ok -> finish(if (route.clipboard) Outcome.COPIED else Outcome.SENT)
                    route.clipboard -> finish(Outcome.FAILED)
                    else -> MynaStickers.sender.execute { next(left.drop(1)) } // the app said no: the next type it lists
                }
            }
        }

        MynaStickers.sender.execute {
            val animated = synchronized(ready) { moves[id(s)] }
                ?: runCatching { src.bytes?.let { MynaStickerFit.isAnimated(it) } }.getOrNull()
                    ?.also { a -> synchronized(ready) { moves[id(s)] = a } }
            val hasGif = s.klipy != null || (animated != null && runCatching { src.gif != null }.getOrDefault(false))
            if (animated == null) MynaGif.main.post { finish(Outcome.FAILED) } // it can't be read or downloaded now
            else next(routes(declared, animated, hasGif))
        }
        return true
    }

    /** Debug builds only: `adb logcat -s MynaSticker` tells what an app was given (the type and size, never the picture). */
    private fun report(box: EditorInfo, route: Route, f: File, ok: Boolean, began: Long, declared: List<String>) {
        if (!BuildConfig.DEBUG) return
        val b = runCatching { f.readBytes() }.getOrNull() ?: return
        val i = MynaStickerWebp.info(b)
        val what = if (i == null) "" else " ${i.width}x${i.height} frames=${i.frames} ms=${i.totalMs} fitsWhatsApp=${MynaStickerWebp.fitsWhatsApp(b)}"
        android.util.Log.i("MynaSticker", "${if (route.clipboard) "clipboard" else "commit"} ok=$ok mime=${route.mime} bytes=${b.size}$what" +
            " to=${box.packageName} took=${System.currentTimeMillis() - began}ms declared=$declared")
    }
}
