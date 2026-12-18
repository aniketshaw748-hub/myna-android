// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey

/**
 * The vault on disk, sealed (pure JVM: VaultStoreTest). [Vault] wraps it with the Android parts (pickers, pictures,
 * PDF pages). Under `noBackupFilesDir/vault/`:
 *
 *     dek.bin                the file key, wrapped by the Keystore (VaultFileKey)
 *     index.bin (+ .bak)     the index (names, categories, details), sealed with the file key (VaultStream, "index")
 *     data/<id>/p<n>         page n of a document or the content of a text, sealed ("<id>/p<n>")
 *     data/<id>/t            its thumbnail (JPEG), sealed ("<id>/t")
 *     data/<id>/r<n>.<k>     picture k of PDF page n, rendered when it was added, sealed ("<id>/r<n>.<k>")
 *     secrets/<id>.bin       a password, under its own auth-bound key (VaultCrypto, unchanged)
 *
 * Before 2.6.0 the files were plain (`index.txt`, `files/<id>`, `thumbs/<id>.jpg`, `out/`): [migrate] seals them once,
 * crash-safe and resumable (write new, verify by decrypting, record it in the index, then delete the old).
 *
 * The paste gate ([openForPaste]): an item with "Ask before pasting" is decrypted for the keyboard or for another app
 * only through a [release]: one open of one target of that one item (a page, its converted picture, a detail), within
 * [RELEASE_MS], made while an unlock for the vault is fresh ([unlockedRecently], VaultAuth) or the app's section is
 * open ([sessionOpen]). An unlock, or the open section, never opens anything by itself, so an app that was granted a
 * file earlier can't read it again on the strength of an unlock made for something else (REVIEW-4 M6). It is checked
 * here, at the decrypt call, not only in the UI. The app's own reads ([openForApp]) need the section to be open.
 * Items without the gate paste as before.
 */
class VaultStore(
    val dir: File,
    private val keys: VaultKeys,
    private val unlockedRecently: () -> Boolean,
    private val sessionOpen: () -> Boolean,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private val indexFile = File(dir, "index.bin")
    // an older version's plain index still waiting for [migrate] is never "lost": the sealed index stays unavailable
    // (not rebuilt from the files, which would drop every name) until the migration has sealed it
    val index = VaultIndex(indexFile, IndexCodec()) {
        if (File(dir, "index.txt").exists() || File(dir, "index.txt.bak").exists()) throw VaultIndex.Unavailable()
        // no sealed index yet at all: a new vault (its first document's pages are written before the index lists
        // it, so they must not come back as "Recovered"); recovery is for an index that exists and broke
        if (!indexFile.exists() && !File(dir, "index.bin.bak").exists()) emptyList() else scanSealed()
    }

    /** An item is behind "Ask before pasting" and nobody unlocked for it. */
    class Gated : Exception()

    private inner class IndexCodec : VaultIndex.Codec {
        override fun seal(plain: ByteArray) = VaultStream.seal(key(), INDEX_CTX, plain)
        override fun open(stored: ByteArray): ByteArray {
            val k = try { key() } catch (e: VaultCrypto.KeyGone) { throw VaultIndex.Unavailable() }
            return VaultStream.open(k, INDEX_CTX, stored)
        }
    }

    fun key(): SecretKey = keys.fileKey(create = !hasSealed())

    /** Something sealed is on disk (a .part or an empty folder does not count: those are a first write under way). */
    private fun hasSealed() = indexFile.exists() || File(dir, "index.bin.bak").exists() ||
        File(dir, "data").listFiles()?.any { d -> d.listFiles()?.any { !it.name.endsWith(".part") } == true } == true

    /** Whether the key that opens the sealed files can be had: [OK], [GONE] for good, or [UNAVAILABLE] right now. */
    enum class KeyState { OK, GONE, UNAVAILABLE }

    /**
     * [KeyState.GONE] only on definite evidence (VaultKeys: no such Keystore key, permanently invalidated, a failed
     * authentication tag, no dek.bin where sealed files are); any other failure is [KeyState.UNAVAILABLE] ("try again").
     * Nothing is cached, so the next call asks again.
     */
    fun keyState(): KeyState = if (!hasSealed()) KeyState.OK else try {
        keys.fileKey(create = false); KeyState.OK
    } catch (e: VaultCrypto.KeyGone) { KeyState.GONE } catch (e: Exception) { KeyState.UNAVAILABLE }

    /** Sealed files exist but the key that opens them is gone for good. */
    fun keyLost(): Boolean = keyState() == KeyState.GONE

    fun pageFile(id: String, page: Int) = File(dir, "data/$id/p$page")
    fun thumbFile(id: String) = File(dir, "data/$id/t")
    fun renderFile(id: String, page: Int, k: Int) = File(dir, "data/$id/r$page.$k")
    fun legacyFile(id: String) = File(dir, "files/$id")
    private fun ctx(f: File) = f.parentFile!!.name + "/" + f.name

    // ---- writing -------------------------------------------------------------------------

    class Sealed(val size: Long, val hash: String)

    /** Seals [input] into [dest] (whole or not at all: a .part renamed when complete). Returns its size and SHA-256. */
    fun sealTo(dest: File, input: InputStream, cap: Long = Long.MAX_VALUE): Sealed {
        val key = key()                          // before anything is written: the first seal of a new vault makes the key
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        val md = MessageDigest.getInstance("SHA-256")
        try {
            val size = FileOutputStream(part).use { out ->
                val n = VaultStream.encrypt(key, ctx(dest), Capped(DigestInputStream(input, md), cap), out)
                out.fd.sync()
                n
            }
            ownerOnly(part)
            if (!part.renameTo(dest)) { dest.delete(); if (!part.renameTo(dest)) throw IOException("rename") }
            ownAll(dest)
            return Sealed(size, hex(md.digest()))
        } catch (e: Exception) {
            part.delete()
            throw e
        }
    }

    fun sealBytes(dest: File, bytes: ByteArray) = sealTo(dest, bytes.inputStream())

    /** Thrown by [sealTo] when the input is longer than its cap. */
    class TooBig : IOException()

    private class Capped(private val inp: InputStream, private val cap: Long) : InputStream() {
        private var n = 0L
        override fun read(): Int = inp.read().also { if (it >= 0 && ++n > cap) throw TooBig() }
        override fun read(b: ByteArray, off: Int, len: Int): Int = inp.read(b, off, len).also { if (it > 0) { n += it; if (n > cap) throw TooBig() } }
    }

    // ---- reading -------------------------------------------------------------------------

    /**
     * Within the unlock window (or while the section is open), lets ONE open of [target] of [id] through the gate within
     * [RELEASE_MS]: "p<n>" page n, [CONVERTED] its picture converted for a box, "d<n>" detail n. The paste or share the
     * user unlocked for uses it; nothing else can. False (nothing released) outside the window.
     */
    fun release(id: String, target: String = page(0)): Boolean {
        if (!unlockedRecently() && !sessionOpen()) return false
        releases["$id/$target"] = now() + RELEASE_MS
        return true
    }

    /** Uses up the release of [target] of [id]; true when there was one, still in time. */
    private fun take(id: String, target: String, consume: Boolean = true): Boolean =
        ((if (consume) releases.remove("$id/$target") else releases["$id/$target"]) ?: 0L) > now()

    /** The vault locked: every release not used yet goes. */
    fun dropReleases() = releases.clear()

    private val releases = ConcurrentHashMap<String, Long>()

    /** True when [item] pastes without an unlock (no "Ask before pasting"). */
    fun mayPaste(item: VaultIndex.Item): Boolean = !item.askPaste

    /** Page [page] of [id] (or [target], CONVERTED) for the keyboard or another app: the paste gate first. Throws
     *  [Gated], [Tampered]. */
    fun openForPaste(id: String, page: Int = 0, target: String = Companion.page(page), consume: Boolean = true): InputStream {
        val item = index.get(id) ?: throw java.io.FileNotFoundException()
        if (item.askPaste && !take(id, target, consume)) throw Gated()
        return openPage(item, page)
    }

    /** Detail [n] of [id] for the keyboard: behind the same gate, at the data layer (the keyboard's list of a gated
     *  item carries no detail values). Null when gated and not released, or not there. */
    fun detailForPaste(id: String, n: Int): String? {
        val item = index.get(id) ?: return null
        if (item.askPaste && !take(id, detail(n))) return null
        return item.details.getOrNull(n)?.value
    }

    /** The thumbnail for the keyboard's list. A gated item never has one there, unlocked or not (REVIEW-4 M4): the
     *  keyboard shows its kind's icon and its name only. Null when there is none. */
    fun thumbForKeyboard(id: String): ByteArray? {
        val item = index.get(id) ?: return null
        if (item.askPaste) return null
        return readSealed(thumbFile(id))
    }

    /**
     * The keyboard's copy of [items]: a gated item carries no detail values (only their labels and, for an Aadhaar
     * number, the masked XXXX XXXX 1234), so nothing of it is in the keyboard's memory before a paste released for it
     * reads the value through [detailForPaste] (REVIEW-4 minor 2: the gate at the data layer, not only in the UI).
     */
    fun forKeyboard(items: List<VaultIndex.Item>): List<VaultIndex.Item> = items.map { i ->
        if (!i.askPaste || i.details.isEmpty()) i else i.copy(details = i.details.map { d ->
            VaultIndex.Detail(d.label, "", VaultCategory.maskAadhaar(d.value)?.takeIf { VaultCategory.isAadhaar(d.label, d.value, i.label) })
        })
    }

    /** For the app's own screens, while the Vault section is open. */
    fun openForApp(id: String, page: Int = 0): InputStream {
        if (!sessionOpen()) throw Gated()
        val item = index.get(id) ?: throw java.io.FileNotFoundException()
        return openPage(item, page)
    }

    fun readForApp(f: File): ByteArray? { if (!sessionOpen()) throw Gated(); return readSealed(f) }

    private fun openPage(item: VaultIndex.Item, page: Int): InputStream {
        if (item.enc == 0) {                     // not migrated yet (it happens on the vault's thread at start)
            if (page != 0) throw java.io.FileNotFoundException()
            return legacyFile(item.id).inputStream()
        }
        val f = pageFile(item.id, page)
        return VaultStream.Decryptor(key(), ctx(f), f.inputStream())
    }

    /** Internal: a sealed file this code itself just wrote (adding a page, making its thumbnail). Never for the
     *  keyboard or another app: those go through [openForPaste]. */
    internal fun openSealed(f: File): InputStream = VaultStream.Decryptor(key(), ctx(f), f.inputStream())
    internal fun readRender(id: String, page: Int, k: Int) = readSealed(renderFile(id, page, k))

    /** A whole small sealed file (thumbnail, rendered page) into memory; null when missing or not readable. */
    private fun readSealed(f: File): ByteArray? = runCatching {
        if (!f.isFile) return null
        VaultStream.Decryptor(key(), ctx(f), f.inputStream()).use { it.readBytes() }
    }.getOrNull()

    // ---- deleting ------------------------------------------------------------------------

    fun deleteFiles(id: String) {
        File(dir, "data/$id").let { d -> d.listFiles()?.forEach { wipe(it) }; d.delete() }
        listOf(legacyFile(id), File(dir, "thumbs/$id.jpg"), File(dir, "secrets/$id.bin")).forEach { wipe(it) }
        File(dir, "out").listFiles { f -> f.name.startsWith("$id.") }?.forEach { wipe(it) }
    }

    /**
     * After the key was lost ("Restore a backup" or "Start empty"): NOTHING is deleted. The unreadable vault (sealed
     * files, the index and its copies, a restore's staging, the wrapped key and the name of its Keystore key) is moved
     * intact into `<noBackupFilesDir>/vault-unreadable-YYYYMMDD-HHMM/`, and a fresh, empty vault starts here under a new
     * key. Passwords stay where they are (their own key): their names were in the unreadable index, so the ones on
     * disk are listed again as "Recovered password". The copy aside goes only through [deleteSetAside], which the user
     * confirms separately. Returns the folder.
     */
    @Synchronized fun setAside(at: Long = now()): File {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date(at))
        val root = dir.parentFile ?: throw IOException("no parent")
        var into = File(root, SET_ASIDE + stamp)
        var n = 2
        while (into.exists()) into = File(root, SET_ASIDE + stamp + "-" + n++)
        if (!into.mkdirs()) throw IOException("mkdir")
        ownerOnly(into)
        for (name in listOf("data", "index.bin", "index.bin.bak", "index.bin.broken", "index.bin.tmp", "restore-tmp")) {
            val f = File(dir, name)
            if (f.exists() && !f.renameTo(File(into, name))) throw IOException("move $name")
        }
        keys.setAside(into)
        index.forget()
        val passwords = VaultIndex.scan(dir).filter { it.kind == VaultIndex.Kind.SECRET }
        if (passwords.isNotEmpty()) runCatching { index.putAll(passwords) }
        return into
    }

    /** The unreadable copies set aside by [setAside], oldest first. */
    fun setAsideCopies(): List<File> = dir.parentFile?.listFiles { f -> f.isDirectory && f.name.startsWith(SET_ASIDE) }
        ?.sortedBy { it.name } ?: emptyList()

    /** The user confirmed deleting the set-aside copy [f] (and the Keystore key that wrapped its key) for good. */
    @Synchronized fun deleteSetAside(f: File): Boolean {
        if (!f.name.startsWith(SET_ASIDE) || f.parentFile != dir.parentFile) return false
        keys.dropSetAside(f)
        return f.deleteRecursively()
    }

    /**
     * At start (REVIEW-4 minor 10): what a killed restore left. Its staging folder (sealed, never in the index) goes,
     * and so do password files that a cleanly read index does not list and that are older than [ORPHAN_MS] (a restore
     * or an "Add a password" killed between writing the file and the index; younger ones may be a save under way).
     * Without this, a later index recovery would bring them back as "Recovered password".
     */
    fun cleanLeftovers() {
        VaultBackup.stagingDir(dir).let { if (it.exists()) wipeTree(it) }
        if (!indexFile.exists() || !index.available()) return
        val known = index.all().mapTo(HashSet()) { it.id }
        val before = now() - ORPHAN_MS
        File(dir, "secrets").listFiles()?.forEach { f ->
            val id = f.name.removeSuffix(".bin")
            if (f.isFile && f.name.endsWith(".bin") && id.matches(VaultIndex.ID) && id !in known && f.lastModified() < before) wipe(f)
        }
    }

    // ---- migration -----------------------------------------------------------------------

    /** The Android side's part of moving an old plain file in: its thumbnail and, for a PDF, its pages as pictures. */
    interface Pictures {
        fun thumbnail(mime: String, plain: File): ByteArray?
        fun pdfPages(plain: File): List<ByteArray>
    }

    /**
     * Seals the vault of an older version: the index first (names are sensitive too), then each plain file. Every step
     * writes the new file whole, checks it by decrypting it, records it in the index, and only then deletes the old one,
     * so a crash or kill at any point leaves either the old file or a verified new one, and the next call goes on from
     * there. Returns false when it could not finish now (the index can't be read; the next start tries again).
     */
    @Synchronized fun migrate(pictures: Pictures? = null): Boolean {
        val oldIndex = File(dir, "index.txt")
        if (!indexFile.exists() && (oldIndex.exists() || File(dir, "index.txt.bak").exists() || File(dir, "files").list()?.isNotEmpty() == true)) {
            val old = VaultIndex(oldIndex) { VaultIndex.scan(dir) }
            if (!old.available()) return false
            val items = old.all().map { it.copy(category = guessCategory(it), askPaste = guessCategory(it) == VaultCategory.IDS.code) }
            val text = VaultIndex.render(items)
            val sealed = VaultStream.seal(key(), INDEX_CTX, text)
            for (f in listOf(File(dir, "index.bin.bak"), indexFile)) writeWhole(f, sealed)   // the main file last: it marks "done"
            // verify before the old index goes
            val check = runCatching { VaultStream.open(key(), INDEX_CTX, indexFile.readBytes()) }.getOrNull()
            if (check == null || !check.contentEquals(text)) { indexFile.delete(); File(dir, "index.bin.bak").delete(); return false }
        }
        if (!index.available()) return false
        if (indexFile.exists()) listOf("index.txt", "index.txt.bak", "index.txt.broken", "index.txt.tmp").forEach { wipe(File(dir, it)) }

        for (item in index.all()) {
            if (item.kind == VaultIndex.Kind.SECRET) continue
            if (item.enc == 1) { wipe(legacyFile(item.id)); continue }
            val src = legacyFile(item.id)
            val dest = pageFile(item.id, 0)
            val page = when {
                src.isFile -> {
                    val sealed = src.inputStream().use { sealTo(dest, it) }
                    val back = runCatching { VaultStream.Decryptor(key(), ctx(dest), dest.inputStream()).use { sha(it) } }.getOrNull()
                    if (back != sealed.hash || back != src.inputStream().use { sha(it) }) { dest.delete(); return false }
                    val renders = if (item.mime == "application/pdf") pictures?.let { p ->
                        runCatching { p.pdfPages(src) }.getOrDefault(emptyList())
                    } ?: emptyList() else emptyList()
                    renders.forEachIndexed { k, b -> runCatching { sealBytes(renderFile(item.id, 0, k), b) } }
                    pictures?.let { p -> runCatching { p.thumbnail(item.mime, src)?.let { sealBytes(thumbFile(item.id), it) } } }
                    VaultIndex.Page(item.mime, sealed.size, sealed.hash, renders.size)
                }
                // killed after sealing, before the index said so (and the old file is gone): take the sealed one as it is
                dest.isFile -> runCatching {
                    val s = VaultStream.Decryptor(key(), ctx(dest), dest.inputStream()).use { sizeAndSha(it) }
                    VaultIndex.Page(item.mime, s.size, s.hash)
                }.getOrNull() ?: continue
                else -> continue                       // an entry without its file (as before 2.6.0): left as it is
            }
            if (!index.edit(item.id) { it.copy(enc = 1, pages = listOf(page), size = page.size) }) return false
            wipe(src)
            wipe(File(dir, "thumbs/${item.id}.jpg"))
            File(dir, "out").listFiles { f -> f.name.startsWith("${item.id}.") }?.forEach { wipe(it) }
        }
        sweepPlainLeftovers()
        return true
    }

    /**
     * REVIEW-4 M1: once every listed document's plain file has gone (each was sealed, verified by decrypting and
     * recorded first), EVERYTHING left of the old plain layout goes, wherever a kill happened: every file under
     * `files/` (partials `.part`, files the old index never listed), `thumbs/`, `out/`, and the old plain index with
     * its `.bak` / `.broken` / `.tmp`. Runs at every start until clean (idempotent, cheap when clean); while one
     * listed plain file still waits for its sealed copy, nothing is swept.
     */
    private fun sweepPlainLeftovers() {
        if (!indexFile.exists() || !index.available()) return
        if (index.all().any { it.kind != VaultIndex.Kind.SECRET && it.enc == 0 && legacyFile(it.id).exists() }) return
        for (name in listOf("files", "thumbs", "out")) wipeTree(File(dir, name))
        listOf("index.txt", "index.txt.bak", "index.txt.broken", "index.txt.tmp").forEach { wipe(File(dir, it)) }
    }

    private fun guessCategory(i: VaultIndex.Item) = when (i.kind) {
        VaultIndex.Kind.SECRET -> ""
        else -> VaultCategory.guess(i.label).code
    }

    // ---- backup and restore (VaultBackup) -------------------------------------------------

    /** The vault as a backup sees it; only while the Vault section is open. [readSecret] decrypts a password. */
    fun backupSource(readSecret: (VaultIndex.Item) -> CharArray?) = object : VaultBackup.Source {
        override fun items() = index.all().filter { it.kind == VaultIndex.Kind.SECRET || (it.enc == 1 && it.pages.isNotEmpty()) }
        override fun blobs(item: VaultIndex.Item): List<VaultBackup.Blob> {
            val out = item.pages.mapIndexed { n, p -> VaultBackup.Blob(item.id, "p$n", p.size, p.hash) }.toMutableList()
            val extras = item.pages.flatMapIndexed { n, p -> (0 until p.renders).map { "r$n.$it" } } + "t"
            for (name in extras) {
                val f = File(dir, "data/${item.id}/$name")
                if (!f.isFile) continue
                val s = runCatching { openSealed(f).use { sizeAndSha(it) } }.getOrNull() ?: continue
                out += VaultBackup.Blob(item.id, name, s.size, s.hash)
            }
            return out
        }
        override fun open(item: VaultIndex.Item, name: String): InputStream {
            if (!sessionOpen()) throw Gated()
            return openSealed(File(dir, "data/${item.id}/$name"))
        }
        override fun secret(item: VaultIndex.Item) = readSecret(item)
    }

    /** Where a restore puts things: staged under `restore-tmp/<new id>/`, moved into `data/` and indexed in one save. */
    fun restoreSink(writeSecret: (String, CharArray) -> Boolean) = object : VaultBackup.Sink {
        private val staging = VaultBackup.stagingDir(dir)
        override fun stage(newId: String, name: String, input: InputStream) { sealTo(File(staging, "$newId/$name"), input) }
        override fun secret(newId: String, value: CharArray) = writeSecret(newId, value)
        override fun commit(items: List<VaultIndex.Item>): Boolean {
            val moved = mutableListOf<String>()
            for (it in items) {
                val from = File(staging, it.id)
                if (!from.isDirectory) continue                     // a password or a text without files
                val to = File(dir, "data/${it.id}").also { d -> d.parentFile?.mkdirs() }
                if (!from.renameTo(to)) { discard(items.map { i -> i.id }); return false }
                moved += it.id
            }
            if (!index.putAll(items)) { discard(items.map { it.id }); return false }
            staging.deleteRecursively()
            return true
        }
        override fun discard(newIds: List<String>) {
            staging.deleteRecursively()
            newIds.forEach { deleteFiles(it) }
        }
    }

    // ---- recovery ------------------------------------------------------------------------

    /**
     * Entries for the sealed documents found on disk, for when the index and its backup are both lost (each one read
     * whole: what can't be decrypted is not listed), plus the old layout's plain files and the passwords.
     */
    fun scanSealed(): List<VaultIndex.Item> {
        val out = mutableListOf<VaultIndex.Item>()
        val k = runCatching { key() }.getOrNull()
        File(dir, "data").listFiles()?.filter { it.isDirectory && it.name.matches(VaultIndex.ID) }?.forEach { d ->
            if (k == null) return@forEach
            val pages = (0 until VaultIndex.MAX_PAGES).map { File(d, "p$it") }.takeWhile { it.isFile }.mapNotNull { f ->
                runCatching {
                    val head = VaultStream.Decryptor(k, ctx(f), f.inputStream()).use { s -> ByteArray(32).let { b -> b.copyOf(maxOf(s.read(b), 0)) } }
                    val s = VaultStream.Decryptor(k, ctx(f), f.inputStream()).use { sizeAndSha(it) }
                    VaultIndex.Page(VaultInsert.sniff(head) ?: if (isUtf8(head)) "text/plain" else "application/octet-stream", s.size, s.hash)
                }.getOrNull()
            }
            if (pages.isEmpty()) return@forEach
            val kind = when {
                pages[0].mime.startsWith("image/") -> VaultIndex.Kind.IMAGE
                pages[0].mime == "text/plain" && pages.size == 1 && pages[0].size <= 64 * 1024 -> VaultIndex.Kind.TEXT
                else -> VaultIndex.Kind.FILE
            }
            out += VaultIndex.Item(d.name, kind, "Recovered " + VaultIndex.defaultLabel(kind).lowercase(), mime = pages[0].mime,
                size = pages.sumOf { it.size }, created = d.lastModified(), category = VaultCategory.OTHER.code,
                pinned = false, pages = pages, enc = 1)
        }
        val known = out.mapTo(HashSet()) { it.id }
        return out + VaultIndex.scan(dir).filter { it.id !in known }
    }

    private fun isUtf8(b: ByteArray) = runCatching {
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)); b.none { it in 0..8 }
    }.getOrDefault(false)

    companion object {
        const val INDEX_CTX = "index"
        /** The folder name prefix of an unreadable vault set aside ([setAside]), next to `vault/`. */
        const val SET_ASIDE = "vault-unreadable-"
        /** How old an unlisted password file must be before [cleanLeftovers] counts it as left by a killed process. */
        const val ORPHAN_MS = 10 * 60_000L
        /** How long a release lets an app read a pasted or shared item behind "Ask before pasting". */
        const val RELEASE_MS = 60_000L
        const val CONVERTED = "o"
        fun page(n: Int) = "p$n"
        fun detail(n: Int) = "d$n"

        fun sha(input: InputStream): String = sizeAndSha(input).hash

        fun sizeAndSha(input: InputStream): Sealed {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            var n = 0L
            while (true) { val r = input.read(buf); if (r < 0) break; md.update(buf, 0, r); n += r }
            return Sealed(n, hex(md.digest()))
        }

        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

        fun ownerOnly(f: File) = VaultIndex.ownerOnly(f)

        private fun ownAll(f: File) { var x: File? = f; repeat(3) { x?.let { ownerOnly(it) }; x = x?.parentFile } }

        fun writeWhole(dest: File, bytes: ByteArray) {
            val tmp = File(dest.path + ".tmp")
            dest.parentFile?.mkdirs()
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            ownerOnly(tmp)
            if (!tmp.renameTo(dest)) { dest.delete(); if (!tmp.renameTo(dest)) throw IOException("rename") }
        }

        /** Best effort: overwrite small files before deleting (flash may keep old blocks; FBE protects those). */
        fun wipe(f: File) {
            if (!f.exists()) return
            if (f.isFile && f.length() in 1..64 * 1024) runCatching { FileOutputStream(f).use { it.write(ByteArray(f.length().toInt())) } }
            f.delete()
        }

        /** Every file under [d] wiped ([wipe]), then the folders themselves. */
        fun wipeTree(d: File) {
            if (!d.exists()) return
            d.walkBottomUp().forEach { if (it.isFile) wipe(it) else it.delete() }
        }

        fun readAll(input: InputStream): ByteArray = input.use { s -> ByteArrayOutputStream().also { s.copyTo(it) }.toByteArray() }
    }
}
