// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.inputmethod.EditorInfo
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import com.aniket.voicebubble.VaultInsert
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import java.io.File
import java.util.UUID

/**
 * Myna: a GIF picked on the GIF page goes into the app. The GIF is downloaded to `cacheDir/gif/send/` and handed over
 * with commitContent through the keyboard's FileProvider (`clipboard_provider_path.xml`), as `image/gif`, when the box
 * lists a type that takes it ([VaultInsert.accepts], the vault's matching). When it does not (many apps take only
 * pictures, or nothing, from keyboards), nothing is converted (a still would not be the GIF): the GIF goes on the
 * clipboard for a minute and the user is told, with Share on a long press. Sent files are deleted after an hour.
 */
object MynaGifInsert {
    const val MIME = "image/gif"
    private const val MAX_GIF_BYTES = 8 * 1024 * 1024
    private const val KEEP_SENT_MS = 60 * 60 * 1000L
    private const val CLIPBOARD_MS = 60_000L
    /** U+FFFC, the character an image span stands on in an EditText. */
    private const val OBJECT_CHAR = '\uFFFC'

    private const val UNDO_WINDOW = 64

    /**
     * The app put exactly one picture (U+FFFC) right before the cursor and changed nothing else: [after] is [before]
     * plus that character (both read [window] characters back, so a full window shifts by one). Pure, tested.
     */
    fun insertedOneObject(before: String?, after: String?, window: Int): Boolean {
        if (before == null || after == null || after.lastOrNull() != OBJECT_CHAR) return false
        val expected = (before + OBJECT_CHAR).takeLast(window)
        return after == expected
    }

    /** What to do with a GIF (or a [mime] picture meme) for a box that declares [declared] types. Pure, unit tested. */
    enum class Plan { COMMIT, CLIPBOARD }
    @JvmOverloads
    fun plan(declared: Collection<String>, mime: String = MIME): Plan = if (VaultInsert.accepts(declared, mime)) Plan.COMMIT else Plan.CLIPBOARD

    /**
     * Myna 2.6.1: the types a sent item may be: a GIF, or a picture meme from KLIPY's text memes (PNG, JPEG, WebP),
     * told by the file's own bytes, never by its name.
     */
    val SENDABLE = setOf(MIME, "image/png", "image/jpeg", "image/webp")

    /** The box now takes a GIF from the keyboard (else a GIF is copied, and Share is offered on the hold card). */
    fun takesGifs(ime: LatinIME): Boolean =
        ime.currentInputEditorInfo?.let { plan(EditorInfoCompat.getContentMimeTypes(it).toList()) == Plan.COMMIT } ?: false

    private fun sendDir(c: Context) = File(c.cacheDir, "gif/send")

    private fun authority(c: Context) = c.getString(R.string.clipboard_provider_authority)

    /** True for a GIF (or a sticker, [MynaStickerInsert]) this class put on the clipboard: kept out of the clipboard history (ClipboardHistoryManager). */
    @JvmStatic
    fun isGifUri(c: Context, uri: Uri?): Boolean =
        uri != null && uri.authority == authority(c) && (uri.pathSegments.firstOrNull() == "gif_send" || MynaStickerInsert.isStickerUri(uri))

    /**
     * Sends [item] into the box being typed in. [done] runs on the main thread with true when the GIF went in or was
     * copied (it then counts as a recent), false on an error (offline...).
     */
    fun send(ime: LatinIME, item: MynaGifItem, cancelled: () -> Boolean, done: (Boolean) -> Unit) =
        sendWithOutcome(ime, item, cancelled) { done(it != Outcome.Failed) }

    /**
     * Myna (2.6.0): what became of a sent GIF. [Committed.undo] is non-null only when the app showed the GIF inside
     * its text box (an image span: the object-replacement character right before the cursor after commitContent):
     * then Undo deletes that one character. Most messaging apps do NOT do that: WhatsApp and Telegram open their own
     * preview/send screen at once, Google Messages attaches it outside the text, Signal makes a draft attachment; there
     * the GIF has left the text box and nothing can take it back, so the strip says "Sent" without Undo.
     */
    sealed class Outcome {
        object Failed : Outcome()
        object Copied : Outcome()
        class Committed(val undo: (() -> Boolean)?) : Outcome()
    }

    fun sendWithOutcome(ime: LatinIME, item: MynaGifItem, cancelled: () -> Boolean, done: (Outcome) -> Unit) {
        val ei = ime.currentInputEditorInfo ?: return done(Outcome.Failed)
        val app = ime.applicationContext
        MynaGif.worker.execute {
            val got = runCatching { download(app, item, cancelled) }.getOrNull()
            MynaGif.main.post {
                if (got == null || cancelled()) { done(Outcome.Failed); return@post }
                val (file, mime) = got
                if (ime.currentInputEditorInfo !== ei) { done(Outcome.Failed); return@post } // the box changed meanwhile
                if (!ime.isInputViewShown) { done(Outcome.Failed); return@post } // the keyboard hid meanwhile: never insert then
                val uri = runCatching { FileProvider.getUriForFile(ime, authority(ime), file) }.getOrNull() ?: return@post done(Outcome.Failed)
                val declared = EditorInfoCompat.getContentMimeTypes(ei).toList()
                val ic = ime.currentInputConnection
                val before = runCatching { ic?.getTextBeforeCursor(UNDO_WINDOW, 0)?.toString() }.getOrNull()
                val ok = plan(declared, mime) == Plan.COMMIT && commit(ime, ei, uri, item.title, mime)
                if (!ok) { toClipboard(ime, uri, ei, item.title, mime); done(Outcome.Copied); return@post }
                // did the app put it into the text box? (it answers commitContent first, then edits: look a moment later)
                MynaGif.main.postDelayed({
                    val after = runCatching { ic?.getTextBeforeCursor(UNDO_WINDOW, 0)?.toString() }.getOrNull()
                    val inBox = insertedOneObject(before, after, UNDO_WINDOW)
                    val undo: (() -> Boolean)? = if (!inBox || ic == null) null else ({
                        // only while the same box is there and nothing changed since: the text before the cursor is
                        // exactly what it was right after the insert (REVIEW-5 minor 1: never the user's own image)
                        ime.currentInputEditorInfo === ei && ime.currentInputConnection === ic &&
                            ic.getTextBeforeCursor(UNDO_WINDOW, 0)?.toString() == after && ic.deleteSurroundingText(1, 0)
                    })
                    done(Outcome.Committed(undo))
                }, 150)
            }
        }
    }

    /** The system share sheet for [item] (a long press on a GIF). */
    fun share(ime: LatinIME, item: MynaGifItem) {
        val app = ime.applicationContext
        MynaGif.worker.execute {
            val got = runCatching { download(app, item) { false } }.getOrNull()
            MynaGif.main.post {
                if (got == null) { toast(ime.getString(R.string.myna_gif_error_send)); return@post }
                val (file, mime) = got
                val uri = runCatching { FileProvider.getUriForFile(ime, authority(ime), file) }.getOrNull() ?: return@post
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData(ClipDescription(item.title.ifBlank { "GIF" }, arrayOf(mime)), ClipData.Item(uri))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching {
                    ime.startActivity(Intent.createChooser(send, ime.getString(R.string.myna_gif_share))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }.onFailure { toast(ime.getString(R.string.myna_gif_error_send)) }
            }
        }
    }

    private fun download(c: Context, item: MynaGifItem, cancelled: () -> Boolean): Pair<File, String> {
        val dir = sendDir(c)
        dir.mkdirs()
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { if (now - it.lastModified() > KEEP_SENT_MS) it.delete() }
        // the preview's bytes when it is the same file (no second download), else a download
        val bytes = MynaGif.cacheFor(c, item.gifUrl).get(item.gifUrl)
            ?: MynaGifClient.get(c, item.gifUrl, MynaGifGate.Cause.PICKED_GIF, MAX_GIF_BYTES, cancelled)
        val mime = VaultInsert.sniff(bytes.copyOf(minOf(bytes.size, 16)))?.takeIf { it in SENDABLE }
            ?: throw java.io.IOException("not a gif or picture")
        val ext = when (mime) { "image/png" -> ".png"; "image/jpeg" -> ".jpg"; "image/webp" -> ".webp"; else -> ".gif" }
        val f = File(dir, UUID.randomUUID().toString().take(12) + ext) // never the GIF's title or the query
        f.writeBytes(bytes)
        return f to mime
    }

    internal fun commit(ime: LatinIME, ei: EditorInfo, uri: Uri, title: String, mime: String): Boolean {
        val ic = ime.currentInputConnection ?: return false
        val info = InputContentInfoCompat(uri, ClipDescription(title.ifBlank { "GIF" }, arrayOf(mime)), null)
        return try {
            InputConnectionCompat.commitContent(ic, ei, info, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        } catch (e: Exception) { false }
    }

    /** [uri] on the clipboard, and the user is told ([copied] and [notCopied] name the app). False when that failed. */
    internal fun toClipboard(ime: LatinIME, uri: Uri, ei: EditorInfo, title: String, mime: String,
                             copied: Int = R.string.myna_gif_not_taken, notCopied: Int = R.string.myna_gif_not_taken_no_copy): Boolean {
        val app = appName(ime, ei.packageName)
        return try {
            val cm = ime.getSystemService(ClipboardManager::class.java) ?: throw IllegalStateException()
            cm.setPrimaryClip(ClipData(ClipDescription(title.ifBlank { "GIF" }, arrayOf(mime)), ClipData.Item(uri)))
            // readable by any app that reads the clipboard: gone after a minute if it is still the clip
            MynaGif.main.postDelayed({
                runCatching { if (cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri == uri) cm.clearPrimaryClip() }
            }, CLIPBOARD_MS)
            toast(ime.getString(copied, app))
            true
        } catch (e: Exception) {
            toast(ime.getString(notCopied, app))
            false
        }
    }

    private fun appName(c: Context, pkg: String?): String {
        if (pkg == null) return "This app"
        return try {
            c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString().ifBlank { "This app" }
        } catch (e: Exception) { "This app" }
    }

    private fun toast(s: String) = KeyboardSwitcher.getInstance().showToast(s, false)
}
