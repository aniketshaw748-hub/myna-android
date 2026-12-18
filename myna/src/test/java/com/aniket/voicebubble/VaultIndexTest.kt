// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The vault's index: what is pinned, in which order, and what it refuses. Metadata only, on plain files. */
class VaultIndexTest {
    private lateinit var dir: File
    private lateinit var file: File

    @Before fun setUp() { dir = Files.createTempDirectory("vault").toFile(); file = File(dir, "index.txt") }
    @After fun tearDown() { dir.deleteRecursively() }

    @Test fun addedItemsSurviveAReload() {
        val a = VaultIndex(file)
        val img = a.add(VaultIndex.Kind.IMAGE, "Boarding pass", mime = "image/png", size = 1234, now = 10)!!
        val sec = a.add(VaultIndex.Kind.SECRET, "Wi-Fi\tat home", username = "me@example.com", now = 20)!!
        val b = VaultIndex(file)
        assertEquals(2, b.all().size)
        assertEquals(img, b.get(img.id))
        // a tab or newline in a name can't break the file: control characters become spaces
        assertEquals("Wi-Fi at home", b.get(sec.id)!!.label)
        assertEquals("me@example.com", b.get(sec.id)!!.username)
    }

    @Test fun newestPinComesFirst() {
        val idx = VaultIndex(file)
        val first = idx.add(VaultIndex.Kind.TEXT, "one", now = 1)!!
        val second = idx.add(VaultIndex.Kind.TEXT, "two", now = 2)!!
        assertEquals(listOf(second.id, first.id), idx.all().map { it.id })
    }

    @Test fun moveReordersWithinAKindAndPersists() {
        val idx = VaultIndex(file)
        val a = idx.add(VaultIndex.Kind.TEXT, "a")!!
        val b = idx.add(VaultIndex.Kind.TEXT, "b")!!
        val c = idx.add(VaultIndex.Kind.TEXT, "c")!!
        assertEquals(listOf("c", "b", "a"), idx.all().map { it.label })
        assertTrue(idx.move(a.id, -1))
        assertEquals(listOf("c", "a", "b"), VaultIndex(file).all().map { it.label })
        assertFalse(idx.move(c.id, -1))           // already first
        assertTrue(idx.move(c.id, +2))           // clamped to the end
        assertEquals(listOf("a", "b", "c"), VaultIndex(file).all().map { it.label })
        assertNotNull(idx.get(b.id))
    }

    @Test fun renameTouchRemove() {
        val idx = VaultIndex(file)
        val t = idx.add(VaultIndex.Kind.FILE, "scan.pdf", mime = "application/pdf", size = 99)!!
        assertTrue(idx.rename(t.id, "  Passport scan  "))
        assertEquals("Passport scan", idx.get(t.id)!!.label)
        assertTrue(idx.rename(t.id, "   "))       // an empty name keeps the old one
        assertEquals("Passport scan", idx.get(t.id)!!.label)
        assertTrue(idx.touch(t.id, now = 777))
        assertEquals(777L, VaultIndex(file).get(t.id)!!.lastUsed)
        assertEquals(t.id, idx.remove(t.id)!!.id)
        assertNull(VaultIndex(file).get(t.id))
        assertNull(idx.remove("deadbeefdeadbeef"))
    }

    @Test fun removeKindReturnsTheIds() {
        val idx = VaultIndex(file)
        val s1 = idx.add(VaultIndex.Kind.SECRET, "pin")!!
        val s2 = idx.add(VaultIndex.Kind.SECRET, "wifi")!!
        val keep = idx.add(VaultIndex.Kind.TEXT, "address")!!
        assertEquals(setOf(s1.id, s2.id), idx.removeKind(VaultIndex.Kind.SECRET).toSet())
        assertEquals(listOf(keep.id), VaultIndex(file).all().map { it.id })
    }

    @Test fun capsSayWhyInWords() {
        val idx = VaultIndex(file)
        assertNull(idx.whyNot(10, maxFile = 100, maxTotal = 1000))
        assertTrue(idx.whyNot(101, maxFile = 100, maxTotal = 1000)!!.startsWith("Too big"))
        idx.add(VaultIndex.Kind.FILE, "big", size = 950)
        assertTrue(idx.whyNot(60, maxFile = 100, maxTotal = 1000)!!.contains("full"))
        assertTrue(idx.whyNot(1, maxItems = 1)!!.contains("holds 1"))
    }

    @Test fun brokenOrForeignFilesStartEmpty() {
        file.writeText("something else\nx\ty\n")
        assertEquals(0, VaultIndex(file).all().size)
        file.writeText(VaultIndex.HEADER + "\nnot-hex\timg\ta\t\t\t1\t1\t1\t1\n0123456789abcdef\tzzz\ta\t\t\t1\t1\t1\t1\n")
        assertEquals(0, VaultIndex(file).all().size)      // bad id, unknown kind: skipped, no crash
    }

    @Test fun aBrokenIndexComesBackFromItsBackup() {
        val idx = VaultIndex(file)
        val a = idx.add(VaultIndex.Kind.TEXT, "address")!!
        val b = idx.add(VaultIndex.Kind.IMAGE, "ticket", mime = "image/png", size = 5)!!
        assertTrue(File(dir, "index.txt.bak").exists())
        file.writeText("garbage\u0000\n")                         // a bad write
        val again = VaultIndex(file)
        assertEquals(setOf(a.id, b.id), again.all().map { it.id }.toSet())
        assertEquals("ticket", again.get(b.id)!!.label)
        assertTrue(file.readText().startsWith(VaultIndex.HEADER))  // written whole again
        // the backup had every name, so the copy set aside is deleted (it could name since-deleted passwords)
        assertFalse(File(dir, "index.txt.broken").exists())
        file.delete()                                              // gone altogether: the backup still has them
        assertEquals(2, VaultIndex(file).all().size)
    }

    @Test fun indexAndBackupBrokenRebuildFromTheFilesOnDisk() {
        val png = "0123456789abcdef0123456789abcdef"
        val txt = "11111111222222223333333344444444"
        val pdf = "aaaaaaaabbbbbbbbccccccccdddddddd"
        val sec = "99999999888888887777777766666666"
        File(dir, "files").mkdirs(); File(dir, "secrets").mkdirs()
        File(dir, "files/$png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3))
        File(dir, "files/$txt").writeText("Flat 4, Park Street\nKolkata")
        File(dir, "files/$pdf").writeText("%PDF-1.7 something")
        File(dir, "files/not-an-id").writeText("x")
        File(dir, "secrets/$sec.bin").writeBytes(ByteArray(43) { 7 })
        File(dir, "secrets/lost").writeText("")
        file.writeText("broken"); File(dir, "index.txt.bak").writeText("also broken")
        val idx = VaultIndex(file) { VaultIndex.scan(dir) }
        val byId = idx.all().associateBy { it.id }
        assertEquals(setOf(png, txt, pdf, sec), byId.keys)
        assertEquals(VaultIndex.Kind.IMAGE, byId[png]!!.kind)
        assertEquals("image/png", byId[png]!!.mime)
        assertEquals(VaultIndex.Kind.TEXT, byId[txt]!!.kind)
        assertEquals(VaultIndex.Kind.FILE, byId[pdf]!!.kind)
        assertEquals("application/pdf", byId[pdf]!!.mime)
        assertEquals(VaultIndex.Kind.SECRET, byId[sec]!!.kind)
        assertEquals(4, VaultIndex(file).all().size)              // saved: a plain reload has them too
        // no backup had the names: the broken file stays aside, the only place they still are
        assertEquals("broken", File(dir, "index.txt.broken").readText())
    }

    @Test fun pinsNewerThanTheBackupAreFoundOnDisk() {
        val idx = VaultIndex(file)
        val a = idx.add(VaultIndex.Kind.TEXT, "kept")!!
        File(dir, "files").mkdirs()
        File(dir, "files/${a.id}").writeText("kept")
        val newer = "fedcba9876543210fedcba9876543210"
        File(dir, "files/$newer").writeText("newer text")
        file.writeText("broken")
        val again = VaultIndex(file) { VaultIndex.scan(dir) }
        assertEquals("kept", again.get(a.id)!!.label)              // the backup's name wins over "Recovered"
        assertEquals(VaultIndex.Kind.TEXT, again.get(newer)!!.kind)
        assertEquals(2, again.all().size)
    }

    @Test fun aBrokenIndexNeverThrowsEvenIfRecoveryDoes() {
        file.writeText("broken")
        val idx = VaultIndex(file) { throw IllegalStateException("disk") }
        assertEquals(0, idx.all().size)
        assertFalse(idx.available())                              // a failed scan is "can't read", not "empty"
        assertNull(idx.add(VaultIndex.Kind.TEXT, "x"))
        assertEquals("broken", file.readText())                   // nothing written over it
    }

    /** REVIEW-2 N-B1: an index that is there but can't be read must never look empty, be cached, or be written over. */
    @Test fun unreadableIsNotEmpty() {
        val idx = VaultIndex(file)
        val a = idx.add(VaultIndex.Kind.SECRET, "Bank", username = "me")!!
        val b = idx.add(VaultIndex.Kind.TEXT, "address")!!
        val bak = File(dir, "index.txt.bak")
        val saved = file.readBytes()
        // a file that is listed but can't be read (here: a folder in its place, which no platform can read as text)
        for (f in listOf(file, bak)) { f.delete(); f.mkdir() }
        val other = VaultIndex(file) { VaultIndex.scan(dir) }
        assertEquals(0, other.all().size)
        assertFalse(other.available())
        assertNull(other.get(a.id))
        assertNull(other.add(VaultIndex.Kind.TEXT, "new"))        // no write while unreadable
        assertNull(other.remove(a.id))
        assertFalse(other.rename(b.id, "x"))
        assertTrue(other.removeKind(VaultIndex.Kind.SECRET).isEmpty())
        assertTrue(other.whyNot(1)!!.contains("can't be read"))
        assertTrue(file.isDirectory && bak.isDirectory)           // nothing written over either
        // readable again: the same instance now sees everything (the empty list was never cached)
        for (f in listOf(file, bak)) { f.delete(); f.writeBytes(saved) }
        assertTrue(other.available())
        assertEquals(setOf(a.id, b.id), other.all().map { it.id }.toSet())
        assertNotNull(other.add(VaultIndex.Kind.TEXT, "new"))
        assertEquals(3, VaultIndex(file).all().size)
        assertEquals(3, VaultIndex(bak).all().size)
    }

    @Test fun aFolderThatCantBeListedIsNotEmpty() {
        val posix = runCatching { Files.getPosixFilePermissions(dir.toPath()) }.isSuccess
        org.junit.Assume.assumeTrue("needs a POSIX file system", posix)
        VaultIndex(file).add(VaultIndex.Kind.TEXT, "x")
        Files.setPosixFilePermissions(dir.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("---------"))
        try {
            org.junit.Assume.assumeTrue("running as root", dir.list() == null)
            val idx = VaultIndex(file) { VaultIndex.scan(dir) }
            assertEquals(0, idx.all().size)
            assertFalse(idx.available())
            assertNull(idx.add(VaultIndex.Kind.TEXT, "y"))
        } finally {
            Files.setPosixFilePermissions(dir.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))
        }
        assertEquals(1, VaultIndex(file).all().size)
    }

    @Test fun aBrandNewVaultIsEmptyAndWritable() {
        val fresh = File(dir, "vault/index.txt")                 // the folder does not exist yet
        val idx = VaultIndex(fresh) { VaultIndex.scan(fresh.parentFile) }
        assertTrue(idx.available())
        assertEquals(0, idx.all().size)
        assertNotNull(idx.add(VaultIndex.Kind.TEXT, "first"))
        assertEquals(1, VaultIndex(fresh).all().size)
    }

    /** REVIEW-2 minor 2: a backup older than the index (its write failed) is rewritten at load, so it can't resurrect deleted items. */
    @Test fun aStaleBackupIsBroughtInLineAtLoad() {
        val idx = VaultIndex(file)
        val keep = idx.add(VaultIndex.Kind.TEXT, "keep")!!
        val gone = idx.add(VaultIndex.Kind.SECRET, "deleted later")!!
        val bak = File(dir, "index.txt.bak")
        val stale = bak.readBytes()
        idx.remove(gone.id)
        bak.writeBytes(stale)                                     // as if the backup write after the remove failed
        assertEquals(listOf(keep.id), VaultIndex(file).all().map { it.id })
        file.writeText("broken")                                  // later the index breaks: the backup is used
        assertEquals(listOf(keep.id), VaultIndex(file).all().map { it.id })
    }

    @Test fun anIndexFromANewerVersionIsLeftAlone() {
        val newer = "myna-vault-index ${VaultIndex.VERSION + 1}\nwhatever the next version writes\n"
        file.writeText(newer)
        val idx = VaultIndex(file) { VaultIndex.scan(dir) }
        assertFalse(idx.available())
        assertNull(idx.add(VaultIndex.Kind.TEXT, "x"))
        assertEquals(newer, file.readText())
    }

    @Test fun indexFilesAreOwnerOnly() {
        val posix = runCatching { Files.getPosixFilePermissions(dir.toPath()) }.isSuccess
        org.junit.Assume.assumeTrue("needs a POSIX file system", posix)
        VaultIndex(file).add(VaultIndex.Kind.TEXT, "x")
        for (f in listOf(file, File(dir, "index.txt.bak"))) {
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(f.toPath())))
        }
        val loose = File(dir, "loose").apply { writeText("x") }
        Files.setPosixFilePermissions(loose.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"))
        VaultIndex.ownerOnly(loose)
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(loose.toPath())))
    }

    @Test fun noTemporaryFileLeftBehind() {
        VaultIndex(file).add(VaultIndex.Kind.TEXT, "x")
        assertFalse(File(dir, "index.txt.tmp").exists())
        assertTrue(file.readText().startsWith(VaultIndex.HEADER))
    }

    @Test fun indexNeverHoldsSecretValues() {
        // the index API has no place for a value; the line format has exactly sixteen fields (nine, and since 2.6.0
        // the Vault section's seven: category, pinned, pages, details, opened, ask, enc), none of them a secret's value
        val idx = VaultIndex(file)
        idx.add(VaultIndex.Kind.SECRET, "Bank", username = "u")
        val line = file.readLines()[1]
        assertEquals(16, line.split('\t').size)
        assertEquals(listOf("", "1", "", "", "0", "0", "0"), line.split('\t').drop(9))
    }
}
