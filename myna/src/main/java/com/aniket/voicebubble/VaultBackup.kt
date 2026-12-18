// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * "Back up" and "Restore": the whole vault in ONE file, `Myna-backup-YYYY-MM-DD.mynabackup`, that the user puts
 * anywhere (Drive, Downloads) through the system's save dialog. No network code: the file goes where the user sends it.
 * Pure JVM (VaultBackupTest).
 *
 *     "MYNABAK1" | header length (4 bytes, big-endian) | header (UTF-8 lines "key=value"):
 *         format=1, kdf=PBKDF2-HMAC-SHA256, iterations=600000, salt=<16 bytes hex>, chunk=65536; nothing about
 *         the contents (files written before REVIEW-4 minor 18 also had created, documents and passwords: still read)
 *     body: VaultStream (AES-256-GCM in 64 KB chunks) under key = HKDF-SHA256(PBKDF2(passphrase, salt, iterations)),
 *           context "backup|" + SHA-256 of the header bytes (so the header can't be changed either). Plaintext:
 *           manifest length (4 bytes) | manifest | every blob, in the manifest's order.
 *     manifest: "myna-backup-manifest 1", then "item\t<the index line>" per item and "blob\t<id>\t<name>\t<size>\t<sha256>"
 *           per stored file (p<n> pages, r<n>.<k> rendered PDF pages, t thumbnail, s a password's value).
 *
 * Passwords are decrypted with their own auth-bound key at backup time (the caller holds a fresh unlock) and are
 * sealed in the backup under the passphrase key. The passphrase is never stored; its CharArray is wiped here.
 * Restore checks EVERYTHING first (every chunk's tag, the final-chunk mark, each blob's SHA-256 and size, the manifest's
 * count) in a dry pass that writes nothing; only then are the items re-sealed under this phone's keys into
 * `restore-tmp/`, moved in, and added to the index in one save. Same content (SHA-256), or the same password (name,
 * username and value), is skipped.
 */
object VaultBackup {
    const val MAGIC = "MYNABAK1"
    const val FORMAT = 1
    const val KDF = "PBKDF2-HMAC-SHA256"
    const val ITERATIONS = 600_000
    /** What a backup may ask for (REVIEW-4 minor 1): checked before the key derivation runs, so a crafted file can't
     *  pin a thread for hours (too many), and too few is refused as damaged. */
    val ITERATIONS_ALLOWED = 100_000..10_000_000
    const val MIN_PASSPHRASE = 10
    /** Upper bounds on what a backup's manifest may list, checked before anything is allocated or read for it. */
    const val MAX_MANIFEST = 8 * 1024 * 1024
    const val MAX_ITEMS = 2 * VaultIndex.MAX_ITEMS
    const val MAX_BLOBS = 50_000
    const val MAX_BLOB_PAGE = VaultIndex.MAX_FILE
    const val MAX_BLOB_PICTURE = 16L * 1024 * 1024
    const val MAX_BLOB_SECRET = 64L * 1024
    const val MAX_TOTAL = 2 * VaultIndex.MAX_TOTAL
    /** The body's chunk size is what [write] uses; anything else is refused before a buffer is made for it. */
    private const val MAX_BODY_CHUNK = VaultStream.CHUNK
    private val random = SecureRandom()

    class WrongPassphrase : IOException()
    class Damaged(why: String) : IOException(why)
    /** Made by a newer Myna (format or KDF this version does not know). */
    class TooNew : IOException()

    data class Blob(val id: String, val name: String, val size: Long, val sha: String)
    class Manifest(val items: List<VaultIndex.Item>, val blobs: List<Blob>)
    class Header(val fields: Map<String, String>, val raw: ByteArray)

    /** What one stored file of an item is, for writing: its blob name and how to open its plaintext. */
    interface Source {
        /** The vault's items to back up (documents, texts, passwords). */
        fun items(): List<VaultIndex.Item>
        /** The blobs of [item] besides its value: pages, renders, thumbnail, with their size and SHA-256. */
        fun blobs(item: VaultIndex.Item): List<Blob>
        fun open(item: VaultIndex.Item, name: String): InputStream
        /** The value of password [item]; null when it can't be read (no fresh unlock). The caller wipes it. */
        fun secret(item: VaultIndex.Item): CharArray?
    }

    // ---- the key -------------------------------------------------------------------------

    /** PBKDF2-HMAC-SHA256, then HKDF-SHA256 to the body key. Slow on purpose: call off the main thread. */
    fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKey {
        val spec = PBEKeySpec(passphrase, salt, iterations, 256)
        val ikm = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
        try { return SecretKeySpec(hkdf(ikm, salt, "myna-backup|$FORMAT".toByteArray()), "AES") } finally { Arrays.fill(ikm, 0) }
    }

    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        val prk = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(salt, "HmacSHA256")); doFinal(ikm) }
        try {
            return Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(prk, "HmacSHA256")); update(info); update(1); doFinal() }
        } finally { Arrays.fill(prk, 0) }
    }

    // ---- writing -------------------------------------------------------------------------

    class Written(val documents: Int, val passwords: Int, val bytes: Long)

    /**
     * Writes the backup of [src] to [out] under [passphrase] (wiped when done). [progress] gets (done, total) bytes.
     * Throws when a password can't be read (the caller asks for a fresh unlock first) or a file is not what the index says.
     */
    fun write(out: OutputStream, passphrase: CharArray, src: Source, date: String, iterations: Int = ITERATIONS,
              progress: (Long, Long) -> Unit = { _, _ -> }): Written {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val items = src.items()
        val secrets = HashMap<String, ByteArray>()
        try {
            val blobs = mutableListOf<Blob>()
            for (it in items) {
                if (it.kind == VaultIndex.Kind.SECRET) {
                    val chars = src.secret(it) ?: throw IOException("password")
                    val b = VaultCrypto.utf8(chars).also { Arrays.fill(chars, '\u0000') }
                    secrets[it.id] = b
                    blobs += Blob(it.id, "s", b.size.toLong(), VaultStore.hex(MessageDigest.getInstance("SHA-256").digest(b)))
                } else blobs += src.blobs(it)
            }
            val docs = items.count { it.kind != VaultIndex.Kind.SECRET }
            // nothing about the contents in the clear: no date, no counts (REVIEW-4 minor 18; older files had them)
            val header = "format=$FORMAT\nkdf=$KDF\niterations=$iterations\nsalt=${VaultStore.hex(salt)}\nchunk=${VaultStream.CHUNK}\n"
                .toByteArray(Charsets.UTF_8)
            val key = deriveKey(passphrase, salt, iterations)
            val d = DataOutputStream(out)
            d.write(MAGIC.toByteArray(Charsets.US_ASCII)); d.writeInt(header.size); d.write(header); d.flush()
            val manifest = buildString {
                append("myna-backup-manifest 1\n")
                items.forEach { append("item\t").append(VaultIndex.encode(it)).append('\n') }
                blobs.forEach { append("blob\t${it.id}\t${it.name}\t${it.size}\t${it.sha}\n") }
            }.toByteArray(Charsets.UTF_8)
            val total = blobs.sumOf { it.size }
            var done = 0L
            val enc = VaultStream.Encryptor(key, context(header), out)
            DataOutputStream(enc).let { it.writeInt(manifest.size); it.write(manifest); it.flush() }
            val buf = ByteArray(64 * 1024)
            for (b in blobs) {
                val item = items.first { it.id == b.id }
                val input = secrets[b.id]?.inputStream() ?: src.open(item, b.name)
                val md = MessageDigest.getInstance("SHA-256")
                var n = 0L
                input.use { s ->
                    while (true) {
                        val r = s.read(buf); if (r < 0) break
                        md.update(buf, 0, r); enc.write(buf, 0, r); n += r; done += r
                        if (n > b.size) throw IOException("longer than recorded")
                        progress(done, total)
                    }
                }
                if (n != b.size || VaultStore.hex(md.digest()) != b.sha) throw IOException("a file is not what the index says")
            }
            enc.finish()
            Arrays.fill(buf, 0)
            out.flush()
            return Written(docs, items.size - docs, total)
        } finally {
            Arrays.fill(passphrase, '\u0000')
            secrets.values.forEach { Arrays.fill(it, 0) }
        }
    }

    internal fun context(header: ByteArray) = "backup|" + VaultStore.hex(MessageDigest.getInstance("SHA-256").digest(header))

    // ---- reading -------------------------------------------------------------------------

    fun readHeader(input: InputStream, iterationsAllowed: IntRange = ITERATIONS_ALLOWED): Header {
        val d = DataInputStream(input)
        val magic = ByteArray(8)
        try { d.readFully(magic) } catch (e: Exception) { throw Damaged("not a backup") }
        if (String(magic, Charsets.US_ASCII) != MAGIC) {
            if (String(magic, 0, 7, Charsets.US_ASCII) == MAGIC.dropLast(1)) throw TooNew()
            throw Damaged("not a Myna backup")
        }
        val n = try { d.readInt() } catch (e: Exception) { throw Damaged("cut short") }
        if (n !in 1..64 * 1024) throw Damaged("bad header")
        val raw = ByteArray(n).also { try { d.readFully(it) } catch (e: Exception) { throw Damaged("cut short") } }
        val fields = String(raw, Charsets.UTF_8).lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        val format = fields["format"]?.toIntOrNull() ?: throw Damaged("bad header")
        if (format > FORMAT || (fields["kdf"] != null && fields["kdf"] != KDF)) throw TooNew()
        if (fields["kdf"] == null || fields["salt"]?.matches(Regex("[0-9a-f]{32}")) != true) throw Damaged("bad header")
        // bounded BEFORE the key derivation runs on it
        if (fields["iterations"]?.toIntOrNull()?.let { it in iterationsAllowed } != true) throw Damaged("bad header")
        if (fields["chunk"] != null && fields["chunk"] != VaultStream.CHUNK.toString()) throw Damaged("bad header")
        return Header(fields, raw)
    }

    /** What a backup holds, after the dry pass checked every byte of it. */
    class Preview(val manifest: Manifest, val header: Header, val newItems: List<VaultIndex.Item>, val duplicates: Int, val bytes: Long)

    /**
     * The dry pass: decrypts the whole backup without writing anything, checking every chunk, every blob's size and
     * SHA-256, and the manifest. Throws [WrongPassphrase] when the first chunk does not open, [Damaged] for anything
     * else that does not check out, [TooNew] for a backup from a newer Myna. [isDuplicate] marks what is already here.
     */
    fun check(open: () -> InputStream, passphrase: CharArray, isDuplicate: (VaultIndex.Item, Manifest) -> Boolean,
              progress: (Long, Long) -> Unit = { _, _ -> }, iterationsAllowed: IntRange = ITERATIONS_ALLOWED): Pair<Preview, SecretKey> {
        try {
            val (header, key, manifest) = open().use { input ->
                val header = readHeader(input, iterationsAllowed)
                val key = deriveKey(passphrase, unhex(header.fields.getValue("salt")), header.fields.getValue("iterations").toInt())
                val dec = VaultStream.Decryptor(key, context(header.raw), input, MAX_BODY_CHUNK)
                val manifest = readManifest(dec, first = true)
                val total = manifest.blobs.sumOf { it.size }
                var done = 0L
                val buf = ByteArray(64 * 1024)
                for (b in manifest.blobs) {
                    val md = MessageDigest.getInstance("SHA-256")
                    var left = b.size
                    while (left > 0) {
                        val r = try { dec.read(buf, 0, minOf(buf.size.toLong(), left).toInt()) } catch (e: VaultStream.Tampered) { throw Damaged("chunk") }
                        if (r < 0) throw Damaged("cut short")
                        md.update(buf, 0, r); left -= r; done += r
                        progress(done, total)
                    }
                    if (VaultStore.hex(md.digest()) != b.sha) throw Damaged("a file does not match")
                }
                // nothing after the last blob, and the stream must end with its final chunk
                val extra = try { dec.read() } catch (e: VaultStream.Tampered) { throw Damaged("end") }
                if (extra >= 0) throw Damaged("more than the manifest lists")
                Arrays.fill(buf, 0)
                Triple(header, key, manifest)
            }
            val dup = manifest.items.filter { isDuplicate(it, manifest) }
            val fresh = manifest.items - dup.toSet()
            return Preview(manifest, header, fresh, dup.size, manifest.blobs.filter { b -> fresh.any { it.id == b.id } }.sumOf { it.size }) to key
        } finally {
            Arrays.fill(passphrase, '\u0000')
        }
    }

    private fun readManifest(dec: VaultStream.Decryptor, first: Boolean): Manifest {
        val d = DataInputStream(dec)
        val n = try { d.readInt() } catch (e: VaultStream.Tampered) {
            if (first) throw WrongPassphrase() else throw Damaged("manifest")
        } catch (e: java.io.EOFException) { throw Damaged("empty") }
        if (n !in 1..MAX_MANIFEST) throw Damaged("manifest size")
        val raw = ByteArray(n)
        try { d.readFully(raw) } catch (e: VaultStream.Tampered) { throw Damaged("manifest") } catch (e: java.io.EOFException) { throw Damaged("manifest") }
        val lines = String(raw, Charsets.UTF_8).lines().filter { it.isNotEmpty() }
        if (lines.firstOrNull()?.startsWith("myna-backup-manifest ") != true) throw Damaged("manifest")
        if ((lines[0].substringAfter(' ').toIntOrNull() ?: 99) > 1) throw TooNew()
        val itemLines = lines.filter { it.startsWith("item\t") }
        val blobLines = lines.filter { it.startsWith("blob\t") }
        if (itemLines.size > MAX_ITEMS || blobLines.size > MAX_BLOBS) throw Damaged("manifest count")
        val items = itemLines.map { VaultIndex.decode(it.substringAfter('\t')) ?: throw Damaged("item") }
        if (items.any { it.pages.size > VaultIndex.MAX_PAGES || it.details.size > VaultIndex.MAX_DETAILS || it.pages.any { p -> p.renders !in 0..VaultIndex.MAX_PAGES } })
            throw Damaged("item")
        val blobs = blobLines.map { l ->
            val f = l.split('\t')
            if (f.size != 5 || !f[1].matches(VaultIndex.ID) || !f[2].matches(Regex("p[0-9]{1,2}|r[0-9]{1,2}\\.[0-9]{1,2}|t|s"))
                || !f[4].matches(Regex("[0-9a-f]{64}")))
                throw Damaged("blob")
            val cap = when (f[2][0]) { 'p' -> MAX_BLOB_PAGE; 's' -> MAX_BLOB_SECRET; else -> MAX_BLOB_PICTURE }
            Blob(f[1], f[2], f[3].toLongOrNull()?.takeIf { it in 0..cap } ?: throw Damaged("blob size"), f[4])
        }
        if (blobs.any { b -> items.none { it.id == b.id } } || items.map { it.id }.toSet().size != items.size) throw Damaged("manifest")
        if (blobs.map { it.id + "/" + it.name }.toSet().size != blobs.size) throw Damaged("manifest")
        if (blobs.sumOf { it.size } > MAX_TOTAL) throw Damaged("manifest size")
        return Manifest(items, blobs)
    }

    /** Where restored files go and how passwords are sealed again. */
    interface Sink {
        /** Seals [input] into this phone's vault as [name] of new item [newId], under `restore-tmp/`. */
        fun stage(newId: String, name: String, input: InputStream)
        /** Encrypts a password's value for new item [newId] (zeroes [value]); false when it can't (no fresh unlock). */
        fun secret(newId: String, value: CharArray): Boolean
        /** Moves the staged items in and adds them to the index in one save; false (and nothing added) on failure. */
        fun commit(items: List<VaultIndex.Item>): Boolean
        fun discard(newIds: List<String>)
    }

    /**
     * Restores what [preview] lists as new, after [check] passed: a second decrypting pass that stages each new item
     * under a new id, then commits them together. Nothing joins the vault unless every staged file verified again.
     * Returns the number of items added.
     */
    fun restore(open: () -> InputStream, key: SecretKey, preview: Preview, sink: Sink, progress: (Long, Long) -> Unit = { _, _ -> },
                iterationsAllowed: IntRange = ITERATIONS_ALLOWED): Int {
        val wanted = preview.newItems.associateBy { it.id }
        val ids = wanted.keys.associateWith { VaultIndex.newId() }
        try {
            open().use { input ->
                val header = readHeader(input, iterationsAllowed)
                if (!header.raw.contentEquals(preview.header.raw)) throw Damaged("changed since the check")
                val dec = VaultStream.Decryptor(key, context(header.raw), input, MAX_BODY_CHUNK)
                val manifest = readManifest(dec, first = false)
                var done = 0L
                for (b in manifest.blobs) {
                    val limited = Limited(dec, b.size)
                    val md = MessageDigest.getInstance("SHA-256")
                    val hashing = java.security.DigestInputStream(limited, md)
                    if (b.id in wanted) {
                        if (b.name == "s") {
                            val bytes = hashing.readBytes()
                            val chars = VaultCrypto.chars(bytes); Arrays.fill(bytes, 0)
                            if (!sink.secret(ids.getValue(b.id), chars)) throw IOException("password")
                        } else sink.stage(ids.getValue(b.id), b.name, hashing)
                    }
                    while (hashing.read(ByteArray(8192)) >= 0) Unit    // skip what is not restored, still checked
                    if (limited.left != 0L || VaultStore.hex(md.digest()) != b.sha) throw Damaged("a file does not match")
                    done += b.size
                    progress(done, preview.bytes)
                }
            }
            val items = preview.newItems.map { it.copy(id = ids.getValue(it.id)) }
            if (!sink.commit(items)) throw IOException("index")
            return items.size
        } catch (e: Exception) {
            sink.discard(ids.values.toList())
            throw e
        }
    }

    private class Limited(private val inp: InputStream, var left: Long) : InputStream() {
        override fun read(): Int { if (left <= 0) return -1; val r = inp.read(); if (r < 0) throw Damaged("cut short"); left--; return r }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val r = inp.read(b, off, minOf(len.toLong(), left).toInt())
            if (r < 0) throw Damaged("cut short")
            left -= r; return r
        }
    }

    /** The same content (every page's SHA-256) as an item already here, or the same password. */
    fun isDuplicateDoc(item: VaultIndex.Item, manifest: Manifest, existing: List<VaultIndex.Item>): Boolean {
        if (item.kind == VaultIndex.Kind.SECRET) return false
        val pages = manifest.blobs.filter { it.id == item.id && it.name.startsWith("p") }.sortedBy { it.name }.map { it.sha }
        return pages.isNotEmpty() && existing.any { e -> e.kind != VaultIndex.Kind.SECRET && e.pages.map { it.hash } == pages }
    }

    /**
     * A password in the backup that is already here: the same name and username, and the same value. [valueSha] gives
     * the SHA-256 (hex) of a password here, or null when it can't be read now (no fresh unlock): then it is not counted
     * as a duplicate, and the restore asks again after its unlock ([withoutDuplicates]).
     */
    fun isDuplicateSecret(item: VaultIndex.Item, manifest: Manifest, existing: List<VaultIndex.Item>, valueSha: (String) -> String?): Boolean {
        if (item.kind != VaultIndex.Kind.SECRET) return false
        val sha = manifest.blobs.firstOrNull { it.id == item.id && it.name == "s" }?.sha ?: return false
        return existing.any { e -> e.kind == VaultIndex.Kind.SECRET && e.label == item.label && e.username == item.username && valueSha(e.id) == sha }
    }

    /** [p] without what [isDuplicate] now marks (counted with the duplicates; the bytes to add shrink with it). */
    fun withoutDuplicates(p: Preview, isDuplicate: (VaultIndex.Item) -> Boolean): Preview {
        val dup = p.newItems.filter(isDuplicate)
        if (dup.isEmpty()) return p
        val fresh = p.newItems - dup.toSet()
        return Preview(p.manifest, p.header, fresh, p.duplicates + dup.size,
            p.manifest.blobs.filter { b -> fresh.any { it.id == b.id } }.sumOf { it.size })
    }

    fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // ---- the passphrase ------------------------------------------------------------------

    private val common = setOf("password", "passw0rd", "qwerty", "123456", "12345678", "123456789", "iloveyou", "admin", "welcome",
        "letmein", "monkey", "dragon", "abc123", "india", "myna", "backup", "football", "cricket", "sunshine", "princess",
        "shadow", "master", "secret", "hello", "freedom", "whatever", "trustno1", "kolkata", "mumbai", "delhi", "bharat")

    /**
     * 0 (too short) .. 4 (strong), from length, the kinds of characters, the number of words and common words.
     * Ten characters is the floor (0 below it). Never logged, never stored.
     */
    fun strength(p: CharArray): Int {
        if (p.size < MIN_PASSPHRASE) return 0
        val s = String(p).lowercase()
        val kinds = listOf(p.any { it.isLowerCase() }, p.any { it.isUpperCase() }, p.any { it.isDigit() },
            p.any { !it.isLetterOrDigit() && it != ' ' }).count { it }
        val words = s.split(Regex("[^a-z]+")).filter { it.length >= 3 }
        val commonHit = common.any { s.contains(it) } && words.size < 3
        val distinct = p.toSet().size
        var score = when {
            p.size >= 20 -> 3
            p.size >= 14 -> 2
            else -> 1
        }
        if (kinds >= 3 || words.toSet().size >= 4) score++
        if (commonHit || distinct < 6) score = minOf(score, 1)
        return score.coerceIn(1, 4)
    }

    fun strengthWord(score: Int) = when (score) { 0 -> "Too short"; 1 -> "Weak"; 2 -> "Fair"; 3 -> "Good"; else -> "Strong" }

    fun fileName(date: String) = "Myna-backup-$date.mynabackup"

    /**
     * What a failed backup says (REVIEW-4 minor 11): if the half-written file could not be removed ([removed] false),
     * the user is told to delete it (by [name]): it is sealed and useless, but would look like a backup.
     */
    fun failedMessage(passwordUnlock: Boolean, removed: Boolean, name: String?): String =
        (if (passwordUnlock) "Not backed up: your passwords need a fresh unlock. Try again." else "Not backed up: the file could not be written.") +
            if (removed) "" else " A part-written file may be left where you saved it (${name ?: "the backup file"}): delete it, it can't be restored."

    /** Staging folder for a restore (VaultStore layout). */
    fun stagingDir(vaultDir: File) = File(vaultDir, "restore-tmp")
}
