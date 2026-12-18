// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.Executors

/**
 * Hands vault pictures and files to the app the user pastes or shares them into, read-only, through opaque URIs
 * (content://com.aniket.voicebubble.vault/f/<id>, a later page /p/<id>/<n>, a converted picture /o/<id>.<ext>). Not
 * exported: an app can only open a URI it was granted (commitContent's read grant, the clipboard's, a share's).
 *
 * Every stored file is sealed (VaultStream), so nothing is served from a file: the plaintext is decrypted chunk by
 * chunk straight into a pipe ([ParcelFileDescriptor.createReliablePipe]); no decrypted copy is ever written to disk.
 * A chunk that fails its check ends the pipe with an error (the reader sees a failed read, never a quietly short file).
 * The paste gate is checked here, at the decrypt (VaultStore.openForPaste): an item with "Ask before pasting" is served
 * only through a release made for that paste or share, one open of that one page (or converted picture) within a
 * minute; an app that kept an older grant gets nothing from a later, unrelated unlock. Items without the gate are
 * served to any app holding a grant. Passwords are never served (their blobs are not reachable from any URI).
 */
class VaultProvider : ContentProvider() {
    override fun onCreate() = true

    private class Target(val item: VaultIndex.Item, val page: Int, val convertTo: String?)

    private fun resolve(uri: Uri): Target? {
        val ctx = context ?: return null
        val vault = Vault.get(ctx)
        val seg = uri.pathSegments
        val (id, page, convert) = when {
            seg.size == 2 && seg[0] == "f" && seg[1].matches(ID) -> Triple(seg[1], 0, null)
            seg.size == 3 && seg[0] == "p" && seg[1].matches(ID) && seg[2].matches(Regex("[0-9]{1,2}")) -> Triple(seg[1], seg[2].toInt(), null)
            seg.size == 2 && seg[0] == "o" && seg[1].matches(OUT) ->
                Triple(seg[1].substringBefore('.'), 0, if (seg[1].endsWith(".png")) "image/png" else "image/jpeg")
            else -> return null
        }
        val item = vault.item(id) ?: return null
        if (item.kind == VaultIndex.Kind.SECRET || page >= item.pageCount) return null
        return Target(item, page, convert)
    }

    override fun getType(uri: Uri): String? {
        val t = resolve(uri) ?: return null
        return t.convertTo ?: t.item.mimeOf(t.page)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read only")
        val t = resolve(uri) ?: throw FileNotFoundException()
        val vault = Vault.get(context!!)
        // Android's own share sheet drawing its preview does not use up a gated item's single release: it may look
        // while the release lasts, and the app the user then picks still gets its one open
        val peek = runCatching { callingPackage }.getOrNull() in SYSTEM_PREVIEW
        // opened (and the gate checked) before the pipe exists: a closed gate is an error here, not an empty file
        val input: InputStream = if (t.convertTo != null) {
            (vault.converted(t.item.id, t.convertTo, consume = !peek) ?: throw FileNotFoundException()).inputStream()
        } else try {
            vault.store.openForPaste(t.item.id, t.page, consume = !peek)
        } catch (e: VaultStore.Gated) {
            throw FileNotFoundException("locked")
        } catch (e: Exception) {
            throw FileNotFoundException()
        }
        val pipe = ParcelFileDescriptor.createReliablePipe()
        writers.execute {
            val w = pipe[1]
            try {
                FileOutputStream(w.fileDescriptor).use { out -> input.use { it.copyTo(out, 64 * 1024) } }
                w.close()
            } catch (e: Exception) {
                runCatching { w.closeWithError("unreadable") }
            }
        }
        return pipe[0]
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val t = resolve(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val mime = t.convertTo ?: t.item.mimeOf(t.page)
        val ext = VaultInsert.extension(mime)
        val base = t.item.label.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").take(60).ifBlank { "file" } +
            if (t.item.pageCount > 1) " ${t.page + 1}" else ""
        val name = if (base.endsWith(".$ext", ignoreCase = true)) base else "$base.$ext"
        val size: Long? = if (t.convertTo != null) null else t.item.pages.getOrNull(t.page)?.size ?: t.item.size
        val row = cols.map { c ->
            when (c) {
                OpenableColumns.DISPLAY_NAME -> name
                OpenableColumns.SIZE -> size
                else -> null
            }
        }
        return MatrixCursor(cols, 1).apply { addRow(row) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        private val ID = Regex("[0-9a-f]{8,64}")
        private val OUT = Regex("[0-9a-f]{8,64}\\.(png|jpg)")
        /** The system share sheet (its preview), across Android 9-16. */
        private val SYSTEM_PREVIEW = setOf("android", "com.android.intentresolver", "com.google.android.intentresolver")
        private val writers = Executors.newCachedThreadPool { r -> Thread(r, "MynaVaultPipe").apply { isDaemon = true } }
    }
}
