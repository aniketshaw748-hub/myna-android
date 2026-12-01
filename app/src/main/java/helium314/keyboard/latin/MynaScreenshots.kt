// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Outline
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.BaseColumns
import android.provider.MediaStore
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.webkit.MimeTypeMap
import android.widget.ImageView
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.isVisible
import com.aniket.voicebubble.Prefs
import com.aniket.voicebubble.ScreenshotAccess
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.databinding.ClipboardSuggestionBinding
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ChecksumCalculator
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.prefs
import java.io.File
import java.io.FileOutputStream

/**
 * "The screenshot you just took is ready to paste": a chip with its thumbnail above the keys, one tap pastes it.
 *
 * While the keyboard service lives (and only with Myna's switch on and full image access, see [ScreenshotAccess]),
 * a [ContentObserver] on MediaStore images wakes a background thread. That thread looks at the newest image only:
 * if its folder or name says "screenshot" and it was added in the last [NEW_SECONDS] seconds, it copies the file
 * into the keyboard's own clipboard file store, makes a small thumbnail and hands both to the main thread, which
 * adds it to the clipboard history (so the Clipboard panel has it and it can be granted to the receiving app) and,
 * if the keyboard is open, shows the chip at once. The system clipboard is never touched for this. Nothing leaves
 * the phone.
 *
 * Hooks: [ClipboardHistoryManager] (start, stop, the chip comes before its own clipboard chip) and
 * [ClipboardDao.addScreenshot] (storage and "keep the newest few").
 */
object MynaScreenshots {
    private const val TAG = "MynaScreenshots"

    /** Label of the clipboard entries made here; the Clipboard panel and [ClipboardDao.addScreenshot] go by it. */
    const val LABEL = "Screenshot"
    /** A change counts only for an image added this recently. */
    private const val NEW_SECONDS = 15L
    /** Unpinned screenshots kept in the clipboard history; older ones are deleted. */
    private const val KEEP = 3
    /** Checked once more after a change, in case the file was still being written and no later change comes. */
    private const val RECHECK_MS = 700L
    /** How often the switch and the permission are read again while the keyboard is in use. */
    private const val ALLOWED_CHECK_MS = 1500L
    private const val THUMB_WIDTH_DP = 40
    private const val THUMB_CORNER_DP = 6

    private class Shot(val filename: String, val mimeType: String, val takenAt: Long, val thumb: Bitmap?)

    // main thread only
    private val main = Handler(Looper.getMainLooper())
    private var ime: LatinIME? = null
    private var worker: HandlerThread? = null
    private var observer: ContentObserver? = null
    private var lastAllowedCheck = 0L
    private var fresh: Shot? = null      // the chip; null once pasted, dismissed or too old
    private var ownCopy: Uri? = null     // what the chip put on the system clipboard (box that takes no pictures)

    // worker thread only
    @Volatile private var lastSeenId = -1L

    fun start(latinIME: LatinIME) {
        ime = latinIME
        lastAllowedCheck = 0L
        refresh()
    }

    fun stop() {
        unwatch()
        main.removeCallbacksAndMessages(null)
        ime = null
    }

    /** Starts or stops watching when Myna's switch or the permission changed. Cheap; called when the strip is set. */
    fun refresh() {
        val ime = ime ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastAllowedCheck < ALLOWED_CHECK_MS) return
        lastAllowedCheck = now
        val allowed = isAllowed(ime)
        if (allowed && observer == null) watch(ime)
        else if (!allowed && observer != null) unwatch()
    }

    private fun isAllowed(c: Context): Boolean =
        Prefs(c).pasteScreenshots && ScreenshotAccess.granted(c)
            // the user's "keep files in clipboard history" choice (HeliBoard setting) is respected too
            && c.prefs().getBoolean(Settings.PREF_CLIPBOARD_USE_FILES, Defaults.PREF_CLIPBOARD_USE_FILES)

    private fun watch(ime: LatinIME) {
        if (ClipboardDao.getInstance(ime) == null) return // storage not available (yet), try again on the next refresh
        val dir = ClipboardDao.clipFilesDir
        val thumbPx = (THUMB_WIDTH_DP * 2 * ime.resources.displayMetrics.density).toInt()
        val thread = HandlerThread(TAG, Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        val handler = Handler(thread.looper)
        lateinit var obs: ContentObserver
        val recheck = Runnable { scan(ime, obs, dir, thumbPx, NEW_SECONDS) }
        obs = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                handler.removeCallbacks(recheck)
                scan(ime, this, dir, thumbPx, NEW_SECONDS)
                handler.postDelayed(recheck, RECHECK_MS)
            }
        }
        try {
            ime.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, obs)
        } catch (e: Exception) {
            Log.w(TAG, "can't watch for screenshots", e)
            thread.quit()
            return
        }
        worker = thread
        observer = obs
        // a screenshot taken while the keyboard was not watching (just allowed, or the service was restarted)
        handler.post { scan(ime, obs, dir, thumbPx, ClipboardHistoryManager.RECENT_TIME_MILLIS / 1000) }
    }

    private fun unwatch() {
        observer?.let { obs -> ime?.let { runCatching { it.contentResolver.unregisterContentObserver(obs) } } }
        observer = null
        worker?.quit()
        worker = null
        fresh = null
    }

    // ---- background thread ----

    private class Newest(val id: Long, val isScreenshot: Boolean, val pending: Boolean, val mimeType: String,
                         val addedSeconds: Long, val size: Long)

    /** Looks at the newest image added in the last [windowSeconds]; if it is a new screenshot, stores it. */
    private fun scan(context: Context, obs: ContentObserver, dir: File, thumbPx: Int, windowSeconds: Long) {
        try {
            val newest = newestImage(context, System.currentTimeMillis() / 1000 - windowSeconds) ?: return
            if (newest.id == lastSeenId) return
            if (newest.pending) return // still being written: the change that finishes it (or the recheck) comes back here
            if (!newest.isScreenshot) {
                lastSeenId = newest.id
                return
            }
            val maxBytes = context.prefs().getInt(Settings.PREF_CLIPBOARD_FILES_SIZE_LIMIT, Defaults.PREF_CLIPBOARD_FILES_SIZE_LIMIT) * 1000000L
            if (newest.size > maxBytes) {
                lastSeenId = newest.id
                return
            }
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, newest.id)
            val filename = copyIn(context, uri, dir, newest.mimeType) ?: return // not readable yet: the recheck tries again
            lastSeenId = newest.id
            val thumb = thumbnail(File(dir, filename), thumbPx)
            val takenAt = minOf(newest.addedSeconds * 1000, System.currentTimeMillis())
            main.post { stored(obs, Shot(filename, newest.mimeType, takenAt, thumb)) }
        } catch (e: Exception) {
            Log.w(TAG, "could not check for a screenshot", e) // e.g. SecurityException right after the permission was taken away
        }
    }

    private fun newestImage(context: Context, minAddedSeconds: Long): Newest? {
        val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        @Suppress("DEPRECATION") // DATA is only read on Android 9, which has no RELATIVE_PATH
        val where = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.MediaColumns.RELATIVE_PATH
            else MediaStore.MediaColumns.DATA
        val pendingColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.MediaColumns.IS_PENDING else null
        val projection = listOfNotNull(BaseColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE, where, pendingColumn).toTypedArray()
        val selection = "${MediaStore.MediaColumns.DATE_ADDED} >= ?"
        val args = arrayOf(minAddedSeconds.toString())
        val order = "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${BaseColumns._ID} DESC"
        val cursor: Cursor? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.contentResolver.query(uri, projection, Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order)
                putInt(ContentResolver.QUERY_ARG_LIMIT, 1)
            }, null)
        } else {
            context.contentResolver.query(uri, projection, selection, args, order) // only the first row is read
        }
        cursor?.use {
            if (!it.moveToFirst()) return null
            val name = it.getString(1).orEmpty()
            val folder = it.getString(5).orEmpty()
            return Newest(
                id = it.getLong(0),
                isScreenshot = name.contains("screenshot", true) || folder.contains("screenshot", true),
                pending = pendingColumn != null && it.getInt(6) != 0,
                mimeType = it.getString(3)?.takeIf { type -> type.startsWith("image/") } ?: "image/png",
                addedSeconds = it.getLong(2),
                size = it.getLong(4),
            )
        }
        return null
    }

    /** Copies the image into the clipboard file store, named like ClipboardDao.addClipUri names files. */
    private fun copyIn(context: Context, uri: Uri, dir: File, mimeType: String): String? {
        val temp = File(context.filesDir, "temp_screenshot") // not in [dir], which the clipboard provider serves
        temp.delete()
        try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { inp -> FileOutputStream(temp).use { inp.copyTo(it, 64 * 1024) } }
            if (temp.length() == 0L) return null
            val sha256 = ChecksumCalculator.checksum(temp) ?: return null
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)?.let { ".$it" } ?: ""
            val file = File(dir, sha256 + extension)
            if (!file.exists() && !temp.renameTo(file)) return null
            return file.name
        } catch (e: Exception) {
            Log.w(TAG, "could not copy the screenshot", e)
            return null
        } finally {
            temp.delete()
        }
    }

    /** A small bitmap for the chip: decoded at a power-of-two size still at least [targetPx] on its short side. */
    private fun thumbnail(file: File, targetPx: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= targetPx) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    // ---- main thread ----

    private fun stored(obs: ContentObserver, shot: Shot) {
        val ime = ime
        val dao = ime?.let { ClipboardDao.getInstance(it) }
        if (ime == null || dao == null || observer !== obs) { // switched off or stopped meanwhile
            if (dao?.getAll()?.none { it.filename == shot.filename } != false)
                runCatching { File(ClipboardDao.clipFilesDir, shot.filename).delete() }
            return
        }
        dao.addScreenshot(shot.takenAt, shot.filename, shot.mimeType, LABEL, KEEP, ime)
        fresh = shot
        // keyboard already open: show the chip now, unless a word is being typed (then it shows at the next pause)
        if (ime.isInputViewShown && ime.mInputLogic.composingLength == 0)
            ime.setNeutralSuggestionStrip()
    }

    /** True if [uri] is the screenshot this chip copied to the system clipboard. */
    fun isOwnCopy(uri: Uri?): Boolean = uri != null && uri == ownCopy

    /** The chip, or null when there is no fresh screenshot for this text box. */
    fun suggestionView(manager: ClipboardHistoryManager, editorInfo: EditorInfo?, parent: ViewGroup): View? {
        val ime = ime ?: return null
        val shot = fresh ?: return null
        if (observer == null) return null
        if (System.currentTimeMillis() - shot.takenAt > ClipboardHistoryManager.RECENT_TIME_MILLIS) {
            fresh = null
            return null
        }
        val inputType = editorInfo?.inputType ?: InputType.TYPE_NULL
        if (InputTypeUtils.isAnyPasswordInputType(inputType) || InputTypeUtils.isNumberInputType(inputType)) return null
        if (entryFor(ime, shot) == null) { // deleted from the Clipboard panel or by retention
            fresh = null
            return null
        }

        val binding = ClipboardSuggestionBinding.inflate(LayoutInflater.from(ime), parent, false)
        val colors = Settings.getValues().mColors
        val textView = binding.clipboardSuggestionText
        val clipIcon = KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.PASTE.name.lowercase())
        clipIcon?.setBounds(0, 0, textView.lineHeight, textView.lineHeight)
        textView.setCompoundDrawablesRelative(clipIcon, null, null, null)
        KeyboardTypeface.applyToTextView(textView)
        textView.text = LABEL
        textView.setTextColor(colors.get(ColorType.KEY_TEXT))
        clipIcon?.let { colors.setColor(it, ColorType.CLIPBOARD_SUGGESTION_ICON) }

        val imageView = binding.clipboardSuggestionImage
        if (shot.thumb != null) {
            val density = ime.resources.displayMetrics.density
            imageView.layoutParams = imageView.layoutParams.apply {
                width = (THUMB_WIDTH_DP * density).toInt()
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
            imageView.adjustViewBounds = false
            imageView.scaleType = ImageView.ScaleType.CENTER_CROP
            val corner = THUMB_CORNER_DP * density
            imageView.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(view.paddingLeft, view.paddingTop, view.width - view.paddingRight,
                        view.height - view.paddingBottom, corner)
                }
            }
            imageView.clipToOutline = true
            imageView.setImageBitmap(shot.thumb)
            imageView.contentDescription = "Paste screenshot"
            imageView.isVisible = true
        }

        val onClick = View.OnClickListener {
            fresh = null
            paste(ime, shot)
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            manager.removeClipboardSuggestion()
        }
        textView.setOnClickListener(onClick)
        imageView.setOnClickListener(onClick)

        val closeButton = binding.clipboardSuggestionClose
        closeButton.setImageDrawable(KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
        closeButton.scaleX = 0.8f // same as the clipboard chip
        closeButton.scaleY = 0.8f
        closeButton.setOnClickListener {
            fresh = null
            manager.removeClipboardSuggestion()
        }
        colors.setColor(closeButton, ColorType.REMOVE_SUGGESTION_ICON)
        colors.setBackground(binding.root, ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)
        return binding.root
    }

    private fun entryFor(ime: LatinIME, shot: Shot): ClipboardHistoryEntry? =
        ClipboardDao.getInstance(ime)?.getAll()?.firstOrNull { it.filename == shot.filename }

    /** Pastes into a box that takes pictures; anywhere else puts the screenshot on the clipboard and says so. */
    private fun paste(ime: LatinIME, shot: Shot) {
        val entry = entryFor(ime, shot) ?: return
        val content = entry.getContentInfo(ime)
        val editorInfo = ime.currentInputEditorInfo
        if (editorInfo != null && EditorInfoCompat.getContentMimeTypes(editorInfo).any { content.description.hasMimeType(it) }) {
            ime.mInputLogic.mConnection.commitContent(content, editorInfo) // the app gets a read grant for this one file
            return
        }
        try {
            val clipboard = ime.getSystemService(ClipboardManager::class.java) ?: return
            ownCopy = content.contentUri
            clipboard.setPrimaryClip(ClipData(content.description, ClipData.Item(content.contentUri)))
            KeyboardSwitcher.getInstance().showToast("This box doesn't take pictures from the keyboard. Screenshot copied.", false)
        } catch (e: Exception) {
            Log.w(TAG, "could not copy the screenshot", e)
        }
    }
}
