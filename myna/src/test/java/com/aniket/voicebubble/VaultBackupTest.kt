// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

/**
 * Backup and restore between two vaults (a few PBKDF2 iterations so the tests are quick; [pbkdf2Cost] measures the
 * real 600,000): round trip with passwords, wrong passphrase, a damaged file (nothing written), duplicates skipped,
 * a backup from a newer Myna refused.
 */
class VaultBackupTest {
    private val dirA: File = Files.createTempDirectory("backupA").toFile()
    private val dirB: File = Files.createTempDirectory("backupB").toFile()
    private val fast = 1000

    @After fun clean() { dirA.deleteRecursively(); dirB.deleteRecursively() }

    private fun store(dir: File) = VaultStore(dir, VaultStoreTest.SoftKeys(dir), { true }, { true })

    private val secrets = HashMap<String, String>()   // a stand-in for the auth-bound password store

    private fun fill(s: VaultStore): List<VaultIndex.Item> {
        val out = mutableListOf<VaultIndex.Item>()
        fun doc(label: String, pages: List<ByteArray>, kind: VaultIndex.Kind = VaultIndex.Kind.FILE): VaultIndex.Item {
            val id = VaultIndex.newId()
            val ps = pages.mapIndexed { n, b -> s.sealBytes(s.pageFile(id, n), b).let { VaultIndex.Page("application/pdf", it.size, it.hash) } }
            s.sealBytes(s.thumbFile(id), "thumb-$label".toByteArray())
            val item = VaultIndex.Item(id, kind, label, mime = "application/pdf", size = ps.sumOf { it.size }, category = "ids",
                pages = ps, details = listOf(VaultIndex.Detail("DL number", "WB01 2016 1234567")), askPaste = true, enc = 1)
            assertTrue(s.index.putAll(listOf(item)))
            return item.also { out += it }
        }
        doc("Driving licence", listOf("front".toByteArray(), "back".toByteArray()))
        doc("Big", listOf(ByteArray(200_000) { (it % 251).toByte() }))
        doc("Empty-ish", listOf(byteArrayOf(1)))
        val pw = s.index.add(VaultIndex.Kind.SECRET, "Wi-Fi", username = "home")!!
        secrets[pw.id] = "hunter2-wifi"
        out += pw
        return out
    }

    private fun source(s: VaultStore) = s.backupSource { item -> secrets[item.id]?.toCharArray() }

    private fun backup(s: VaultStore, pass: String = "mango rickshaw tuesday"): ByteArray {
        val out = ByteArrayOutputStream()
        VaultBackup.write(out, pass.toCharArray(), source(s), "2026-12-17", iterations = fast)
        return out.toByteArray()
    }

    private fun sink(s: VaultStore, restored: HashMap<String, String>) = s.restoreSink { id, v -> restored[id] = String(v); true }

    private fun restore(bytes: ByteArray, into: VaultStore, pass: String = "mango rickshaw tuesday", restored: HashMap<String, String> = HashMap()): Int {
        val (preview, key) = VaultBackup.check({ bytes.inputStream() }, pass.toCharArray(),
            { item, m -> VaultBackup.isDuplicateDoc(item, m, into.index.all()) }, iterationsAllowed = fast..fast)
        return VaultBackup.restore({ bytes.inputStream() }, key, preview, sink(into, restored), iterationsAllowed = fast..fast)
    }

    // ---- minor 1: every number in a backup is bounded before it is used ---------------------

    private val nl = "\n"
    private val tab = "\t"

    private fun header(vararg lines: String): ByteArray {
        val h = lines.joinToString(nl, postfix = nl).toByteArray()
        return ByteArrayOutputStream().also { o ->
            java.io.DataOutputStream(o).apply { write(VaultBackup.MAGIC.toByteArray()); writeInt(h.size); write(h) }
        }.toByteArray()
    }

    private val salt = "00112233445566778899aabbccddeeff"

    @Test fun absurdIterationCountsAreRefusedBeforeTheKeyDerivation() {
        for (n in listOf(Int.MAX_VALUE, 50_000_000, 1, 99_999)) {
            val h = header("format=1", "kdf=PBKDF2-HMAC-SHA256", "iterations=$n", "salt=$salt", "chunk=65536")
            val t = System.nanoTime()
            try { VaultBackup.readHeader(h.inputStream()); fail("iterations=$n accepted") } catch (e: VaultBackup.Damaged) { }
            try { VaultBackup.check({ h.inputStream() }, "mango rickshaw".toCharArray(), { _, _ -> false }); fail("checked $n") }
            catch (e: VaultBackup.Damaged) { }
            assertTrue("iterations=$n ran the key derivation", (System.nanoTime() - t) / 1_000_000 < 2_000)
        }
        VaultBackup.readHeader(header("format=1", "kdf=PBKDF2-HMAC-SHA256", "iterations=600000", "salt=$salt", "chunk=65536").inputStream())
        try { VaultBackup.readHeader(header("format=1", "kdf=PBKDF2-HMAC-SHA256", "iterations=600000", "salt=$salt", "chunk=16777216").inputStream()); fail("chunk") }
        catch (e: VaultBackup.Damaged) { }
        try { VaultBackup.readHeader(header("format=1", "kdf=PBKDF2-HMAC-SHA256", "iterations=600000", "salt=zz112233445566778899aabbccddeeff").inputStream()); fail("salt") }
        catch (e: VaultBackup.Damaged) { }
    }

    /** A backup sealed properly (right passphrase) whose manifest lists too much: refused before anything is read. */
    private fun crafted(manifest: String): ByteArray {
        val h = listOf("format=1", "kdf=PBKDF2-HMAC-SHA256", "iterations=$fast", "salt=$salt", "chunk=65536").joinToString(nl, postfix = nl).toByteArray()
        val key = VaultBackup.deriveKey("mango rickshaw tuesday".toCharArray(), VaultBackup.unhex(salt), fast)
        val out = ByteArrayOutputStream()
        java.io.DataOutputStream(out).apply { write(VaultBackup.MAGIC.toByteArray()); writeInt(h.size); write(h); flush() }
        val enc = VaultStream.Encryptor(key, VaultBackup.context(h), out)
        val m = manifest.toByteArray()
        java.io.DataOutputStream(enc).apply { writeInt(m.size); write(m); flush() }
        enc.finish()
        return out.toByteArray()
    }

    private fun refused(what: String, lines: List<String>) {
        val bytes = crafted((listOf("myna-backup-manifest 1") + lines).joinToString(nl, postfix = nl))
        try {
            VaultBackup.check({ bytes.inputStream() }, "mango rickshaw tuesday".toCharArray(), { _, _ -> false }, iterationsAllowed = fast..fast)
            fail("$what accepted")
        } catch (e: VaultBackup.Damaged) { }
    }

    @Test fun aCraftedManifestIsRefused() {
        val id = "0123456789abcdef"
        val item = "item" + tab + VaultIndex.encode(VaultIndex.Item(id, VaultIndex.Kind.FILE, "x", mime = "application/pdf", enc = 1))
        val sha = "a".repeat(64)
        fun blob(name: String, size: Long, hash: String = sha) = listOf("blob", id, name, size.toString(), hash).joinToString(tab)
        refused("a huge blob", listOf(item, blob("p0", Long.MAX_VALUE)))
        refused("a page over the file limit", listOf(item, blob("p0", VaultIndex.MAX_FILE + 1)))
        refused("a password blob of a megabyte", listOf(item, blob("s", 1_048_576)))
        refused("the same blob twice", listOf(item, blob("p0", 1), blob("p0", 1)))
        refused("the same item twice", listOf(item, item))
        refused("a bad name", listOf(item, blob("../../dek.bin", 1)))
        refused("a bad hash", listOf(item, blob("p0", 1, "not-a-hash")))
        val many = (0 until VaultBackup.MAX_ITEMS + 1).map { n ->
            "item" + tab + VaultIndex.encode(VaultIndex.Item("%016x".format(n + 1), VaultIndex.Kind.TEXT, "t", enc = 1)) }
        refused("too many items", many)
    }

    @Test fun roundTrip() {
        val a = store(dirA)
        val items = fill(a)
        val bytes = backup(a)
        assertTrue(String(bytes, 0, 8, Charsets.US_ASCII) == VaultBackup.MAGIC)
        val text = String(bytes, Charsets.ISO_8859_1)
        for (word in listOf("Driving", "WB01", "hunter2", "front", "Wi-Fi")) assertTrue("$word in the clear", !text.contains(word))
        val b = store(dirB)
        val restored = HashMap<String, String>()
        assertEquals(4, restore(bytes, b, restored = restored))
        val got = b.index.all()
        assertEquals(items.map { it.label }.toSet(), got.map { it.label }.toSet())
        val dl = got.first { it.label == "Driving licence" }
        assertEquals(2, dl.pages.size)
        assertEquals("WB01 2016 1234567", dl.details.single().value)
        assertArrayEquals("back".toByteArray(), b.openForApp(dl.id, 1).use { it.readBytes() })
        assertTrue(b.thumbFile(dl.id).isFile)
        val big = got.first { it.label == "Big" }
        assertArrayEquals(ByteArray(200_000) { (it % 251).toByte() }, b.openForApp(big.id).use { it.readBytes() })
        val pw = got.first { it.kind == VaultIndex.Kind.SECRET }
        assertEquals("hunter2-wifi", restored[pw.id])
        assertEquals("home", pw.username)
        assertTrue(!VaultBackup.stagingDir(dirB).exists())
    }

    @Test fun duplicatesAreSkipped() {
        val a = store(dirA)
        fill(a)
        val bytes = backup(a)
        val b = store(dirB)
        assertEquals(4, restore(bytes, b))
        // the documents are there already; the password has no value check here (no existing secrets), so it comes again
        assertEquals(1, restore(bytes, b))
        assertEquals(3, b.index.all().count { it.kind != VaultIndex.Kind.SECRET })
    }

    @Test fun wrongPassphraseChangesNothing() {
        val a = store(dirA)
        fill(a)
        val bytes = backup(a)
        val b = store(dirB)
        try { restore(bytes, b, pass = "mango rickshaw wednesday"); fail("opened") } catch (e: VaultBackup.WrongPassphrase) { }
        assertEquals(0, b.index.all().size)
        assertTrue(File(dirB, "data").list().isNullOrEmpty())
    }

    @Test fun aDamagedBackupWritesNothing() {
        val a = store(dirA)
        fill(a)
        val bytes = backup(a)
        for (at in listOf(bytes.size - 3, bytes.size / 2, bytes.size - 100_000)) {
            val bad = bytes.copyOf(); bad[at] = (bad[at].toInt() xor 0x10).toByte()
            val b = store(dirB)
            try { restore(bad, b); fail("damaged at $at restored") } catch (e: java.io.IOException) { }
            assertEquals(0, b.index.all().size)
            assertTrue(File(dirB, "data").list().isNullOrEmpty())
            assertTrue(!VaultBackup.stagingDir(dirB).exists())
        }
        // cut short
        val b = store(dirB)
        try { restore(bytes.copyOf(bytes.size - 20), b); fail("cut backup restored") } catch (e: VaultBackup.Damaged) { }
        assertEquals(0, b.index.all().size)
        // the header changed (the body is bound to it): a line added that the reader itself ignores
        val n = java.nio.ByteBuffer.wrap(bytes, 8, 4).int
        val h = String(bytes, 12, n, Charsets.UTF_8) + "note=changed" + nl
        val changed = ByteArrayOutputStream().also { o ->
            java.io.DataOutputStream(o).apply { write(bytes, 0, 8); writeInt(h.toByteArray().size); write(h.toByteArray()); write(bytes, 12 + n, bytes.size - 12 - n) }
        }.toByteArray()
        try { restore(changed, b); fail("changed header restored") } catch (e: java.io.IOException) { }
        assertEquals(0, b.index.all().size)
    }

    /** Minor 11: a part-written backup the save dialog's app would not delete is pointed out by name. */
    @Test fun aLeftoverPartialBackupIsPointedOut() {
        val left = VaultBackup.failedMessage(false, removed = false, name = "Myna-backup-2026-12-17.mynabackup")
        assertTrue(left, left.contains("Myna-backup-2026-12-17.mynabackup") && left.contains("delete"))
        assertTrue(!VaultBackup.failedMessage(false, removed = true, name = "x").contains("delete"))
        assertTrue(VaultBackup.failedMessage(true, removed = true, name = null).contains("fresh unlock"))
    }

    /** Minor 18: the clear header says nothing about what is inside (no date, no counts). */
    @Test fun theHeaderSaysNothingAboutTheContents() {
        val a = store(dirA)
        fill(a)
        val bytes = backup(a)
        val n = java.nio.ByteBuffer.wrap(bytes, 8, 4).int
        val h = String(bytes, 12, n, Charsets.UTF_8)
        for (w in listOf("created", "documents", "passwords", "2026")) assertTrue("$w in the header: $h", !h.contains(w))
        assertEquals(setOf("format", "kdf", "iterations", "salt", "chunk"), h.lines().filter { '=' in it }.map { it.substringBefore('=') }.toSet())
    }

    @Test fun aBackupFromANewerMynaIsRefusedPolitely() {
        val a = store(dirA)
        fill(a)
        val bytes = backup(a)
        val s = String(bytes, Charsets.ISO_8859_1)
        val at = s.indexOf("format=1")
        val newer = bytes.copyOf(); newer[at + 7] = '2'.code.toByte()
        try { restore(newer, store(dirB)); fail("newer format read") } catch (e: VaultBackup.TooNew) { }
        val magic = bytes.copyOf(); magic[7] = '2'.code.toByte()
        try { restore(magic, store(dirB)); fail("newer magic read") } catch (e: VaultBackup.TooNew) { }
    }

    @Test fun passphraseIsWipedAndStrengthIsSensible() {
        val a = store(dirA)
        fill(a)
        val pass = "mango rickshaw tuesday".toCharArray()
        VaultBackup.write(ByteArrayOutputStream(), pass, source(a), "2026-12-17", iterations = fast)
        assertTrue(pass.all { it == '\u0000' })
        assertEquals(0, VaultBackup.strength("short".toCharArray()))
        assertEquals(1, VaultBackup.strength("password12".toCharArray()))
        assertEquals(1, VaultBackup.strength("aaaaaaaaaaaa".toCharArray()))
        assertTrue(VaultBackup.strength("mango rickshaw tuesday kettle".toCharArray()) >= 4)
        assertTrue(VaultBackup.strength("Tr4in-at-9!x".toCharArray()) >= 2)
    }

    /** What the real key derivation costs: printed for the record (a slow phone core is roughly 3-6x a laptop core). */
    @Test fun pbkdf2Cost() {
        val t = System.nanoTime()
        VaultBackup.deriveKey("mango rickshaw tuesday".toCharArray(), ByteArray(16), VaultBackup.ITERATIONS)
        val ms = (System.nanoTime() - t) / 1_000_000
        println("PBKDF2-HMAC-SHA256 x ${VaultBackup.ITERATIONS}: $ms ms on this JVM core")
        assertTrue(ms > 0)
    }

    /** QA-device-3: restoring into the same Vault doubled every password (the dry pass could not read them, so none
     *  matched). Same name + username + value is a duplicate; one that can't be read now is not, until the restore's
     *  own unlock checks again ([VaultBackup.withoutDuplicates]). */
    @Test fun aPasswordAlreadyHereIsSkippedOnceItCanBeRead() {
        val sha = "ab".repeat(32)
        val inBackup = VaultIndex.Item("b1", VaultIndex.Kind.SECRET, "Gmail", "me")
        val other = VaultIndex.Item("b2", VaultIndex.Kind.SECRET, "Bank", "me")
        val doc = VaultIndex.Item("b3", VaultIndex.Kind.TEXT, "Note")
        val m = VaultBackup.Manifest(listOf(inBackup, other, doc), listOf(VaultBackup.Blob("b1", "s", 9, sha),
            VaultBackup.Blob("b2", "s", 9, "cd".repeat(32)), VaultBackup.Blob("b3", "p0", 100, "ef".repeat(32))))
        val here = listOf(VaultIndex.Item("h1", VaultIndex.Kind.SECRET, "Gmail", "me"), VaultIndex.Item("h2", VaultIndex.Kind.SECRET, "Bank", "you"))
        val readable = mapOf("h1" to sha, "h2" to "cd".repeat(32))
        assertTrue(VaultBackup.isDuplicateSecret(inBackup, m, here, readable::get))
        assertTrue(!VaultBackup.isDuplicateSecret(other, m, here, readable::get))          // another username
        assertTrue(!VaultBackup.isDuplicateSecret(inBackup, m, here) { null })            // can't be read now
        assertTrue(!VaultBackup.isDuplicateSecret(doc, m, here, readable::get))
        val p = VaultBackup.Preview(m, VaultBackup.Header(emptyMap(), ByteArray(0)), listOf(inBackup, other, doc), 2, 118)
        val q = VaultBackup.withoutDuplicates(p) { VaultBackup.isDuplicateSecret(it, m, here, readable::get) }
        assertEquals(listOf(other, doc), q.newItems)
        assertEquals(3, q.duplicates)
        assertEquals(109L, q.bytes)
        assertTrue(VaultBackup.withoutDuplicates(p) { false } === p)
    }
}
