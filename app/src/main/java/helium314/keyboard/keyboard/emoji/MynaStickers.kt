// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Myna: stickers, the glue. The Stickers page of the emoji panel ([MynaStickerView]) has four sources:
 * - Recent: favourites and what was sent lately ([MynaStickerStore]);
 * - Mine: the user's WhatsApp stickers, read from the folder he gave ([MynaStickerFolder]), and the ones he saved;
 * - Memes: KLIPY's sticker search ([LANES] or his own words), behind the switch and the gate of the GIF feature
 *   ([MynaGif.mayRequest]): asked only by his taps, results in memory only;
 * - Make: the text in the box, or a photo, made into a sticker on the phone ([MynaStickerMake]).
 * Everything but Memes works without the internet, so the page shows also while "GIFs and memes" is off.
 */
object MynaStickers {
    enum class Source { RECENT, MINE, MEMES, MAKE }

    /**
     * The searches of the Memes page, sent to KLIPY exactly as written. Each was tried against the real service on
     * 2026-12-23 (strictest rating) and kept only when its first pictures were on topic and funny. Tried and dropped:
     * bruh, sigma, cheems, hera pheri, babu bhaiya, puneet superstar, sakht launda, jethalal, akshay kumar, salman khan,
     * rajpal yadav, panchayat, kapil sharma, ghanta, desi, hindi meme, mocking spongebob, this is fine, facepalm, sus.
     */
    val LANES = listOf("nawazuddin", "pepe", "mirzapur", "crying cat", "zakir khan", "the rock", "kaleen bhaiya", "cat meme",
        "bollywood", "trollface", "shah rukh khan", "spongebob", "munna tripathi", "shrek", "bhai bhai", "side eye", "doge",
        "cursed emoji", "clown", "wojak", "popcat", "laughing meme", "skull emoji", "gigachad", "monkey puppet", "hampter", "mr bean")

    /** Results asked for at once: the lane shows the first ones, "All" the rest without asking again. */
    const val PER_PAGE = 40
    /** Marks a sticker search in the memory of answers it shares with the Meme Finder's GIF searches. */
    private const val LANE_KEY = "sticker:"

    fun angle(words: String) = MynaMemeAngles.Angle(LANE_KEY + words, MynaMemeAngles.Source.TOPIC)
    fun wordsOf(a: MynaMemeAngles.Angle) = a.words.removePrefix(LANE_KEY)

    /** The page shows in plain text boxes; also in incognito, where it remembers nothing ([MynaMemeFinder.mayLearn]). */
    fun showTab(): Boolean {
        val ia = Settings.getValues()?.mInputAttributes ?: return false
        return MynaGifGate.fieldAllows(ia.mInputType, ia.mIsPasswordField, incognito = false)
    }

    // ---------------------------------------------------------------- what the page shows when it opens next

    /** [query]: a KLIPY search (Memes); [text]: the words to make a sticker of (Make; null: the ones in the box). */
    class Request(val source: Source?, val query: String = "", val text: String? = null, val at: Long = SystemClock.uptimeMillis())
    private var request: Request? = null
    private var keepMs = REQUEST_MS
    private const val REQUEST_MS = 3000L
    /** After a folder or photo was picked in its own screen, the emoji key leads back to the stickers for this long. */
    private const val RETURN_MS = 3 * 60_000L

    fun requestOpen(r: Request, afterScreen: Boolean = false) { request = r; keepMs = if (afterScreen) RETURN_MS else REQUEST_MS }
    fun consumeRequest(): Request? = request?.takeIf { SystemClock.uptimeMillis() - it.at < keepMs }.also { request = null }

    /** The user's words in the box, for Make: at most [MynaStickerMake.MAX_CHARS], the last ones of a long text. */
    fun boxText(ime: LatinIME?): String {
        val ic = ime?.currentInputConnection ?: return ""
        val all = runCatching {
            ic.getTextBeforeCursor(300, 0)?.toString().orEmpty() + ic.getSelectedText(0)?.toString().orEmpty() +
                ic.getTextAfterCursor(300, 0)?.toString().orEmpty()
        }.getOrDefault("")
        return MynaStickerMake.tidy(all)
    }

    // ---------------------------------------------------------------- threads

    /** Reading, decoding and thumbnails: the newest wish first, so what is on screen now comes before what flew past. */
    val worker: ExecutorService by lazy {
        val queue = object : LinkedBlockingDeque<Runnable>() { override fun offer(e: Runnable) = offerFirst(e) }
        ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, queue) { r ->
            Thread(r, "MynaSticker").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }.apply { allowCoreThreadTimeOut(true) }
    }
    /** Saves and the sticker being sent: one after the other, never behind a page of thumbnails or a scan. */
    val sender: ExecutorService by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "MynaStickerSend").apply { isDaemon = true } } }

    // ---------------------------------------------------------------- what is kept

    @Volatile private var storeLoaded: MynaStickerStore? = null
    @Volatile private var folderLoaded: MynaStickerFolder? = null
    @Volatile private var thumbsLoaded: MynaStickerThumbs? = null

    private fun dir(c: Context) = File(c.applicationContext.noBackupFilesDir, "myna_stickers")
    fun store(c: Context): MynaStickerStore = storeLoaded ?: synchronized(this) { storeLoaded ?: MynaStickerStore(dir(c)).also { storeLoaded = it } }
    fun folder(c: Context): MynaStickerFolder = folderLoaded ?: synchronized(this) {
        folderLoaded ?: MynaStickerFolder(c.applicationContext, File(dir(c), "folder.txt")).also { folderLoaded = it }
    }
    fun thumbs(c: Context): MynaStickerThumbs = thumbsLoaded ?: synchronized(this) {
        thumbsLoaded ?: MynaStickerThumbs(c.applicationContext).also { thumbsLoaded = it }
    }

    /** A WhatsApp app on this phone. */
    fun installed(c: Context, pkg: String) = runCatching { c.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    /** Opens the folder or photo picker in its own small screen ([MynaStickerActivity]). */
    fun openScreen(c: Context, mode: String, pkg: String? = null) = runCatching {
        c.startActivity(Intent(c, MynaStickerActivity::class.java).putExtra(MynaStickerActivity.MODE, mode)
            .putExtra(MynaStickerActivity.PACKAGE, pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
    }.isSuccess

    /** Tests: as after a new start of the app. */
    internal fun forgetForTest() { storeLoaded = null; folderLoaded = null; thumbsLoaded = null }

    fun trimMemory() { thumbsLoaded?.trimMemory() }

    /** "Clear learned data" and "Recent GIFs": recents, favourites, thumbnails and copies made for sending go. */
    fun clear(c: Context) {
        val app = c.applicationContext
        sender.execute {
            store(app).clearLearned()
            thumbs(app).clear()
            MynaStickerInsert.clear(app)
        }
    }
}
