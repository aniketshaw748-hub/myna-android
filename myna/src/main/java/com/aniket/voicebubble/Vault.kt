// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Arrays
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * The vault: documents, pictures, files, texts and passwords, kept on the phone and (when pinned) pasted from the
 * keyboard. Everything lives under `noBackupFilesDir/vault/` (Android never backs that folder up or moves it to a new
 * phone) and every stored file is sealed with the file key ([VaultStore] has the layout, [VaultStream] the format,
 * [VaultFileKey] the key). Passwords are separate: AES-256-GCM under a key that needs a fresh unlock (VaultCrypto).
 *
 * Nothing about vault items is logged or counted in analytics. The keyboard and the app run in one process, so this
 * one instance serves both.
 */
class Vault private constructor(context: Context) {
    private val app = context.applicationContext
    val dir = File(app.noBackupFilesDir, "vault")
    val fileKey = VaultFileKey(app, dir)
    private val keys: VaultKeys = keysForTests ?: fileKey
    val store = VaultStore(dir, keys, { VaultAuth.fresh() }, { VaultSession.isOpen })
    val index get() = store.index
    val keystore = VaultKeystore(app)
    val crypto = VaultCrypto(keystore)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    /** The first start of 2.6.0 seals the older plain vault ([VaultStore.migrate]); false until it has. */
    @Volatile var migrated = false
        private set

    init {
        VaultSession.install(app)        // the lock's screen-off receiver and idle timer live in the process (REVIEW-4 M7)
        // a plain camera capture never outlives a lock (REVIEW-4 M2)
        VaultSession.onLock { VaultCameraProvider.sweep(app); store.dropReleases() }
        // Android 15+: the file key's Keystore key needs an unlocked device; dropping the unwrapped data key when the
        // screen goes off makes that hold for a running process too, not only a cold one (REVIEW-4 minor 5)
        VaultSession.onScreenOff { if (android.os.Build.VERSION.SDK_INT >= 35) keys.dropCache() }
        // ... nor a process: whatever a killed process left goes at start, before anything here can arm a new one
        runCatching { VaultCameraProvider.sweep(app) }
    }

    /**
     * Seals what an older version left plain; tried at start and again whenever the vault is opened. [fromApp]: the
     * app's Vault tab asked (a PDF's pages may then be rendered to pictures); at process start, which opening the
     * keyboard can trigger, no PDF is ever parsed (REVIEW-4 minor 14): such a PDF is sealed and shown with its icon.
     */
    fun migrateNow(fromApp: Boolean = false) {
        if (migrated) return
        val ok = runCatching { store.migrate(if (fromApp) pictures else picturesNoPdf) }.getOrDefault(false)
        migrateTried = true
        if (ok) migrated = true
        changed()
    }

    /** The first migration attempt of this process has run (until then an unreadable index means "still sealing"). */
    @Volatile var migrateTried = false
        private set

    // lazy: the migration may run on the vault thread before this constructor has got this far
    private val pictures: VaultStore.Pictures by lazy { object : VaultStore.Pictures {
        override fun thumbnail(mime: String, plain: File): ByteArray? = when {
            mime.startsWith("image/") -> runCatching { decodeSmall(ImageDecoder.createSource(plain), THUMB_PX) }.getOrNull()?.let { jpeg(it) }
            mime == "application/pdf" -> runCatching { pdfFirst(ParcelFileDescriptor.open(plain, ParcelFileDescriptor.MODE_READ_ONLY), THUMB_PX) }.getOrNull()
            else -> null
        }
        override fun pdfPages(plain: File): List<ByteArray> = runCatching {
            mutableListOf<ByteArray>().also { out ->
                pdfJpegs(ParcelFileDescriptor.open(plain, ParcelFileDescriptor.MODE_READ_ONLY), PAGE_PX, VaultIndex.MAX_PAGES) { _, b -> out += b }
            }
        }.getOrDefault(emptyList())
    } }

    private val picturesNoPdf: VaultStore.Pictures by lazy { object : VaultStore.Pictures {
        override fun thumbnail(mime: String, plain: File): ByteArray? = if (mime == "application/pdf") null else pictures.thumbnail(mime, plain)
        override fun pdfPages(plain: File): List<ByteArray> = emptyList()
    } }

    fun items(): List<VaultIndex.Item> = index.all()
    /** What the keyboard lists: the pinned ones; gated ones without their detail values (VaultStore.forKeyboard). */
    fun pinned(): List<VaultIndex.Item> = store.forKeyboard(index.all().filter { it.pinned })
    fun item(id: String) = index.get(id)

    /** [l] runs on the main thread after any change. */
    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun changed() = main.post { listeners.forEach { it() } }

    // ---- adding --------------------------------------------------------------------------

    sealed class Added {
        data class Ok(val item: VaultIndex.Item) : Added()
        data class Refused(val why: String) : Added()
    }

    /** What the save sheet shows before anything is stored: the name, size and type a picked or shared file reports. */
    data class Incoming(val uri: Uri?, val file: File?, val name: String?, val size: Long, val mime: String)

    fun describe(uri: Uri): Incoming {
        val cr = app.contentResolver
        var name: String? = null; var size = -1L
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) { name = it.getString(0); if (!it.isNull(1)) size = it.getLong(1) }
            }
        }
        val mime = runCatching { cr.getType(uri) }.getOrNull() ?: guessMime(name)
        return Incoming(uri, null, name, size, mime)
    }

    fun describe(f: File, name: String, mime: String) = Incoming(null, f, name, f.length(), mime)

    private fun open(src: Incoming): InputStream? = src.file?.inputStream() ?: src.uri?.let { app.contentResolver.openInputStream(it) }

    /** "Phone storage is full..." when the phone can't take [bytes] more (with room to spare), else null. */
    fun storageFull(bytes: Long): String? {
        val free = dir.apply { mkdirs() }.usableSpace
        val need = bytes + bytes / 5 + 20L * 1024 * 1024
        return if (free < need) "Phone storage is full. Free ${VaultIndex.mb(need - free + 1)}, then try again." else null
    }

    /**
     * Stores [sources] as ONE document (pages in order: front and back, several photos kept together) or each as its own
     * ([separate]). Off the main thread. Each page is sealed as it is read (never a plain copy), its SHA-256 taken on the
     * way; a PDF's pages are rendered to pictures from the seekable original and sealed too; the thumbnail likewise.
     */
    fun addDocuments(sources: List<Incoming>, label: String, category: VaultCategory, pinned: Boolean, askPaste: Boolean,
                     separate: Boolean = false): List<Added> {
        if (sources.isEmpty()) return emptyList()
        if (separate && sources.size > 1) return sources.map {
            addDocuments(listOf(it), VaultCategory.nameFrom(it.name) ?: label, category, pinned, askPaste).first()
        }
        if (sources.size > VaultIndex.MAX_PAGES) return listOf(Added.Refused("A document holds up to ${VaultIndex.MAX_PAGES} pages."))
        val known = sources.sumOf { it.size.coerceAtLeast(0) }
        sources.firstOrNull { it.size > VaultIndex.MAX_FILE }?.let { return listOf(Added.Refused(tooLarge(it))) }
        index.whyNot(known)?.let { return listOf(Added.Refused(it)) }
        storageFull(known)?.let { return listOf(Added.Refused(it)) }
        val id = VaultIndex.newId()
        val pages = mutableListOf<VaultIndex.Page>()
        try {
            sources.forEachIndexed { n, src -> pages += sealPage(id, n, src) }
        } catch (e: Exception) {
            store.deleteFiles(id)
            return listOf(Added.Refused(when (e) {
                is VaultStore.TooBig -> tooLarge(sources.first())
                is IOException -> storageFull(known) ?: "Could not save that file"
                else -> "Could not save that file"
            }))
        }
        if (pages.any { it.size == 0L }) { store.deleteFiles(id); return listOf(Added.Refused("That file is empty")) }
        // no name in it: it may show in a toast (not a secure window), from Share with no unlock (REVIEW-4 minor 17)
        duplicateOf(pages[0].hash)?.let { store.deleteFiles(id); return listOf(Added.Refused("Already in your Vault")) }
        val total = pages.sumOf { it.size }
        index.whyNot(total)?.let { store.deleteFiles(id); return listOf(Added.Refused(it)) }
        makeThumb(id, pages[0].mime, sources[0])
        val kind = if (pages.all { it.mime.startsWith("image/") }) VaultIndex.Kind.IMAGE else VaultIndex.Kind.FILE
        val item = VaultIndex.Item(id, kind, label.ifBlank { VaultIndex.defaultLabel(kind) }, mime = pages[0].mime, size = total,
            created = System.currentTimeMillis(), category = category.code, pinned = pinned, pages = pages,
            askPaste = askPaste, enc = 1)
        if (!index.putAll(listOf(item))) { store.deleteFiles(id); return listOf(Added.Refused(UNREADABLE)) }
        changed()
        return listOf(Added.Ok(index.get(id) ?: item))
    }

    /** Adds [src] as the next page of document [id]. */
    fun addPage(id: String, src: Incoming): Added {
        val item = index.get(id) ?: return Added.Refused("That document is gone")
        if (item.enc != 1) return Added.Refused("Try again in a moment")
        if (item.pages.size >= VaultIndex.MAX_PAGES) return Added.Refused("A document holds up to ${VaultIndex.MAX_PAGES} pages.")
        if (src.size > VaultIndex.MAX_FILE) return Added.Refused(tooLarge(src))
        index.whyNot(src.size.coerceAtLeast(0))?.let { return Added.Refused(it) }
        storageFull(src.size.coerceAtLeast(0))?.let { return Added.Refused(it) }
        val n = item.pages.size
        val page = try { sealPage(id, n, src) } catch (e: Exception) {
            listOf(store.pageFile(id, n)).forEach { VaultStore.wipe(it) }
            return Added.Refused(if (e is VaultStore.TooBig) tooLarge(src) else "Could not add that page")
        }
        val kind = if ((item.pages + page).all { it.mime.startsWith("image/") }) VaultIndex.Kind.IMAGE else VaultIndex.Kind.FILE
        if (!index.edit(id) { it.copy(pages = it.pages + page, size = it.size + page.size, kind = kind) }) return Added.Refused(UNREADABLE)
        changed()
        return Added.Ok(index.get(id)!!)
    }

    private fun tooLarge(src: Incoming) = "This file is ${VaultIndex.mb(src.size)}. The Vault takes files up to " +
        "${VaultIndex.mb(VaultIndex.MAX_FILE)}, so it was not saved. Share each page on its own, or a smaller PDF."

    private fun sealPage(id: String, n: Int, src: Incoming): VaultIndex.Page {
        val dest = store.pageFile(id, n)
        val sealed = (open(src) ?: throw IOException("open")).use { store.sealTo(dest, it, VaultIndex.MAX_FILE) }
        val head = runCatching { store.openSealed(dest).use { s -> ByteArray(32).let { b -> b.copyOf(maxOf(s.read(b), 0)) } } }.getOrDefault(ByteArray(0))
        val mime = VaultInsert.storedType(VaultInsert.sniff(head), src.mime.takeIf { it != "application/octet-stream" } ?: guessMime(src.name))
        var renders = 0
        if (mime == "application/pdf") {
            val pfd = runCatching { src.file?.let { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
                ?: src.uri?.let { app.contentResolver.openFileDescriptor(it, "r") } }.getOrNull()
            // one page at a time, each sealed before the next is drawn; a hostile or huge PDF is kept, shown by its icon
            if (pfd != null) renders = pdfJpegs(pfd, PAGE_PX, VaultIndex.MAX_PAGES) { k, b -> store.sealBytes(store.renderFile(id, n, k), b) }
        }
        return VaultIndex.Page(mime, sealed.size, sealed.hash, renders)
    }

    private fun makeThumb(id: String, mime: String, src: Incoming) {
        val bitmap = try {
            when {
                mime.startsWith("image/") -> src.file?.let { decodeSmall(ImageDecoder.createSource(it), THUMB_PX) }
                    ?: src.uri?.let { decodeSmall(ImageDecoder.createSource(app.contentResolver, it), THUMB_PX) }
                mime == "application/pdf" -> store.readRender(id, 0, 0)?.let { b ->
                    BitmapFactory.decodeByteArray(b, 0, b.size)?.let { full -> scale(full, THUMB_PX) } }
                else -> null
            }
        } catch (t: Throwable) { null } ?: return
        runCatching { store.sealBytes(store.thumbFile(id), jpeg(bitmap)) }
    }

    private fun duplicateOf(hash: String) = index.all().firstOrNull { i -> i.pages.any { it.hash == hash } }

    /** Copies a file the app already has (a clipboard screenshot) in, pinned. Off the main thread. */
    fun addFromFile(src: File, label: String, mime: String?): Added {
        if (src.length() == 0L) return Added.Refused("That picture is empty")
        val m = mime ?: "application/octet-stream"
        return addDocuments(listOf(describe(src, label, m)), label, VaultCategory.guess(label), pinned = true, askPaste = false).first()
    }

    /**
     * A text to paste (the keyboard's Pin to vault, the app's "Text or note", text shared into Myna). [askPaste]: the
     * paste gate, as for documents (on by default for anything that came through Share: VaultShareActivity).
     */
    fun addText(label: String, text: String, category: VaultCategory = VaultCategory.OTHER, pinned: Boolean = true,
                askPaste: Boolean = false): Added {
        val bytes = text.toByteArray(Charsets.UTF_8)
        index.whyNot(bytes.size.toLong())?.let { return Added.Refused(it) }
        val id = VaultIndex.newId()
        val sealed = try { store.sealBytes(store.pageFile(id, 0), bytes) }
            catch (e: Exception) { store.deleteFiles(id); return Added.Refused("Could not save that text") }
        finally { Arrays.fill(bytes, 0) }
        val item = VaultIndex.Item(id, VaultIndex.Kind.TEXT, textLabel(label, text, askPaste), mime = "text/plain",
            size = sealed.size, created = System.currentTimeMillis(), category = category.code, pinned = pinned,
            pages = listOf(VaultIndex.Page("text/plain", sealed.size, sealed.hash)), askPaste = askPaste, enc = 1)
        if (!index.putAll(listOf(item))) { store.deleteFiles(id); return Added.Refused(UNREADABLE) }
        changed()
        return Added.Ok(index.get(id) ?: item)
    }

    /** Encrypts and stores a password. [secret] is zeroed here. NeedsAuth: unlock first, then call again. */
    fun addSecret(label: String, username: String, secret: CharArray): VaultCrypto.Result<VaultIndex.Item> {
        try {
            if (!keystore.isDeviceSecure()) return VaultCrypto.Result.NoLock
            if (secretsLost()) return VaultCrypto.Result.KeyGone      // reset the old ones first (the vault screen offers it)
            index.whyNot(0)?.let { return VaultCrypto.Result.Corrupt }
            val id = VaultIndex.newId()
            var enc = crypto.encrypt(id, secret)
            // no passwords left and the key is dead (the screen lock was removed and set again): a new key, once
            if (enc is VaultCrypto.Result.KeyGone && index.all().none { it.kind == VaultIndex.Kind.SECRET }) {
                forgetLostKey()
                enc = crypto.encrypt(id, secret)
            }
            return when (val r = enc) {
                is VaultCrypto.Result.Ok -> {
                    try { secretFile(id).apply { parentFile?.mkdirs(); writeBytes(r.value); own(this) } }
                    catch (e: IOException) { secretFile(id).delete(); return VaultCrypto.Result.Corrupt }
                    finally { Arrays.fill(r.value, 0) }
                    val item = index.add(VaultIndex.Kind.SECRET, label, username = username, id = id)
                        ?: run { VaultStore.wipe(secretFile(id)); return VaultCrypto.Result.Corrupt }
                    changed()
                    VaultCrypto.Result.Ok(item)
                }
                is VaultCrypto.Result.KeyGone -> { markLost(); VaultCrypto.Result.KeyGone }
                else -> @Suppress("UNCHECKED_CAST") (r as VaultCrypto.Result<Nothing>)
            }
        } finally {
            Arrays.fill(secret, '\u0000')
        }
    }

    // ---- reading -------------------------------------------------------------------------

    /** The password of [id]; the caller types it and zeroes the array. Needs an unlock within the last 30 s. */
    fun revealSecret(id: String): VaultCrypto.Result<CharArray> {
        val blob = runCatching { secretFile(id).readBytes() }.getOrNull() ?: return VaultCrypto.Result.Corrupt
        return crypto.decrypt(id, blob).also {
            Arrays.fill(blob, 0)
            if (it is VaultCrypto.Result.KeyGone) { markLost(); changed() }
        }
    }

    /** The words of a text, for the keyboard (behind the paste gate: null when it asks first and nobody unlocked). */
    fun readText(id: String): String? = runCatching { store.openForPaste(id).use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull()

    /** The same for the app's own screens (the section is open). */
    fun readTextForApp(id: String): String? = runCatching { store.openForApp(id).use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull()

    /** True when [item] pastes from the keyboard without an unlock (no "Ask before pasting"). */
    fun mayPaste(item: VaultIndex.Item) = store.mayPaste(item)

    /** Detail [n] of [id] for the keyboard, behind the paste gate (a release made for that detail). */
    fun detailForPaste(id: String, n: Int): String? = store.detailForPaste(id, n)

    /** The keyboard's thumbnail of [id], decoded to about [w] x [h]; null for none (or behind the gate). */
    fun thumbForKeyboard(id: String, w: Int, h: Int): Bitmap? = store.thumbForKeyboard(id)?.let { decodeSized(it, w, h) }

    /** The app's thumbnail of [id] (the section is open). */
    fun thumbForApp(id: String, w: Int, h: Int): Bitmap? =
        runCatching { store.readForApp(store.thumbFile(id)) }.getOrNull()?.let { decodeSized(it, w, h) }

    /** Picture [k] of PDF page [page] of [id] for the document page (the section is open). */
    fun renderForApp(id: String, page: Int, k: Int, maxPx: Int): Bitmap? =
        runCatching { store.readForApp(store.renderFile(id, page, k)) }.getOrNull()?.let { decodeSized(it, maxPx, maxPx) }

    /** Page [page] of [id] as a picture for the document page (the section is open), at most [maxPx] on the long side. */
    fun pageForApp(id: String, page: Int, maxPx: Int): Bitmap? = runCatching {
        val bytes = store.openForApp(id, page).use { it.readBytes() }
        try { decodeSmall(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)), maxPx) } finally { Arrays.fill(bytes, 0) }
    }.getOrNull()

    fun markUsed(id: String) { index.touch(id) }
    fun markOpened(id: String) { index.edit(id) { it.copy(opened = System.currentTimeMillis()) } }

    /** True when there are passwords but the key that can read them is gone (screen lock removed, restored phone). */
    fun secretsLost(): Boolean = index.all().any { it.kind == VaultIndex.Kind.SECRET } &&
        (lostMarker.exists() || !keystore.hasKey())

    /** The documents' key: there, gone for good (Restore a backup / Start empty), or not to be had right now (Retry). */
    fun keyState(): VaultStore.KeyState = store.keyState()

    private val lostMarker get() = File(dir, "secrets/lost")
    private fun markLost() { runCatching { lostMarker.apply { parentFile?.mkdirs() }.createNewFile(); own(lostMarker) } }
    private fun secretFile(id: String) = File(dir, "secrets/$id.bin")

    // ---- changing ------------------------------------------------------------------------

    fun rename(id: String, label: String) { if (index.rename(id, label)) changed() }
    fun setUsername(id: String, username: String) { if (index.setUsername(id, username)) changed() }
    fun move(id: String, delta: Int) { if (index.move(id, delta)) changed() }
    fun setCategory(id: String, c: VaultCategory) { if (index.edit(id) { it.copy(category = c.code) }) changed() }
    fun setPinned(id: String, on: Boolean) { if (index.edit(id) { it.copy(pinned = on) }) changed() }
    fun setAskPaste(id: String, on: Boolean) { if (index.edit(id) { it.copy(askPaste = on) }) changed() }
    fun setDetails(id: String, d: List<VaultIndex.Detail>) {
        val clean = d.map { VaultIndex.Detail(VaultIndex.clean(it.label), VaultIndex.clean(it.value)) }
            .filter { it.value.isNotEmpty() }.take(VaultIndex.MAX_DETAILS)
        if (index.edit(id) { it.copy(details = clean) }) changed()
    }

    fun remove(id: String) {
        val item = index.get(id) ?: return
        // the files first: a process killed in between leaves an entry without its file (removed again with one tap),
        // never a file without an entry that a later index recovery would list again (REVIEW-2 minor 2)
        store.deleteFiles(id)
        index.remove(id)
        // the last of the unreadable passwords went: the lost key and its marker go too, so the next password gets a
        // new key (QA-device-4: the marker stayed for ever, every new password was "can't be read" at once)
        if (item.kind == VaultIndex.Kind.SECRET &&
            lostKeyGoes(index.all().any { it.kind == VaultIndex.Kind.SECRET }, lostMarker.exists())) forgetLostKey()
        changed()
    }

    private fun forgetLostKey() { lostMarker.delete(); keystore.forget() }

    /** Deletes every password and the key (a new one is made with the next password). */
    fun removeAllSecrets() {
        index.all().filter { it.kind == VaultIndex.Kind.SECRET }.forEach { store.deleteFiles(it.id) }   // files first, as in remove
        index.removeKind(VaultIndex.Kind.SECRET).forEach { store.deleteFiles(it) }
        lostMarker.delete()
        // a broken index set aside earlier still names the passwords and their usernames (REVIEW-2 minor 3)
        File(dir, "index.txt.broken").delete(); File(dir, "index.bin.broken").delete()
        keystore.forget()
        changed()
    }

    /** "Start empty" or a restore after the documents' key was lost: the unreadable vault is moved aside, never deleted. */
    fun setAsideUnreadable(): File = store.setAside().also { changed() }

    /** Unreadable copies set aside earlier ("Delete the old unreadable copy" in Safety and backup). */
    fun setAsideCopies(): List<File> = store.setAsideCopies()

    /** Deletes a set-aside copy for good, after the user's separate, typed confirmation. */
    fun deleteSetAside(f: File): Boolean = store.deleteSetAside(f).also { changed() }

    // ---- backup and restore --------------------------------------------------------------

    /** Writes the backup into [uri] (from the system's save dialog). Needs a fresh unlock when there are passwords. */
    fun backup(uri: Uri, passphrase: CharArray, progress: (Long, Long) -> Unit): VaultBackup.Written {
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val src = store.backupSource { item -> (revealSecret(item.id) as? VaultCrypto.Result.Ok)?.value }
        val written = (app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("open")).use {
            VaultBackup.write(java.io.BufferedOutputStream(it, 64 * 1024), passphrase, src, date, progress = progress)
        }
        prefs().edit().putLong(LAST_BACKUP, System.currentTimeMillis()).putInt(BACKED_UP_COUNT, items().size).apply()
        return written
    }

    /** The dry pass over the backup at [uri]: nothing is written. */
    fun restoreCheck(uri: Uri, passphrase: CharArray, progress: (Long, Long) -> Unit): Pair<VaultBackup.Preview, javax.crypto.SecretKey> {
        val existing = items()
        val hashes = SecretHashes()
        return VaultBackup.check({ app.contentResolver.openInputStream(uri) ?: throw IOException("open") }, passphrase, { item, m ->
            if (item.kind != VaultIndex.Kind.SECRET) VaultBackup.isDuplicateDoc(item, m, existing)
            else VaultBackup.isDuplicateSecret(item, m, existing, hashes::of)
        }, progress)
    }

    /** The SHA-256 of the passwords here, read once each; null for one that can't be read now (no fresh unlock). */
    private inner class SecretHashes {
        private val known = HashMap<String, String?>()
        fun of(id: String): String? = known.getOrPut(id) {
            (revealSecret(id) as? VaultCrypto.Result.Ok)?.value?.let { v ->
                val b = VaultCrypto.utf8(v); Arrays.fill(v, '\u0000')
                VaultStore.hex(java.security.MessageDigest.getInstance("SHA-256").digest(b)).also { Arrays.fill(b, 0) }
            }
        }
    }

    /** Adds what [preview] lists as new (after [restoreCheck]). Passwords need a fresh unlock. */
    fun restore(uri: Uri, key: javax.crypto.SecretKey, preview0: VaultBackup.Preview, progress: (Long, Long) -> Unit): Int {
        // the dry pass could compare passwords only if they could be read then; now, after the restore's own unlock,
        // a password that is already here (same name, username and value) is skipped too (QA-device-3: restoring a
        // backup into the same Vault doubled every password)
        val existing = items()
        val hashes = SecretHashes()
        val preview = VaultBackup.withoutDuplicates(preview0) { VaultBackup.isDuplicateSecret(it, preview0.manifest, existing, hashes::of) }
        if (preview.newItems.isEmpty()) return 0
        storageFull(preview.bytes)?.let { throw IOException(it) }
        val sink = store.restoreSink { newId, value ->
            try {
                when (val r = crypto.encrypt(newId, value)) {
                    is VaultCrypto.Result.Ok -> try {
                        secretFile(newId).apply { parentFile?.mkdirs(); writeBytes(r.value); own(this) }; true
                    } catch (e: IOException) { false } finally { Arrays.fill(r.value, 0) }
                    else -> false
                }
            } finally { Arrays.fill(value, '\u0000') }
        }
        val n = VaultBackup.restore({ app.contentResolver.openInputStream(uri) ?: throw IOException("open") }, key, preview, sink, progress)
        // thumbnails come with the backup; pictures restored without one get theirs now
        changed()
        return n
    }

    private fun prefs() = app.getSharedPreferences("vault", Context.MODE_PRIVATE)
    fun lastBackup() = prefs().getLong(LAST_BACKUP, 0L)
    fun countAtLastBackup() = prefs().getInt(BACKED_UP_COUNT, 0)
    fun reminderHiddenUntil() = prefs().getLong(REMINDER_LATER, 0L)
    fun hideReminder(days: Int = 14) = prefs().edit().putLong(REMINDER_LATER, System.currentTimeMillis() + days * 86_400_000L).apply()

    /** After a restore (VaultBackup), so every screen re-reads. */
    fun notifyChanged() = changed()

    private fun own(f: File): File {
        var x: File? = f
        while (x != null && x != dir.parentFile) { if (x.exists()) VaultIndex.ownerOnly(x); x = x.parentFile }
        return f
    }

    // ---- pictures ------------------------------------------------------------------------

    /**
     * The picture of [id] as [mime] (PNG or JPEG), in memory, for a box that takes pictures but not this kind; at most
     * [CONVERT_PX] on the long side. Null if it can't be decoded or the paste gate is closed. Off the main thread.
     */
    fun converted(id: String, mime: String, consume: Boolean = true): ByteArray? {
        val bytes = runCatching { store.openForPaste(id, 0, VaultStore.CONVERTED, consume).use { it.readBytes() } }.getOrNull() ?: return null
        val bitmap = try { decodeSmall(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)), CONVERT_PX) } catch (t: Throwable) { null }
            finally { Arrays.fill(bytes, 0) } ?: return null
        return try {
            ByteArrayOutputStream().also { bitmap.compress(if (mime == "image/png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    // last in the constructor: the vault thread may start on this at once, and every field above must be set by then
    init {
        worker.execute {
            // every vault file is the app's own (0600, folders 0700), once per install (REVIEW-2 N-B1)
            val done = File(app.noBackupFilesDir, "vault-owner-only-1")
            if (!done.exists()) {
                index.available()
                if (runCatching { dir.walkTopDown().forEach { VaultIndex.ownerOnly(it) } }.isSuccess) runCatching { done.createNewFile() }
            }
            migrateNow()
            runCatching { store.cleanLeftovers() }
        }
    }

    companion object {
        const val THUMB_PX = 384
        const val PAGE_PX = 1600
        private const val UNREADABLE = "The vault can't be read right now. Try again in a moment."
        const val CONVERT_PX = 4096

        /** After a password was removed: the lost key (marked) goes once no password is left. Pure. */
        fun lostKeyGoes(passwordsLeft: Boolean, lostMarked: Boolean): Boolean = !passwordsLeft && lostMarked
        const val AUTHORITY = "com.aniket.voicebubble.vault"
        private const val LAST_BACKUP = "last_backup"
        private const val BACKED_UP_COUNT = "backed_up_count"
        private const val REMINDER_LATER = "reminder_later"

        /**
         * The name of a text saved without one (QA-device-3). A text that asks before pasting never takes its name from
         * its own words: the name shows in the keyboard without an unlock, so a shared bank SMS would show its OTP.
         * Otherwise its first line, cut at a word and marked with an ellipsis when it is longer than [TEXT_LABEL] (the
         * old cut at 40 characters stopped mid-word with nothing to show it was cut).
         */
        fun textLabel(label: String, text: String, askPaste: Boolean): String {
            label.trim().takeIf { it.isNotEmpty() }?.let { return it }
            if (askPaste) return "Text"
            val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return "Text"
            if (line.length <= TEXT_LABEL) return line
            val cut = line.substring(0, TEXT_LABEL)
            val word = cut.lastIndexOf(' ').takeIf { it >= TEXT_LABEL / 2 } ?: cut.length
            return cut.substring(0, word).trimEnd(' ', ',', '.', ';', ':', '-') + "…"
        }
        const val TEXT_LABEL = 40

        @Volatile private var instance: Vault? = null
        /** Off-device layout tests only (Robolectric has no AndroidKeyStore): a software file key. */
        @Volatile var keysForTests: VaultKeys? = null
        /** Off-device tests: forget the instance (a fresh vault per test). */
        fun resetForTests() { instance = null; VaultSession.resetForTests() }
        fun get(c: Context): Vault = instance ?: synchronized(this) { instance ?: Vault(c).also { instance = it } }

        /** One quiet thread for copying, thumbnails and conversions (the keyboard's vault work runs here too). */
        val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "MynaVault").apply { isDaemon = true } }

        /** Back up and restore: the slow key derivation (600,000 rounds) and whole-vault passes run here, never on
         *  [worker], which the keyboard needs (REVIEW-4 minor 1). */
        val backupWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "MynaVaultBackup").apply { isDaemon = true } }

        /** The opaque URI an app gets for item [id] (no name in it): content://…vault/f/<id>, a page …/p/<id>/<n>,
         *  a converted picture …/o/<id>.<ext>. */
        fun uri(id: String): Uri = Uri.parse("content://$AUTHORITY/f/$id")
        fun pageUri(id: String, page: Int): Uri = if (page == 0) uri(id) else Uri.parse("content://$AUTHORITY/p/$id/$page")
        fun outUri(id: String, mime: String): Uri = Uri.parse("content://$AUTHORITY/o/$id.${VaultInsert.extension(mime)}")

        fun guessMime(name: String?): String = when (name?.substringAfterLast('.', "")?.lowercase()) {
            "pdf" -> "application/pdf"; "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"
            "heic" -> "image/heic"; "txt" -> "text/plain"; "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            else -> "application/octet-stream"
        }

        /** Decodes [src] so its long side is at most [maxPx] (never a full-size bitmap: a big photo would not fit in memory). */
        fun decodeSmall(src: ImageDecoder.Source, maxPx: Int): Bitmap? = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val w = info.size.width; val h = info.size.height
            val long = maxOf(w, h)
            if (long > maxPx) decoder.setTargetSize((w * maxPx.toLong() / long).toInt().coerceAtLeast(1), (h * maxPx.toLong() / long).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

        /** [bytes] (a JPEG) decoded no bigger than needed to cover [w] x [h]. */
        fun decodeSized(bytes: ByteArray, w: Int, h: Int): Bitmap? = try {
            val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, b)
            var s = 1
            while (b.outWidth / (s * 2) >= w && b.outHeight / (s * 2) >= h) s *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
        } catch (t: Throwable) { null }

        fun jpeg(b: Bitmap): ByteArray = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray().also { b.recycle() }

        private fun scale(b: Bitmap, maxPx: Int): Bitmap {
            val long = maxOf(b.width, b.height)
            if (long <= maxPx) return b
            return Bitmap.createScaledBitmap(b, (b.width * maxPx / long).coerceAtLeast(1), (b.height * maxPx / long).coerceAtLeast(1), true).also { if (it !== b) b.recycle() }
        }

        /**
         * Up to [max] pages of a PDF as JPEGs, white behind, at most [px] on the long side (so at most px x px pixels a
         * page), ONE page at a time: each is drawn, compressed, its bitmap freed, and handed to [onPage] before the next
         * is drawn (REVIEW-4 minor 14). Never on the main thread (returns 0 there). Catches everything a broken or hostile
         * PDF can throw, out-of-memory included: what was handed over stays, the rest shows the file's icon. Returns how
         * many pages [onPage] took. Closes [pfd].
         */
        fun pdfJpegs(pfd: ParcelFileDescriptor, px: Int, max: Int, onPage: (Int, ByteArray) -> Unit): Int {
            if (Looper.myLooper() == Looper.getMainLooper()) { runCatching { pfd.close() }; return 0 }
            var done = 0
            try {
                pfd.use {
                    PdfRenderer(it).use { r ->
                        for (i in 0 until minOf(r.pageCount, max)) {
                            val bytes = r.openPage(i).use { page ->
                                val w = page.width; val h = page.height
                                if (w <= 0 || h <= 0) return done
                                val scale = px.toFloat() / maxOf(w, h)
                                val bmp = Bitmap.createBitmap((w * scale).toInt().coerceIn(1, px), (h * scale).toInt().coerceIn(1, px), Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                jpeg(bmp)                               // recycles it
                            }
                            onPage(i, bytes)
                            done++
                        }
                    }
                }
            } catch (t: Throwable) { /* hostile, broken or too big: stop here */ }
            return done
        }

        /** The first page as a JPEG at most [px] on the long side, or null. */
        fun pdfFirst(pfd: ParcelFileDescriptor, px: Int): ByteArray? { var b: ByteArray? = null; pdfJpegs(pfd, px, 1) { _, j -> b = j }; return b }
    }
}
