// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** The sealed vault on disk: the index sealed with its .bak recovery, the paste gate at the decrypt call, the migration. */
class VaultStoreTest {
    private val dir: File = Files.createTempDirectory("vaultstore").toFile()

    /** A software file key, as VaultFileKey keeps it (dek.bin marks that one exists). */
    class SoftKeys(private val dir: File) : VaultKeys {
        var key: SecretKey? = null
        var gone = false
        var busy = false                       // the Keystore answering "busy" / a system error: not gone
        val setAside = mutableListOf<File>()
        override fun fileKey(create: Boolean): SecretKey {
            if (busy) throw VaultIndex.Unavailable()
            if (gone) throw VaultCrypto.KeyGone()
            key?.let { return it }
            if (!create && File(dir, "dek.bin").exists()) throw VaultCrypto.KeyGone()
            if (!create) throw VaultCrypto.KeyGone()
            return KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it; dir.mkdirs(); File(dir, "dek.bin").writeText("k") }
        }
        override fun exists() = File(dir, "dek.bin").exists()
        override fun setAside(into: File) {
            into.mkdirs(); File(dir, "dek.bin").renameTo(File(into, "dek.bin")); File(into, "dek.alias").writeText("old")
            key = null; gone = false; setAside += into
        }
        override fun dropSetAside(from: File) {}
    }

    private val keys = SoftKeys(dir)
    private var unlocked = false
    private var session = false
    private var clock = 1_000_000L
    private fun store() = VaultStore(dir, keys, { unlocked }, { session }, { clock })

    @After fun clean() { dir.deleteRecursively() }

    private fun addDoc(s: VaultStore, label: String, bytes: ByteArray, ask: Boolean = false, category: String = "other"): VaultIndex.Item {
        val id = VaultIndex.newId()
        val sealed = s.sealBytes(s.pageFile(id, 0), bytes)
        val item = VaultIndex.Item(id, VaultIndex.Kind.FILE, label, mime = "application/pdf", size = sealed.size, category = category,
            pages = listOf(VaultIndex.Page("application/pdf", sealed.size, sealed.hash)), askPaste = ask, enc = 1)
        assertTrue(s.index.putAll(listOf(item)))
        return s.index.get(id)!!
    }

    @Test fun theIndexIsSealedAndSurvivesAReload() {
        val s = store()
        val a = addDoc(s, "Aadhaar card", "%PDF-1.4 aadhaar".toByteArray(), ask = true, category = "ids")
        s.index.edit(a.id) { it.copy(details = listOf(VaultIndex.Detail("Number", "1234 5678 9012"))) }
        val raw = File(dir, "index.bin").readBytes()
        assertTrue(VaultStream.looksSealed(raw))
        assertFalse(String(raw, Charsets.ISO_8859_1).contains("Aadhaar"))
        assertFalse(String(raw, Charsets.ISO_8859_1).contains("1234"))
        val again = store().index.get(a.id)!!
        assertEquals("Aadhaar card", again.label)
        assertEquals("ids", again.category)
        assertTrue(again.askPaste)
        assertEquals("1234 5678 9012", again.details.single().value)
        assertEquals(1, again.enc)
        assertEquals(a.pages, again.pages)
    }

    @Test fun aBrokenSealedIndexComesBackFromItsBak() {
        val s = store()
        val a = addDoc(s, "PAN card", "%PDF pan".toByteArray())
        val bytes = File(dir, "index.bin").readBytes()
        bytes[bytes.size - 2] = (bytes[bytes.size - 2].toInt() xor 1).toByte()
        File(dir, "index.bin").writeBytes(bytes)                    // tampered: broken, not readable
        assertEquals(listOf(a.id), store().index.all().map { it.id })
        assertTrue(VaultStream.looksSealed(File(dir, "index.bin").readBytes()))
    }

    @Test fun bothIndexesBrokenRecoversFromTheSealedFiles() {
        val s = store()
        val a = addDoc(s, "Marksheet", "%PDF-1.7 marks".toByteArray())
        File(dir, "index.bin").writeText("junk"); File(dir, "index.bin.bak").writeText("junk")
        val back = store().index.all()
        assertEquals(listOf(a.id), back.map { it.id })
        assertEquals("application/pdf", back[0].mime)
        assertEquals(a.pages[0].hash, back[0].pages[0].hash)
    }

    @Test fun aLostKeyIsUnavailableNeverEmpty() {
        val s = store()
        addDoc(s, "Passport", "%PDF passport".toByteArray())
        keys.gone = true
        val again = store()
        assertFalse(again.index.available())
        assertNull(again.index.add(VaultIndex.Kind.TEXT, "x"))
        assertTrue(again.keyLost())
        assertTrue(File(dir, "index.bin").exists())                // nothing written over
    }

    @Test fun pasteGateIsEnforcedAtTheDecrypt() {
        val s = store()
        val open = addDoc(s, "Resume", "%PDF resume".toByteArray())
        val asked = addDoc(s, "Aadhaar", "%PDF aadhaar".toByteArray(), ask = true)
        assertArrayEquals("%PDF resume".toByteArray(), s.openForPaste(open.id).use { it.readBytes() })
        try { s.openForPaste(asked.id); fail("gated item decrypted") } catch (e: VaultStore.Gated) { }
        assertNull(s.thumbForKeyboard(asked.id))
        assertFalse(s.release(asked.id))                           // no unlock: no release either
        try { s.openForPaste(asked.id); fail("gated after a refused release") } catch (e: VaultStore.Gated) { }
        unlocked = true
        assertTrue(s.release(asked.id))
        unlocked = false
        clock += VaultStore.RELEASE_MS - 1
        assertArrayEquals("%PDF aadhaar".toByteArray(), s.openForPaste(asked.id).use { it.readBytes() })  // the app reading the grant
        try { s.openForPaste(asked.id); fail("a release opened twice") } catch (e: VaultStore.Gated) { }
        unlocked = true; assertTrue(s.release(asked.id)); unlocked = false
        clock += VaultStore.RELEASE_MS + 1
        try { s.openForPaste(asked.id); fail("release outlived its window") } catch (e: VaultStore.Gated) { }
        // the app's own screens need the section open
        try { s.openForApp(open.id); fail("app read while locked") } catch (e: VaultStore.Gated) { }
        session = true
        assertArrayEquals("%PDF aadhaar".toByteArray(), s.openForApp(asked.id).use { it.readBytes() })
    }

    /** M6: an app that was granted a gated document earlier can't read it again because of an unrelated unlock. */
    @Test fun anUnlockForSomethingElseReleasesNothing() {
        val s = store()
        val aadhaar = addDoc(s, "Aadhaar", "%PDF aadhaar".toByteArray(), ask = true)
        val pan = addDoc(s, "PAN", "%PDF pan".toByteArray(), ask = true)
        unlocked = true                                            // a password pasted somewhere else, 28 s fresh
        try { s.openForPaste(aadhaar.id); fail("a fresh unlock alone opened it") } catch (e: VaultStore.Gated) { }
        session = true                                             // the Vault tab open
        try { s.openForPaste(aadhaar.id); fail("the open tab alone opened it") } catch (e: VaultStore.Gated) { }
        assertTrue(s.release(pan.id))                              // the user pastes the PAN
        try { s.openForPaste(aadhaar.id); fail("the PAN's release opened the Aadhaar") } catch (e: VaultStore.Gated) { }
        try { s.openForPaste(pan.id, 1); fail("a release for page 1 of 1 opened another page") } catch (e: Exception) { }
        assertArrayEquals("%PDF pan".toByteArray(), s.openForPaste(pan.id).use { it.readBytes() })
        // a converted picture and a detail are their own targets
        assertTrue(s.release(aadhaar.id, VaultStore.CONVERTED))
        try { s.openForPaste(aadhaar.id); fail("the conversion's release opened the page") } catch (e: VaultStore.Gated) { }
        assertArrayEquals("%PDF aadhaar".toByteArray(), s.openForPaste(aadhaar.id, 0, VaultStore.CONVERTED).use { it.readBytes() })
        s.index.edit(aadhaar.id) { it.copy(details = listOf(VaultIndex.Detail("Number", "1234 5678 9012"))) }
        assertNull(s.detailForPaste(aadhaar.id, 0))
        assertTrue(s.release(aadhaar.id, VaultStore.detail(0)))
        assertEquals("1234 5678 9012", s.detailForPaste(aadhaar.id, 0))
        assertNull(s.detailForPaste(aadhaar.id, 0))                // once
        // the share sheet's preview looks without using the release up; the picked app still gets its one open
        assertTrue(s.release(aadhaar.id))
        s.openForPaste(aadhaar.id, consume = false).use { it.readBytes() }
        assertArrayEquals("%PDF aadhaar".toByteArray(), s.openForPaste(aadhaar.id).use { it.readBytes() })
        try { s.openForPaste(aadhaar.id, consume = false); fail("a peek after the release was used") } catch (e: VaultStore.Gated) { }
        // the lock drops what was not used
        assertTrue(s.release(aadhaar.id)); s.dropReleases()
        try { s.openForPaste(aadhaar.id); fail("a release outlived the lock") } catch (e: VaultStore.Gated) { }
        // items without the gate paste as before
        val resume = addDoc(s, "Resume", "%PDF r".toByteArray())
        unlocked = false; session = false
        assertArrayEquals("%PDF r".toByteArray(), s.openForPaste(resume.id).use { it.readBytes() })
        assertArrayEquals("%PDF r".toByteArray(), s.openForPaste(resume.id).use { it.readBytes() })
    }

    /** M4 + minor 2: the keyboard gets no picture and no detail value of a gated item, unlocked or not. */
    @Test fun theKeyboardGetsNothingOfAGatedItemToShow() {
        val s = store()
        val id = addDoc(s, "Passport", "%PDF passport".toByteArray(), ask = true).id
        val open = addDoc(s, "Resume", "%PDF resume".toByteArray()).id
        s.sealBytes(s.thumbFile(id), "jpeg of the passport".toByteArray())
        s.sealBytes(s.thumbFile(open), "jpeg of the resume".toByteArray())
        s.index.edit(id) { it.copy(details = listOf(VaultIndex.Detail("Aadhaar", "1234 5678 9012"), VaultIndex.Detail("Passport no", "Z1234567"))) }
        s.index.edit(open) { it.copy(details = listOf(VaultIndex.Detail("Email", "a@b.in"))) }
        unlocked = true; session = true                             // even right after an unlock, with the tab open
        assertNull(s.thumbForKeyboard(id))
        assertArrayEquals("jpeg of the resume".toByteArray(), s.thumbForKeyboard(open))
        val listed = s.forKeyboard(s.index.all())
        val gated = listed.first { it.id == id }
        assertEquals(listOf("", ""), gated.details.map { it.value })
        assertEquals(listOf("Aadhaar", "Passport no"), gated.details.map { it.label })
        assertEquals("XXXX XXXX 9012", gated.details[0].masked)
        assertNull(gated.details[1].masked)
        assertEquals("a@b.in", listed.first { it.id == open }.details.single().value)
        assertEquals("Z1234567", s.index.get(id)!!.details[1].value)     // the vault itself keeps it
    }

    /** Minor 10: a killed restore's staging and orphan password files go at the next start; nothing listed does. */
    @Test fun aKilledRestoreLeavesNothingBehind() {
        val s = store()
        addDoc(s, "Passport", "%PDF p".toByteArray())
        val listed = s.index.add(VaultIndex.Kind.SECRET, "Wi-Fi")!!
        File(dir, "secrets").mkdirs()
        val keep = File(dir, "secrets/${listed.id}.bin").apply { writeBytes(byteArrayOf(1)) }
        val orphan = File(dir, "secrets/0123456789abcdef.bin").apply { writeBytes(byteArrayOf(2)); setLastModified(clock - VaultStore.ORPHAN_MS - 1) }
        val fresh = File(dir, "secrets/fedcba9876543210.bin").apply { writeBytes(byteArrayOf(3)); setLastModified(clock - 1000) }
        val staged = File(VaultBackup.stagingDir(dir), "abcdef0123456789/p0").apply { parentFile.mkdirs(); writeText("sealed bytes") }
        store().cleanLeftovers()
        assertFalse(staged.exists()); assertFalse(VaultBackup.stagingDir(dir).exists())
        assertFalse("an orphan password stayed (a later recovery would list it)", orphan.exists())
        assertTrue(keep.exists())
        assertTrue("a password being saved right now was taken", fresh.exists())
    }

    // ---- migration ------------------------------------------------------------------------

    /** An older version's vault: plain index.txt, files/<id>, thumbs/<id>.jpg, out/. */
    private fun oldVault(): List<VaultIndex.Item> {
        val old = VaultIndex(File(dir, "index.txt"))
        val a = old.add(VaultIndex.Kind.IMAGE, "Aadhaar card", mime = "image/png", size = 12)!!
        val b = old.add(VaultIndex.Kind.TEXT, "UPI id", mime = "text/plain", size = 17)!!
        val c = old.add(VaultIndex.Kind.FILE, "Fee receipt", mime = "application/pdf", size = 13)!!
        val p = old.add(VaultIndex.Kind.SECRET, "Wi-Fi", username = "home")!!
        File(dir, "files").mkdirs()
        File(dir, "files/${a.id}").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4))
        File(dir, "files/${b.id}").writeText("kabir@okbank")
        File(dir, "files/${c.id}").writeText("%PDF-1.4 fees")
        File(dir, "thumbs").mkdirs(); File(dir, "thumbs/${a.id}.jpg").writeText("thumb")
        File(dir, "out").mkdirs(); File(dir, "out/${a.id}.jpg").writeText("conv")
        File(dir, "secrets").mkdirs(); File(dir, "secrets/${p.id}.bin").writeBytes(byteArrayOf(1, 2, 3))
        return listOf(a, b, c, p)
    }

    private fun assertMigrated(items: List<VaultIndex.Item>) {
        val s = store()
        session = true
        assertFalse(File(dir, "index.txt").exists())
        assertFalse(File(dir, "index.txt.bak").exists())
        assertFalse(File(dir, "out").exists())
        for (it in items.filter { it.kind != VaultIndex.Kind.SECRET }) {
            assertFalse("${it.label}: plain file left", File(dir, "files/${it.id}").exists())
            assertFalse(File(dir, "thumbs/${it.id}.jpg").exists())
            val now = s.index.get(it.id)!!
            assertEquals(1, now.enc)
            assertEquals(1, now.pages.size)
            assertTrue(VaultStream.looksSealed(s.pageFile(it.id, 0).readBytes()))
        }
        assertEquals("kabir@okbank", String(s.openForApp(items[1].id).use { it.readBytes() }))
        assertEquals("ids", s.index.get(items[0].id)!!.category)          // guessed from the name
        assertTrue(s.index.get(items[0].id)!!.askPaste)                   // an ID asks before pasting
        assertFalse(s.index.get(items[1].id)!!.askPaste)
        assertEquals("edu", s.index.get(items[2].id)!!.category)
        assertTrue(s.index.get(items[0].id)!!.pinned)
        assertEquals("home", s.index.get(items[3].id)!!.username)          // passwords stay as they were
        assertTrue(File(dir, "secrets/${items[3].id}.bin").exists())
    }

    @Test fun migrationSealsEverything() {
        val items = oldVault()
        assertTrue(store().migrate())
        assertMigrated(items)
        assertTrue(store().migrate())                                       // again: nothing to do, nothing breaks
        assertMigrated(items)
    }

    @Test fun anInterruptedMigrationResumes() {
        val items = oldVault()
        // killed after the index was sealed and one file was sealed, before the index recorded it
        val s = store()
        val text = VaultIndex.render(VaultIndex(File(dir, "index.txt")).all().map {
            val c = if (it.kind == VaultIndex.Kind.SECRET) "" else VaultCategory.guess(it.label).code
            it.copy(category = c, askPaste = c == "ids") })
        VaultStore.writeWhole(File(dir, "index.bin.bak"), VaultStream.seal(s.key(), VaultStore.INDEX_CTX, text))
        VaultStore.writeWhole(File(dir, "index.bin"), VaultStream.seal(s.key(), VaultStore.INDEX_CTX, text))
        s.sealBytes(s.pageFile(items[1].id, 0), File(dir, "files/${items[1].id}").readBytes())
        File(dir, "files/${items[1].id}").delete()                           // and the old file already gone
        File(dir, "data/${items[0].id}").mkdirs(); File(dir, "data/${items[0].id}/p0.part").writeText("half")  // a half-written one
        assertTrue(store().migrate())
        assertMigrated(items)
        assertFalse(File(dir, "data/${items[0].id}/p0.part").exists())
    }

    @Test fun aMigrationKilledBeforeTheIndexWasSealedStartsOver() {
        val items = oldVault()
        File(dir, "index.bin.tmp").writeText("half an index")              // the sealed index never got its name
        assertTrue(store().migrate())
        assertMigrated(items)
    }

    @Test fun theKeyboardReadingBeforeTheMigrationLosesNoNames() {
        val items = oldVault()
        val early = store()
        assertFalse(early.index.available())                               // not rebuilt from the files
        assertEquals(0, early.index.all().size)
        assertFalse(File(dir, "index.bin").exists())
        assertTrue(store().migrate())
        assertEquals("Aadhaar card", store().index.get(items[0].id)!!.label)
        assertMigrated(items)
    }

    // ---- M1: no plaintext of the old layout survives, wherever a kill happened ----------

    private fun plainLeft(): List<String> = listOf("files", "thumbs", "out").flatMap { d ->
        File(dir, d).walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).path }.toList()
    } + listOf("index.txt", "index.txt.bak", "index.txt.broken", "index.txt.tmp").filter { File(dir, it).exists() }

    @Test fun killedBetweenTheFileWipeAndTheThumbnailWipe() {
        val items = oldVault()
        assertTrue(store().migrate())
        File(dir, "thumbs").mkdirs(); File(dir, "thumbs/${items[0].id}.jpg").writeText("plain ID thumbnail")   // the kill left it
        File(dir, "out").mkdirs(); File(dir, "out/${items[0].id}.png").writeText("plain conversion")
        assertTrue(store().migrate())                                       // the next start
        assertEquals(emptyList<String>(), plainLeft())
    }

    @Test fun partialsOrphansAndUnlistedFilesGo() {
        val items = oldVault()
        File(dir, "files/${items[2].id}.part").writeText("%PDF half a plain copy")         // the older pin flow's partial
        File(dir, "files/0123456789abcdef").writeText("a plain file the old index never listed")
        File(dir, "files/not-an-id.tmp").writeText("plain")
        File(dir, "thumbs/fedcba9876543210.jpg").writeText("thumb of an entry without its file")
        File(dir, "index.txt.broken").writeText("myna-vault-index 1\nold names")
        File(dir, "index.txt.tmp").writeText("half an old index")
        assertTrue(store().migrate())
        assertEquals(emptyList<String>(), plainLeft())
        assertMigrated(items)
    }

    @Test fun anEntryWhoseSealedCopyDidNotOpenLeavesNoThumbnail() {
        val items = oldVault()
        val s = store()
        val text = VaultIndex.render(VaultIndex(File(dir, "index.txt")).all())
        VaultStore.writeWhole(File(dir, "index.bin"), VaultStream.seal(s.key(), VaultStore.INDEX_CTX, text))
        VaultStore.writeWhole(File(dir, "index.bin.bak"), VaultStream.seal(s.key(), VaultStore.INDEX_CTX, text))
        // killed after its plain file went, with a sealed copy that does not open, and its plain thumbnail still there
        File(dir, "files/${items[0].id}").delete()
        File(dir, "data/${items[0].id}").mkdirs(); File(dir, "data/${items[0].id}/p0").writeText("not sealed")
        assertTrue(store().migrate())
        assertEquals(emptyList<String>(), plainLeft())
    }

    @Test fun nothingIsSweptWhileAListedPlainFileStillWaits() {
        val items = oldVault()
        val s = store()
        val text = VaultIndex.render(VaultIndex(File(dir, "index.txt")).all())
        VaultStore.writeWhole(File(dir, "index.bin"), VaultStream.seal(s.key(), VaultStore.INDEX_CTX, text))
        VaultStore.writeWhole(File(dir, "index.bin.bak"), VaultStream.seal(s.key(), VaultStore.INDEX_CTX, text))
        // this one can't be sealed now (its .part path is taken by a folder): the sealing throws
        val block = File(dir, "data/${items[1].id}/p0.part").apply { mkdirs() }
        File(block, "x").writeText("x")
        File(dir, "thumbs/${items[2].id}.jpg").writeText("thumb")
        try { store().migrate(); fail("sealed through a folder") } catch (e: Exception) { }
        assertTrue(File(dir, "files/${items[1].id}").exists())             // its only copy is kept
        assertTrue(File(dir, "thumbs").exists())                           // and nothing was swept yet
        block.deleteRecursively()
        assertTrue(store().migrate())                                       // the next start finishes
        assertEquals(emptyList<String>(), plainLeft())
    }

    @Test fun migrationWaitsWhileTheOldIndexCantBeRead() {
        val items = oldVault()
        File(dir, "index.txt").writeText("myna-vault-index 9\nfrom the future\n")
        assertFalse(store().migrate())
        assertTrue(File(dir, "files/${items[0].id}").exists())             // nothing touched
        assertFalse(File(dir, "index.bin").exists())
    }

    // ---- B1: a lost key never costs a document ------------------------------------------

    @Test fun aBusyKeystoreIsNotALostKey() {
        val s = store()
        addDoc(s, "Passport", "%PDF p".toByteArray())
        keys.key = null; keys.busy = true                           // a new process, the Keystore busy
        val again = store()
        assertEquals(VaultStore.KeyState.UNAVAILABLE, again.keyState())
        assertFalse(again.keyLost())
        assertFalse(again.index.available())                        // nothing shown as empty, nothing written
        keys.busy = false; keys.gone = true
        assertEquals(VaultStore.KeyState.GONE, store().keyState())
    }

    @Test fun aLostKeyIsSetAsideIntactNeverDeleted() {
        val vaultDir = File(dir, "vault").apply { mkdirs() }
        val k = SoftKeys(vaultDir)
        fun st() = VaultStore(vaultDir, k, { false }, { true }, { clock })
        val s = st()
        val a = addDoc(s, "Passport", "%PDF passport".toByteArray())
        File(vaultDir, "secrets").mkdirs(); File(vaultDir, "secrets/abcdef0123456789.bin").writeBytes(byteArrayOf(9, 9))
        val sealedPage = s.pageFile(a.id, 0).readBytes()
        val sealedIndex = File(vaultDir, "index.bin").readBytes()
        k.gone = true
        assertEquals(VaultStore.KeyState.GONE, st().keyState())
        val aside = st().setAside(at = 1_765_000_000_000L)
        // every byte of the unreadable vault is still on the phone, in the dated folder next to vault/
        assertTrue(aside.name.startsWith(VaultStore.SET_ASIDE))
        assertEquals(dir, aside.parentFile)
        assertArrayEquals(sealedPage, File(aside, "data/${a.id}/p0").readBytes())
        assertArrayEquals(sealedIndex, File(aside, "index.bin").readBytes())
        assertTrue(File(aside, "index.bin.bak").isFile)
        assertTrue(File(aside, "dek.bin").isFile)
        assertTrue(File(aside, "dek.alias").isFile)
        // a fresh vault: readable, empty but for the password found on disk (its name was in the unreadable index)
        val fresh = st()
        assertEquals(VaultStore.KeyState.OK, fresh.keyState())
        assertEquals(listOf("Recovered password"), fresh.index.all().map { it.label })
        assertTrue(File(vaultDir, "secrets/abcdef0123456789.bin").isFile)
        assertNotNull(addDoc(fresh, "New", "%PDF n".toByteArray()))
        // still there after any number of starts; gone only through the user's own delete
        assertEquals(listOf(aside), st().setAsideCopies())
        assertTrue(st().deleteSetAside(aside))
        assertFalse(aside.exists())
        assertTrue(st().setAsideCopies().isEmpty())
        // never anything else
        assertFalse(st().deleteSetAside(vaultDir))
        assertTrue(vaultDir.isDirectory)
    }
}
