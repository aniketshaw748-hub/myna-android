// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * Myna: the sticker folders the user gave through Android's folder picker: WhatsApp keeps every sticker he sent or got
 * in `Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Stickers`. Myna only reads there. The files stay where they
 * are: kept here are a list of their names (`noBackupFilesDir/myna_stickers/folder.txt`) and small pictures of the ones
 * that were on screen ([MynaStickerThumbs]).
 *
 * Which folders: Android's own list of lasting permissions is the truth, so a permission taken back in Settings is gone
 * here too. A folder above the sticker folder is fine: the sticker folders below it are found ([stickerDirs]).
 *
 * Android 11 and newer let the user give any folder below `Android/media`; blocked are the storage's root, Download,
 * Android itself, Android/data and Android/obb (ExternalStorageProvider.shouldBlockFromTree, read in Android 14).
 */
class MynaStickerFolder(private val app: Context, private val file: File) {
    /** One file: [doc] is its document id, [dir] the place of its folder in [Index.dirs]. */
    data class Entry(val dir: Int, val doc: String, val size: Long, val modified: Long)
    data class Dir(val tree: String, val doc: String, val modified: Long)
    data class Index(val dirs: List<Dir>, val entries: List<Entry>)

    @Volatile private var index: Index? = null

    /** The folders Myna may read now. */
    fun trees(): List<Uri> = app.contentResolver.persistedUriPermissions
        .filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }.sortedBy { it.persistedTime }.map { it.uri }

    fun stop(tree: Uri) = runCatching { app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }

    /** A folder's name for the user ("WhatsApp Stickers"). */
    fun name(tree: Uri): String = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull().orEmpty()
        .substringAfter(':').trimEnd('/').substringAfterLast('/').ifBlank { "Folder" }

    /** [name], but WhatsApp's folders by the app's name, whichever folder above the stickers was given. */
    fun label(tree: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull().orEmpty() + "/"
        return when {
            "/$BUSINESS/" in id -> "WhatsApp Business"
            "/$WHATSAPP/" in id -> "WhatsApp"
            else -> name(tree)
        }
    }

    /** What the last scan found (worker thread: reads the file the first time). */
    fun known(): Index = index ?: synchronized(this) {
        index ?: ((if (file.isFile) runCatching { parse(file.readLines()) }.getOrNull() else null) ?: Index(emptyList(), emptyList()))
            .also { index = it }
    }

    /**
     * Looks for new stickers (worker thread). Cheap when nothing changed: a folder's own date moves whenever a file comes
     * or goes, so only that is asked. Returns null when nothing changed.
     */
    @Synchronized fun rescan(): Index? {
        val old = known()
        val trees = trees()
        if (old.dirs.isNotEmpty() && trees.map { it.toString() }.toSet() == old.dirs.map { it.tree }.toSet() &&
            old.dirs.all { d -> d.modified > 0 && modified(Uri.parse(d.tree), d.doc) == d.modified }) return null
        val dirs = ArrayList<Dir>()
        val entries = ArrayList<Entry>()
        for (tree in trees) {
            val root = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: continue
            for (doc in stickerDirs(root, name(tree)) { d -> children(tree, d).filter { it.folder }.map { it.doc to it.name } }) {
                if (dirs.any { it.doc == doc }) continue // given twice, once by a folder above it
                val n = dirs.size
                dirs += Dir(tree.toString(), doc, modified(tree, doc))
                children(tree, doc).filter { !it.folder && isSticker(it.name, it.mime) && it.size in 1..MAX_FILE_BYTES }
                    .mapTo(entries) { Entry(n, it.doc, it.size, it.modified) }
            }
        }
        val new = Index(dirs, entries.sortedByDescending { it.modified }.take(MAX_ENTRIES))
        index = new
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(lines(new).joinToString("\n"))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
        return if (new == old) null else new
    }

    /** The stickers of [i] without the ones in [hidden], newest first. */
    fun stickers(i: Index, hidden: Set<String>): List<MynaSticker> {
        val trees = i.dirs.map { Uri.parse(it.tree) }
        return i.entries.mapNotNull { e ->
            val u = DocumentsContract.buildDocumentUriUsingTree(trees[e.dir], e.doc).toString()
            if (u in hidden || mark(u, e.modified) in hidden) null else MynaSticker(MynaSticker.Kind.FOLDER, u, time = e.modified)
        }
    }

    private class Child(val doc: String, val name: String, val mime: String, val size: Long, val modified: Long) {
        val folder get() = mime == Document.MIME_TYPE_DIR
    }

    private fun children(tree: Uri, doc: String): List<Child> = query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc))
    private fun modified(tree: Uri, doc: String): Long = query(DocumentsContract.buildDocumentUriUsingTree(tree, doc)).firstOrNull()?.modified ?: 0L

    /** Empty when the folder is gone or may not be read. */
    private fun query(uri: Uri): List<Child> = runCatching {
        app.contentResolver.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            val out = ArrayList<Child>(c.count.coerceAtLeast(0))
            while (c.moveToNext()) {
                val doc = c.getString(0) ?: continue
                out += Child(doc, c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getLong(3), c.getLong(4))
            }
            out
        }
    }.getOrNull().orEmpty()

    companion object {
        const val WHATSAPP = "com.whatsapp"
        const val BUSINESS = "com.whatsapp.w4b"
        const val MAX_FILE_BYTES = 8L * 1024 * 1024
        private const val MAX_ENTRIES = 8000
        private const val MAX_DEPTH = 5
        private const val MAX_FOLDERS_ASKED = 80
        private const val STORAGE = "com.android.externalstorage.documents"

        /** Where the picker opens for [pkg]: its sticker folder. The picker opens elsewhere if it does not exist. */
        fun startAt(pkg: String): Uri {
            val brand = if (pkg == BUSINESS) "WhatsApp Business" else "WhatsApp"
            return DocumentsContract.buildDocumentUri(STORAGE, "primary:Android/media/$pkg/$brand/Media/$brand Stickers")
        }

        /** What stands for a file in the list of ones left out because no decoder reads them. */
        fun mark(uri: String, modified: Long) = "$modified $uri"

        fun isSticker(name: String, mime: String): Boolean {
            if (name.startsWith(".")) return false
            val ext = name.substringAfterLast('.', "").lowercase()
            return mime == "image/webp" || mime == "image/png" || mime == "image/gif" || ext == "webp" || ext == "png" || ext == "gif"
        }

        private fun isStickerFolder(name: String) = name.contains("sticker", ignoreCase = true) && !name.startsWith(".")

        /**
         * The sticker folders in the folder the user gave: that one if its name says so, else those below it
         * ([foldersIn] gives a folder's folders as id to name), else that one after all (any folder of pictures). Pure.
         */
        fun stickerDirs(root: String, rootName: String, foldersIn: (String) -> List<Pair<String, String>>): List<String> {
            if (isStickerFolder(rootName)) return listOf(root)
            val found = ArrayList<String>()
            var level = listOf(root)
            var asked = 0
            for (depth in 1..MAX_DEPTH) {
                val next = ArrayList<Pair<String, String>>()
                for (d in level) {
                    if (asked++ >= MAX_FOLDERS_ASKED) break
                    for (f in foldersIn(d)) if (isStickerFolder(f.second)) found += f.first else if (!f.second.startsWith(".")) next += f
                }
                // the way to WhatsApp's folder first, in case there are too many to look into
                level = next.sortedBy { (_, n) -> if (n.contains("whatsapp", true) || n.equals("Media", true)) 0 else 1 }.map { it.first }
                if (level.isEmpty()) break
            }
            return found.ifEmpty { listOf(root) }
        }

        fun lines(i: Index): List<String> = i.dirs.map { "D\t${it.modified}\t${it.tree}\t${it.doc}" } +
            i.entries.filter { '\n' !in it.doc && '\t' !in it.doc }.map { "S\t${it.dir}\t${it.size}\t${it.modified}\t${it.doc}" }

        fun parse(lines: List<String>): Index {
            val dirs = ArrayList<Dir>()
            val entries = ArrayList<Entry>()
            for (l in lines) {
                val p = l.split('\t')
                if (p[0] == "D" && p.size == 4) dirs += Dir(p[2], p[3], p[1].toLongOrNull() ?: 0L)
                if (p[0] == "S" && p.size == 5) entries += Entry(p[1].toIntOrNull() ?: continue, p[4], p[2].toLongOrNull() ?: 0L, p[3].toLongOrNull() ?: 0L)
            }
            return Index(dirs, entries.filter { it.dir in dirs.indices })
        }

        /** All of [s], or null when it is over [max] bytes. */
        fun readAtMost(s: InputStream, max: Long = MAX_FILE_BYTES): ByteArray? {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = s.read(buf)
                if (n < 0) return out.toByteArray()
                out.write(buf, 0, n)
                if (out.size() > max) return null
            }
        }
    }
}
