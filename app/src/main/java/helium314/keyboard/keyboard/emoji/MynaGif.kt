// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.os.Handler
import android.os.Looper
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Myna: "GIFs and memes (uses the internet)": the switch, the service and its key, and the one network path.
 *
 * Off by default. The key comes from `../secrets.properties` at build time (BuildConfig.KLIPY_KEY / GIPHY_KEY, like
 * POSTHOG_KEY): never in the public source. A build without a key compiles and works: the GIF page then says that
 * GIF search needs a key, and no request is made. KLIPY is used when it has a key, else GIPHY; when the service in use
 * fails (not offline) and the other one has a key, the page asks that one instead (whole pages, never mixed).
 *
 * Every request goes through [MynaGifClient.get] with a [MynaGifGate.Cause]; only the user's taps in the GIF page are
 * causes ([MynaGifGate.mayRequest]). Queries are never logged.
 */
object MynaGif {
    const val PREF_GIFS = "myna_gifs"
    const val PREF_GIF_RATING = "myna_gif_rating"
    const val PREF_GIF_DATA_SAVER = "myna_gif_data_saver"
    const val DEFAULT_GIFS = false
    const val DEFAULT_RATING = "g"
    const val DEFAULT_DATA_SAVER = false

    val main by lazy { Handler(Looper.getMainLooper()) }
    /** Network and decoding, off the main thread; small, so a scroll can't start dozens of downloads. */
    val worker: ExecutorService by lazy {
        Executors.newFixedThreadPool(3) { r -> Thread(r, "MynaGif").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    }

    fun enabled(c: Context) = c.prefs().getBoolean(PREF_GIFS, DEFAULT_GIFS)
    fun rating(c: Context) = MynaGifProvider.Rating.of(c.prefs().getString(PREF_GIF_RATING, DEFAULT_RATING))
    fun dataSaver(c: Context) = c.prefs().getBoolean(PREF_GIF_DATA_SAVER, DEFAULT_DATA_SAVER)

    /** The services in the order they are asked, with their keys; the first has a key when any does. */
    fun services(): List<Pair<MynaGifProvider, String>> {
        val all = listOf(MynaKlipyProvider to BuildConfig.KLIPY_KEY.trim(), MynaGiphyProvider to BuildConfig.GIPHY_KEY.trim())
        return all.filter { it.second.isNotEmpty() }.ifEmpty { listOf(all.first()) }
    }

    fun hasKey() = services().first().second.isNotEmpty()
    fun provider(): MynaGifProvider = services().first().first

    /** The text field allows GIFs (not incognito, password, email, URL or number): [MynaGifGate.fieldAllows]. */
    fun fieldAllowed(): Boolean {
        val sv = Settings.getValues() ?: return false
        val ia = sv.mInputAttributes ?: return false
        return MynaGifGate.fieldAllows(ia.mInputType, ia.mIsPasswordField, sv.mIncognitoModeEnabled)
    }

    /** The Emoji | GIFs switch shows. */
    fun showTab(c: Context) = MynaGifGate.showTab(enabled(c), fieldAllowed())

    fun mayRequest(c: Context, cause: MynaGifGate.Cause) =
        MynaGifGate.mayRequest(enabled(c), hasKey(), fieldAllowed(), cause, liveOn = MynaMemeFinder.live(c))

    /** The user has not decided about GIFs yet: neither switched on nor off. */
    fun undecided(c: Context) = !c.prefs().contains(PREF_GIFS)

    /**
     * The strip's GIF chip may be offered: the feature is on, or nobody has decided yet (2.7: the feature was off with
     * nothing in the keyboard saying it exists), a key is built in and the field allows it. Showing the chip sends
     * nothing; while the feature is off a tap opens the Meme Finder's own "uses the internet" page with its switch.
     */
    @JvmStatic
    fun mayOfferChip(c: Context, keyword: String?) =
        MynaGifGate.mayOfferChip(enabled(c) || undecided(c), hasKey(), fieldAllowed(), keyword)

    // ---- opening the GIF page

    /** What the GIF page shows when the panel opens next: a search ("" = trending) and why; null: the emoji tab. */
    data class OpenRequest(val query: String, val cause: MynaGifGate.Cause, val at: Long = android.os.SystemClock.uptimeMillis())
    private var openRequest: OpenRequest? = null
    /** A request is for the panel opening right after the tap; an old one (the panel never opened) is dropped. */
    private const val REQUEST_MS = 3000L

    /** The panel opens on the GIF page with [query] (a submitted search, a chip's keyword, or "" for trending). */
    fun requestOpen(query: String, cause: MynaGifGate.Cause) { openRequest = OpenRequest(query, cause) }

    fun consumeOpenRequest(): OpenRequest? = peekOpenRequest().also { openRequest = null }
    fun peekOpenRequest(): OpenRequest? =
        openRequest?.takeIf { android.os.SystemClock.uptimeMillis() - it.at < REQUEST_MS }

    /** The strip's GIF chip was tapped: the panel opens on the GIF page with that keyword searched. */
    @JvmStatic
    fun openFromChip(keyword: String) {
        val switcher = KeyboardSwitcher.getInstance()
        requestOpen(keyword, MynaGifGate.Cause.TAPPED_GIF_CHIP)
        switcher.setEmojiKeyboard()
    }

    // ---- caches

    @Volatile private var diskCache: MynaGifCache? = null
    @Volatile private var memoryCache: MynaGifCache? = null

    private fun previewDir(c: Context) = File(c.applicationContext.cacheDir, "gif/previews")

    /**
     * The preview cache for [service]: memory and `cacheDir/gif/previews` for services that allow it (GIPHY), memory
     * only for KLIPY (its terms: results are not stored or mirrored).
     */
    fun cache(c: Context, service: MynaGifProvider = provider()): MynaGifCache =
        if (service.diskCache) diskCache ?: synchronized(this) {
            diskCache ?: MynaGifCache(previewDir(c)).also { diskCache = it }
        } else memoryCache ?: synchronized(this) {
            memoryCache ?: MynaGifCache(null).also { memoryCache = it }
        }

    /** The cache for a media [url]: that of the service that serves it. */
    fun cacheFor(c: Context, url: String): MynaGifCache =
        cache(c, services().firstOrNull { it.first.ownsUrl(url) }?.first ?: provider())

    /** The panel closed or memory is low: the in-memory preview bytes go (the disk cache stays). */
    fun clearMemory() {
        diskCache?.clearMemory()
        memoryCache?.clearMemory()
        MynaStickers.trimMemory() // Myna: the stickers' small pictures too
    }

    /** Settings' "Recent GIFs" and "clear learned data": the sent list, the cached previews and sent files go. */
    @JvmStatic
    fun clearRecents(c: Context) {
        val app = c.applicationContext
        MynaGifRecents.clear(app.noBackupFilesDir)
        MynaMemeFinder.clear(app) // Myna: the Meme Finder's library (recents, favourites, their previews) and taste
        MynaStickers.clear(app) // Myna: recent and favourite stickers; the ones he saved stay
        clearMemory()
        worker.execute {
            previewDir(app).listFiles()?.forEach { it.delete() }
            File(app.cacheDir, "gif/send").listFiles()?.forEach { it.delete() }
        }
    }
}

/** Myna: the one HTTPS GET of the GIF feature. No cookies, no identifiers, a plain user agent, bounded size. */
object MynaGifClient {
    class Offline(cause: Throwable?) : IOException("offline", cause)
    class HttpError(val code: Int) : IOException("http $code")
    class Refused : IOException("not allowed")

    /** A plain user agent: not the default one, which names the phone's model and Android build. */
    const val USER_AGENT = "Myna-Keyboard"

    /**
     * GET [url] when the gate allows it ([MynaGifClient.Refused] else), at most [maxBytes]; [cancelled] is checked
     * while reading. Runs on a worker thread.
     */
    fun get(c: Context, url: String, cause: MynaGifGate.Cause, maxBytes: Int, cancelled: () -> Boolean = { false }): ByteArray {
        if (!MynaGif.mayRequest(c, cause)) throw Refused()
        if (!url.startsWith("https://")) throw Refused()
        var u = URL(url)
        repeat(4) {
            val conn = try { u.openConnection() as HttpURLConnection } catch (e: IOException) { throw Offline(e) }
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", USER_AGENT) // the app sets no CookieHandler: no cookies are kept
                val code = try { conn.responseCode } catch (e: IOException) { throw Offline(e) }
                if (code in 300..399) {
                    val next = conn.getHeaderField("Location") ?: throw HttpError(code)
                    u = URL(u, next)
                    if (u.protocol != "https") throw Refused()
                    return@repeat
                }
                if (code != 200) throw HttpError(code)
                if (conn.contentLengthLong > maxBytes) throw HttpError(413)
                conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        if (cancelled()) throw InterruptedException()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > maxBytes) throw HttpError(413)
                    }
                    return out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
        }
        throw HttpError(310)
    }
}

/**
 * Myna: the GIF service is rate limiting us. Public builds share one key and its hourly request budget, so a
 * refusal for load (429, 403 = KLIPY's answer for an exhausted key, 503) is shown as "busy, try later", never as an
 * error, and the strip's LIVE suggestions pause for [COOL_DOWN_MS] so they do not spend the budget others need.
 */
object MynaGifBusy {
    const val COOL_DOWN_MS = 10 * 60_000L
    private val BUSY_CODES = setOf(403, 429, 503)

    enum class Kind { OFFLINE, BUSY, ERROR }

    @Volatile private var until = 0L

    fun isBusy(e: Throwable?): Boolean = e is MynaGifClient.HttpError && e.code in BUSY_CODES

    /** What a failed request means for the user. */
    fun kindOf(e: Throwable?): Kind = when {
        e is MynaGifClient.Offline -> Kind.OFFLINE
        isBusy(e) -> Kind.BUSY
        else -> Kind.ERROR
    }

    /** Called with every failed request; a busy answer starts the cool-down. */
    fun note(e: Throwable?, now: Long = System.currentTimeMillis()) {
        if (isBusy(e)) until = now + COOL_DOWN_MS
    }

    fun coolingDown(now: Long = System.currentTimeMillis()): Boolean = now < until

    internal fun reset() { until = 0L }
}
