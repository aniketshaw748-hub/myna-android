// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.Random
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** The chunked cipher every vault file and every backup uses: round trips, and every kind of tampering fails closed. */
class VaultStreamTest {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val chunk = 64                     // small chunks, so a few bytes make several (the format is the same)

    private fun bytes(n: Int) = ByteArray(n).also { Random(n.toLong()).nextBytes(it) }
    private fun seal(p: ByteArray, ctx: String = "a1b2c3d4/p0") = VaultStream.seal(key, ctx, p, chunk)
    private fun open(s: ByteArray, ctx: String = "a1b2c3d4/p0") = VaultStream.open(key, ctx, s)

    private fun fails(what: String, block: () -> Unit) {
        try { block(); fail("$what: opened") } catch (e: VaultStream.Tampered) { /* closed */ }
    }

    @Test fun roundTrips() {
        for (n in listOf(0, 1, chunk - 1, chunk, chunk + 1, 3 * chunk, 3 * chunk + 17)) {
            val p = bytes(n)
            val s = seal(p)
            assertArrayEquals("$n bytes", p, open(s))
            val full = (n + chunk - 1) / chunk
            val chunks = if (n == 0) 1 else if (n % chunk == 0) full else full
            assertEquals("$n bytes: size", VaultStream.HEADER + n + VaultStream.TAG * maxOf(chunks, 1), s.size)
        }
    }

    @Test fun emptyFileIsOneFinalChunk() {
        val s = seal(ByteArray(0))
        assertEquals(VaultStream.HEADER + VaultStream.TAG, s.size)
        assertEquals(0, open(s).size)
    }

    @Test fun realChunkSizeStreams() {
        val p = bytes(VaultStream.CHUNK * 2 + 5)
        val out = java.io.ByteArrayOutputStream()
        assertEquals(p.size.toLong(), VaultStream.encrypt(key, "x", ByteArrayInputStream(p), out))
        assertArrayEquals(p, VaultStream.Decryptor(key, "x", ByteArrayInputStream(out.toByteArray())).use { it.readBytes() })
    }

    @Test fun truncationFails() {
        val s = seal(bytes(3 * chunk + 10))
        fails("cut inside a chunk") { open(s.copyOf(s.size - 5)) }
        // cut exactly at a chunk edge: the chunk now last was sealed as "not last"
        fails("cut at a chunk edge") { open(s.copyOf(VaultStream.HEADER + 2 * (chunk + VaultStream.TAG))) }
        fails("header only") { open(s.copyOf(VaultStream.HEADER)) }
        fails("short header") { open(s.copyOf(5)) }
        // exactly one full chunk sealed: dropping it leaves only the header
        val one = seal(bytes(chunk))
        fails("one chunk, cut") { open(one.copyOf(one.size - 1)) }
    }

    @Test fun swappedChunksFail() {
        val s = seal(bytes(3 * chunk + 10))
        val c = chunk + VaultStream.TAG
        val a = VaultStream.HEADER
        val swapped = s.copyOf()
        System.arraycopy(s, a, swapped, a + c, c)
        System.arraycopy(s, a + c, swapped, a, c)
        fails("swapped") { open(swapped) }
        val repeated = s.copyOf()
        System.arraycopy(s, a, repeated, a + c, c)
        fails("repeated") { open(repeated) }
    }

    @Test fun aChunkFromAnotherFileFails() {
        val p = bytes(2 * chunk)
        val s1 = seal(p)
        val s2 = seal(p)                         // same content, same id: another random prefix
        val mixed = s1.copyOf()
        System.arraycopy(s2, VaultStream.HEADER, mixed, VaultStream.HEADER, chunk + VaultStream.TAG)
        fails("chunk from another file") { open(mixed) }
        fails("file of another item") { open(s1, "ffff0000/p0") }
        fails("another page") { open(s1, "a1b2c3d4/p1") }
    }

    @Test fun flippedBitsFail() {
        val s = seal(bytes(2 * chunk + 3))
        for (i in listOf(0, 4, 6, 9, VaultStream.HEADER, VaultStream.HEADER + 5, s.size - 1)) {
            val t = s.copyOf(); t[i] = (t[i].toInt() xor 0x01).toByte()
            fails("bit at $i") { open(t) }
        }
    }

    @Test fun wrongKeyFails() {
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val s = seal(bytes(10))
        fails("wrong key") { VaultStream.open(other, "a1b2c3d4/p0", s) }
    }

    // ---- minor 3: a key per file (version 2), version 1 still read ---------------------------

    /** Chunk 0 of [s] decrypted directly under [k] with the stream's nonce and associated data. */
    private fun chunk0Under(k: SecretKey, s: ByteArray, header: Int, ctx: String, last: Boolean): ByteArray {
        val nonce = java.nio.ByteBuffer.allocate(12).put(s, 9, 7).putInt(0).put(if (last) 1 else 0).array()
        val c = ctx.toByteArray()
        val aad = java.nio.ByteBuffer.allocate(header + 4 + c.size + 5).put(s, 0, header).putInt(c.size).put(c).putInt(0)
            .put(if (last) 1 else 0).array()
        return javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").run {
            init(javax.crypto.Cipher.DECRYPT_MODE, k, javax.crypto.spec.GCMParameterSpec(128, nonce))
            updateAAD(aad)
            doFinal(s, header, s.size - header)
        }
    }

    @Test fun everyFileHasItsOwnKey() {
        val p = bytes(20)
        val s = seal(p)
        assertEquals(2, s[4].toInt())
        assertEquals(VaultStream.HEADER, 25)
        // the data key itself does not open it: only the file's own key (HKDF of it with the file's salt) does
        try { chunk0Under(key, s, VaultStream.HEADER, "a1b2c3d4/p0", true); fail("a version-2 file opened under the data key") }
        catch (e: javax.crypto.AEADBadTagException) { }
        val own = VaultStream.fileKey(key, s.copyOfRange(9, 25))
        assertArrayEquals(p, chunk0Under(own, s, VaultStream.HEADER, "a1b2c3d4/p0", true))
        // two files: two salts, two keys
        val t = seal(p)
        assertTrue(!s.copyOfRange(9, 25).contentEquals(t.copyOfRange(9, 25)))
        assertTrue(!own.encoded.contentEquals(VaultStream.fileKey(key, t.copyOfRange(9, 25)).encoded))
    }

    @Test fun versionOneFilesStillOpen() {
        val p = bytes(3 * chunk + 5)
        val out = java.io.ByteArrayOutputStream()
        VaultStream.Encryptor(key, "a1b2c3d4/p0", out, chunk, VaultStream.V1).use { it.write(p) }
        val v1 = out.toByteArray()
        assertEquals(1, v1[4].toInt())
        assertEquals(VaultStream.HEADER_V1 + p.size + 4 * VaultStream.TAG, v1.size)
        assertArrayEquals(p, open(v1))
        assertTrue(VaultStream.looksSealed(v1))
        // claiming the other version breaks it
        val wrong = v1.copyOf(); wrong[4] = 2
        fails("v1 read as v2") { open(wrong) }
        val s = seal(p); s[4] = 1
        fails("v2 read as v1") { open(s) }
    }

    @Test fun nothingUnverifiedIsReturned() {
        // the first chunk is fine, the second is damaged: reading stops with an error after the first chunk's bytes
        val p = bytes(2 * chunk)
        val s = seal(p)
        s[s.size - 3] = (s[s.size - 3].toInt() xor 0x40).toByte()
        val d = VaultStream.Decryptor(key, "a1b2c3d4/p0", ByteArrayInputStream(s))
        val got = java.io.ByteArrayOutputStream()
        try { d.copyTo(got); fail("read past damage") } catch (e: VaultStream.Tampered) { }
        assertTrue(got.size() <= chunk)
        assertArrayEquals(p.copyOf(got.size()), got.toByteArray())
    }
}
