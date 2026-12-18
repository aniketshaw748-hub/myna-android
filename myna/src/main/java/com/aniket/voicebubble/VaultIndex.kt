// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID

/**
 * The vault's list of pinned things: metadata only (no file bytes, no secret values). Pure Kotlin on plain files, so
 * it is tested on the JVM (VaultIndexTest). [Vault] puts it under `noBackupFilesDir/vault/`, which Android never backs
 * up or moves to a new phone.
 *
 * What is stored in the clear here, by design: a secret's label and username (the list shows them before unlocking;
 * the add form says so). Never a secret's value: that is a separate encrypted blob (VaultCrypto).
 */
class VaultIndex(private val file: File, private val codec: Codec = Codec.PLAIN,
                 private val recover: () -> List<Item> = { emptyList() }) {

    /**
     * How the index's bytes are kept on disk. [PLAIN] for the old `index.txt` (and the tests); the vault seals it with
     * the file key (VaultStore: `index.bin`, VaultStream). [open] throws [Unavailable] when the key can't be had right
     * now or is gone (never "empty"), and VaultStream.Tampered for a file that is not what was sealed (broken).
     */
    interface Codec {
        fun seal(plain: ByteArray): ByteArray
        fun open(stored: ByteArray): ByteArray
        companion object {
            val PLAIN = object : Codec {
                override fun seal(plain: ByteArray) = plain
                override fun open(stored: ByteArray) = stored
            }
        }
    }

    /** The last index that was written whole: read when [file] is broken, so a bad write never loses the pins. */
    private val backup = File(file.path + ".bak")

    enum class Kind(val code: String) {
        IMAGE("img"), FILE("doc"), SECRET("sec"), TEXT("txt");
        companion object { fun of(code: String) = entries.firstOrNull { it.code == code } }
    }

    data class Item(
        val id: String,
        val kind: Kind,
        val label: String,
        val username: String = "",   // secrets only, optional
        val mime: String = "",       // images and files (sniffed when pinned); text/plain for text
        val size: Long = 0,          // bytes of the stored file (images, files, text)
        val created: Long = 0,
        val lastUsed: Long = 0,
        val order: Int = 0,          // pin order: smaller first
        // since 2.6.0, the app's Vault section (VaultTab):
        val category: String = "",   // VaultCategory code; "" before it was asked (old pins: guessed on migration)
        val pinned: Boolean = true,  // shown in the keyboard's Vault page (old pins all were)
        val pages: List<Page> = emptyList(), // the stored pages, data/<id>/p<n> (empty: a legacy plain file, enc 0)
        val details: List<Detail> = emptyList(), // up to 4 typed label + value pairs, copied on tap
        val opened: Long = 0,        // last opened in the app
        val askPaste: Boolean = false, // the keyboard asks for the fingerprint / PIN before pasting it (VaultStore.gate)
        val enc: Int = 0,            // 0: legacy plain files/<id>; 1: sealed pages (VaultStream)
    ) {
        val pageCount get() = if (enc == 0) 1 else pages.size
        fun mimeOf(page: Int) = pages.getOrNull(page)?.mime ?: mime
    }

    /** One stored page: its type, its plaintext size and SHA-256 (hex, for duplicates), and how many rendered pictures
     *  a PDF page has (data/<id>/r<page>.<n>). */
    data class Page(val mime: String, val size: Long, val hash: String, val renders: Int = 0)

    /** A typed detail. [masked]: never stored; set only on the keyboard's copy of a gated item, whose [value] is then
     *  empty (VaultStore.forKeyboard): the masked form (XXXX XXXX 1234) is all the keyboard holds of it. */
    data class Detail(val label: String, val value: String, val masked: String? = null)

    /**
     * The list as last read cleanly from disk (or as changed since). Null until a clean read: a read that could not
     * see the folder or the files (a permission or I/O error, as opposed to a brand-new vault) is never cached, so it
     * is never mistaken for an empty vault and never written over the real index.
     */
    private var items: MutableList<Item>? = null

    /** The vault's files exist but can't be read right now: show nothing, change nothing, try again on the next call. */
    class Unavailable : Exception()

    /** Drops the list held in memory: the next call reads the files again (the vault was set aside under it). */
    @Synchronized fun forget() { items = null }

    /** False while the index can't be read (see [Unavailable]); the list then looks empty and every change is refused. */
    @Synchronized fun available(): Boolean = loadedOrNull() != null

    @Synchronized fun all(): List<Item> = (loadedOrNull() ?: emptyList<Item>()).sortedWith(compareBy<Item> { it.order }.thenByDescending { it.created })

    @Synchronized fun get(id: String): Item? = loadedOrNull()?.firstOrNull { it.id == id }

    @Synchronized fun totalSize(): Long = loadedOrNull()?.sumOf { it.size } ?: 0

    /** A new item at the top of its list. Returns the stored item (with its id and order); null while [available] is false. */
    @Synchronized fun add(kind: Kind, label: String, username: String = "", mime: String = "", size: Long = 0,
                          now: Long = System.currentTimeMillis(), id: String = newId()): Item? {
        val list = loadedOrNull() ?: return null
        val top = (list.minOfOrNull { it.order } ?: 1) - 1
        val item = Item(id, kind, clean(label).ifEmpty { defaultLabel(kind) }, clean(username), mime, size, now, 0, top)
        list.add(item)
        save()
        return item
    }

    /**
     * Adds whole items (a document with its pages, a restore) at the top, in one save; their ids and fields are kept,
     * the label is cleaned. False (nothing added) while [available] is false or an id is already there.
     */
    @Synchronized fun putAll(new: List<Item>): Boolean {
        val list = loadedOrNull() ?: return false
        if (new.any { n -> list.any { it.id == n.id } }) return false
        var top = (list.minOfOrNull { it.order } ?: 1) - 1
        for (n in new.asReversed()) list.add(n.copy(label = clean(n.label).ifEmpty { defaultLabel(n.kind) }, order = top--))
        if (!save()) { new.forEach { n -> list.removeAll { it.id == n.id } }; return false }
        return true
    }

    /** Changes item [id] with [change] (any field but the id) and saves. */
    @Synchronized fun edit(id: String, change: (Item) -> Item): Boolean = update(id) { change(it).copy(id = id) }

    @Synchronized fun rename(id: String, label: String): Boolean = update(id) { it.copy(label = clean(label).ifEmpty { it.label }) }

    @Synchronized fun setUsername(id: String, username: String): Boolean = update(id) { it.copy(username = clean(username)) }

    @Synchronized fun touch(id: String, now: Long = System.currentTimeMillis()): Boolean = update(id) { it.copy(lastUsed = now) }

    @Synchronized fun remove(id: String): Item? {
        val list = loadedOrNull() ?: return null
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return null
        val gone = list.removeAt(i)
        save()
        return gone
    }

    /** Moves [id] one place up ([delta] -1) or down (+1) among the items of its own kind. */
    @Synchronized fun move(id: String, delta: Int): Boolean {
        val item = get(id) ?: return false          // also false while the index can't be read
        val sameKind = all().filter { it.kind == item.kind }
        val from = sameKind.indexOfFirst { it.id == id }
        val to = (from + delta).coerceIn(0, sameKind.size - 1)
        if (from == to) return false
        val reordered = sameKind.toMutableList().apply { add(to, removeAt(from)) }
        val orders = sameKind.map { it.order }.sorted()
        val list = loadedOrNull() ?: return false
        reordered.forEachIndexed { i, it -> list[list.indexOfFirst { x -> x.id == it.id }] = it.copy(order = orders[i]) }
        // equal orders (several adds at once) would leave the swap invisible: spread them out
        if (orders.toSet().size != orders.size) reordered.forEachIndexed { i, it ->
            list[list.indexOfFirst { x -> x.id == it.id }] = it.copy(order = orders.first() + i)
        }
        save()
        return true
    }

    /** Removes every item of [kind]; returns their ids (so their files and blobs can be deleted). */
    @Synchronized fun removeKind(kind: Kind): List<String> {
        val list = loadedOrNull() ?: return emptyList()
        val gone = list.filter { it.kind == kind }.map { it.id }
        if (gone.isEmpty()) return gone
        list.removeAll { it.kind == kind }
        save()
        return gone
    }

    /** Why a new file of [size] bytes can't be pinned, in words for the user, or null when it fits. */
    @Synchronized fun whyNot(size: Long, maxFile: Long = MAX_FILE, maxTotal: Long = MAX_TOTAL, maxItems: Int = MAX_ITEMS): String? = when {
        loadedOrNull() == null -> "The vault can't be read right now. Try again in a moment."
        loaded().size >= maxItems -> "The vault holds $maxItems things. Remove some first."
        size > maxFile -> "Too big for the vault. The limit is ${mb(maxFile)} a file."
        totalSize() + size > maxTotal -> "The vault is full (${mb(maxTotal)}). Remove some files first."
        else -> null
    }

    private fun update(id: String, change: (Item) -> Item): Boolean {
        val list = loadedOrNull() ?: return false
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return false
        list[i] = change(list[i])
        save()
        return true
    }

    private fun loaded(): MutableList<Item> = loadedOrNull() ?: throw Unavailable()

    /** The cached list, or a fresh read; null (and nothing cached) when the files can't be read right now. */
    private fun loadedOrNull(): MutableList<Item>? = items ?: try { read().also { items = it } } catch (e: Unavailable) { null }

    /**
     * The index on disk. A missing or broken file (wrong header) falls back to [backup], the last index written whole;
     * if that fails too, [recover] rebuilds entries from the pinned files found on disk, so they are never orphaned.
     * Pinned files that a restored backup does not list are added back the same way.
     *
     * "Can't read" is never "empty": when the folder can't be listed, a file that is there can't be read, the index is
     * from a newer version, or the recovery scan fails, this throws [Unavailable] and nothing is written or cached.
     */
    private fun read(): MutableList<Item> {
        val dir = file.parentFile
        // the folder's own listing decides what exists: File.exists() is false both for "missing" and "can't look"
        val names = dir?.list()?.toHashSet()
        if (names == null) {
            if (dir == null || !dir.exists() && dir.parentFile?.let { it.exists() && it.list() != null } != false)
                return mutableListOf()                 // a brand-new vault: no folder yet, nothing to write
            throw Unavailable()
        }
        val main = parse(file, file.name in names)
        if (main is Parsed.Ok) {
            // a save that wrote the main file but not the backup left an older backup, one that may still list
            // deleted items: bring it in line now, so a later recovery from it can't bring them back (REVIEW-2 minor 2)
            runCatching { if (backup.name !in names || !backup.readBytes().contentEquals(file.readBytes())) writeWhole(backup, file.readBytes()) }
            return main.items
        }
        val broken = main is Parsed.Broken
        val bak = parse(backup, backup.name in names)
        val restored = (bak as? Parsed.Ok)?.items ?: mutableListOf()
        val known = restored.mapTo(HashSet()) { it.id }
        val found = try { recover() } catch (e: Exception) { throw Unavailable() }
            .filter { it.id !in known && it.id.matches(ID) }
        restored += found
        if (!broken && bak !is Parsed.Broken && restored.isEmpty()) return restored   // a new vault: nothing to write yet
        // the broken file is kept aside (metadata only, like the index itself), never silently overwritten
        val aside = File(file.path + ".broken")
        if (broken) runCatching { file.copyTo(aside, overwrite = true).also { ownerOnly(it) } }
        items = restored
        if (!save()) { items = null; throw Unavailable() }   // not written: read again next time, never half-trusted
        // the backup had every name: the copy aside (labels and usernames, perhaps of since-deleted passwords) is not needed
        if (bak is Parsed.Ok) runCatching { aside.delete() }
        return restored
    }

    private sealed class Parsed {
        class Ok(val items: MutableList<Item>) : Parsed()
        object Missing : Parsed()
        object Broken : Parsed()      // there and readable, but not an index of this or an older version
    }

    /**
     * What [f] holds; [listed] says whether its folder lists it. Bad lines inside a good file are skipped.
     * Throws [Unavailable] when it is there but can't be read, or is an index from a newer version (a downgrade:
     * rewriting it here would lose what the newer version knows).
     */
    private fun parse(f: File, listed: Boolean): Parsed {
        if (!listed) return Parsed.Missing
        val stored = try { f.readBytes() } catch (e: Exception) { throw Unavailable() }
        val plain = try { codec.open(stored) } catch (e: Unavailable) { throw e } catch (e: Exception) { return Parsed.Broken }
        val lines = String(plain, Charsets.UTF_8).lines().let { if (it.lastOrNull() == "") it.dropLast(1) else it }
        val head = lines.firstOrNull()
        val version = head?.removePrefix(HEADER_PREFIX)?.takeIf { head.startsWith(HEADER_PREFIX) }?.toIntOrNull()
        if (version == null || version < 1) return Parsed.Broken
        if (version > VERSION) throw Unavailable()
        return Parsed.Ok(lines.drop(1).mapNotNull { decode(it) }.toMutableList())
    }

    /**
     * Writes a new copy and renames it over the old one, so a crash never leaves half an index; then the same bytes
     * become [backup]. A failed write (disk full) is swallowed: callers run on the keyboard's main thread, and the
     * keyboard must never crash for the vault; the change stays in memory and the next successful save writes it.
     */
    private fun save(): Boolean {
        val list = items ?: return false       // only a list from a clean read (or changed since) is ever written
        val bytes = render(list)
        val sealed = try { codec.seal(bytes) } catch (e: Exception) { return false }
        return writeWhole(file, sealed) && writeWhole(backup, sealed)
    }

    private fun writeWhole(dest: File, bytes: ByteArray): Boolean {
        val tmp = File(dest.path + ".tmp")
        return try {
            dest.parentFile?.mkdirs()
            java.io.FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()                     // on disk before the rename, so a power cut can't leave it empty
            }
            ownerOnly(tmp)
            if (!tmp.renameTo(dest)) { dest.delete(); tmp.renameTo(dest) }
            true
        } catch (e: Exception) {
            tmp.delete()
            false
        }
    }

    companion object {
        const val VERSION = 2       // 2: the Vault section's fields (category ... enc) after the first nine
        private const val HEADER_PREFIX = "myna-vault-index "
        const val HEADER = HEADER_PREFIX + VERSION
        const val MAX_FILE = 25L * 1024 * 1024
        const val MAX_TOTAL = 1024L * 1024 * 1024
        const val MAX_ITEMS = 500
        const val MAX_PAGES = 20
        const val MAX_DETAILS = 4
        const val MAX_LABEL = 80

        /** The index's text for [list], as it is written (before the codec). */
        fun render(list: List<Item>): ByteArray = buildString {
            append(HEADER).append('\n')
            for (it in list) append(encode(it)).append('\n')
        }.toByteArray(Charsets.UTF_8)

        fun newId(): String = UUID.randomUUID().toString().replace("-", "")

        /** What an item id looks like (also the name of its file on disk). */
        val ID = Regex("[0-9a-f]{8,64}")

        /**
         * Read and write for this app only (0600; a folder 0700 for listing), whichever code path made the file (copies
         * made from the keyboard came out 0644). One chmod that sets the whole mode at once: the owner's own bits are
         * never cleared, not even for a moment, so a read on another thread can't find its own folder locked
         * (REVIEW-2 N-B1). Best effort, never throws; a no-op where there are no such bits.
         */
        fun ownerOnly(f: File) {
            runCatching {
                if (onAndroid) {
                    // the type from stat itself: a failed isDirectory() must never turn a folder into 0600
                    val dir = android.system.OsConstants.S_ISDIR(android.system.Os.stat(f.path).st_mode)
                    android.system.Os.chmod(f.path, if (dir) 0x1C0 /* 0700 */ else 0x180 /* 0600 */)
                } else {
                    val path = f.toPath()                                              // JVM unit tests: one chmod too
                    val dir = java.nio.file.Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    java.nio.file.Files.setPosixFilePermissions(path,
                        java.nio.file.attribute.PosixFilePermissions.fromString(if (dir) "rwx------" else "rw-------"))
                }
            }
        }

        private val onAndroid = System.getProperty("java.vm.name")?.contains("Dalvik", ignoreCase = true) == true ||
            System.getProperty("java.vendor")?.contains("Android", ignoreCase = true) == true

        /**
         * Entries for the pinned things found under [dir] (`files/<id>`, `secrets/<id>.bin`), for when the index and its
         * backup are both lost: the kind from the file's first bytes (a picture; else short UTF-8 text is a text; else a
         * file), "Recovered ..." names, the file's own time. Thumbnails need nothing: they are named by id.
         */
        fun scan(dir: File): List<Item> {
            val out = mutableListOf<Item>()
            File(dir, "files").listedOrNull()?.filter { it.isFile && it.name.matches(ID) }?.forEach { f ->
                val head = runCatching { f.inputStream().use { s -> ByteArray(32).let { b -> b.copyOf(maxOf(s.read(b), 0)) } } }
                    .getOrNull() ?: return@forEach
                val sniffed = VaultInsert.sniff(head)
                val kind = when {
                    sniffed?.startsWith("image/") == true -> Kind.IMAGE
                    sniffed == null && f.length() in 1..MAX_TEXT_GUESS && isText(f) -> Kind.TEXT
                    else -> Kind.FILE
                }
                val mime = if (kind == Kind.TEXT) "text/plain" else VaultInsert.storedType(sniffed, null)
                out += Item(f.name, kind, "Recovered " + defaultLabel(kind).lowercase(), mime = mime, size = f.length(),
                    created = f.lastModified())
            }
            File(dir, "secrets").listedOrNull()?.filter { it.isFile && it.name.endsWith(".bin") }?.forEach { f ->
                val id = f.name.removeSuffix(".bin")
                if (id.matches(ID)) out += Item(id, Kind.SECRET, "Recovered password", created = f.lastModified())
            }
            return out
        }

        private const val MAX_TEXT_GUESS = 64L * 1024

        /** The folder's files; null when it does not exist; throws when it exists but can't be listed. */
        private fun File.listedOrNull(): Array<File>? = listFiles() ?: if (exists() || parentFile?.list()?.contains(name) == true)
            throw java.io.IOException("can't list") else null

        /** Valid UTF-8 with no control characters but line breaks and tabs. */
        private fun isText(f: File): Boolean = runCatching {
            val text = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(f.readBytes())).toString()
            text.none { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }
        }.getOrDefault(false)

        fun defaultLabel(kind: Kind) = when (kind) {
            Kind.IMAGE -> "Picture"; Kind.FILE -> "File"; Kind.SECRET -> "Password"; Kind.TEXT -> "Text"
        }

        /** One line, no control characters, at most [MAX_LABEL] characters. */
        fun clean(s: String) = s.replace(Regex("[\\p{Cntrl}]+"), " ").trim().take(MAX_LABEL)

        fun mb(bytes: Long) = if (bytes >= 1024 * 1024) "${bytes / (1024 * 1024)} MB" else "${(bytes + 1023) / 1024} KB"

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")

        internal fun encode(i: Item) = listOf(i.id, i.kind.code, enc(i.label), enc(i.username), enc(i.mime),
            i.size.toString(), i.created.toString(), i.lastUsed.toString(), i.order.toString(),
            enc(i.category), if (i.pinned) "1" else "0",
            enc(i.pages.joinToString(";") { p -> listOf(enc(p.mime), p.size, p.hash, p.renders).joinToString(",") }),
            enc(i.details.joinToString(";") { d -> enc(d.label) + "," + enc(d.value) }),
            i.opened.toString(), if (i.askPaste) "1" else "0", i.enc.toString()).joinToString("\t")

        internal fun decode(line: String): Item? = runCatching {
            val f = line.split('\t')
            if (f.size < 9) return null
            val kind = Kind.of(f[1]) ?: return null
            if (!f[0].matches(ID)) return null
            val base = Item(f[0], kind, dec(f[2]), dec(f[3]), dec(f[4]), f[5].toLong(), f[6].toLong(), f[7].toLong(), f[8].toInt())
            if (f.size < 16) return base                      // a version-1 line
            base.copy(category = dec(f[9]), pinned = f[10] == "1",
                pages = dec(f[11]).split(';').filter { it.isNotEmpty() }.map { p ->
                    val x = p.split(','); Page(dec(x[0]), x[1].toLong(), x[2], x[3].toInt()) },
                details = dec(f[12]).split(';').filter { it.isNotEmpty() }.map { d ->
                    val x = d.split(','); Detail(dec(x[0]), dec(x[1])) },
                opened = f[13].toLong(), askPaste = f[14] == "1", enc = f[15].toInt())
        }.getOrNull()
    }
}
