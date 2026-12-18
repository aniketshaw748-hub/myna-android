// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Every stored vault file (pictures, PDFs, extra pages, thumbnails, rendered PDF pages, the index) and the body of a
 * backup: AES-256-GCM in chunks, so a 25 MB file is encrypted and decrypted as a stream and never sits decrypted on
 * disk. Pure JVM (VaultStreamTest).
 *
 *     header  "MYNV" | version 2 | chunk size (4 bytes, big-endian) | file salt (16 random bytes)       = 25 bytes
 *     chunk i ciphertext of up to chunk-size bytes + 16-byte tag; every chunk but the last is full
 *
 * Version 2 (REVIEW-4 minor 3): each file is sealed under its own key, HKDF-SHA256(the given key, the file's salt,
 * "myna-vault|file|2"), so the random-nonce bound no longer adds up across every file and every re-seal of the index
 * under the one data key (version 1 used the data key itself with a 7-byte random nonce prefix: about 6,000 seals to
 * NIST's 2^-32). Version 1 files (`"MYNV" | 1 | chunk size | 7-byte prefix`, 16 bytes) are still read; every write is
 * version 2, so files move over as they are rewritten (the index on its next save).
 *
 * Chunk i's nonce is the header's 7 bytes after the chunk size (v1: the random prefix; v2: the start of the salt) | i
 * (4 bytes) | final flag (1 byte: 1 on the last chunk). Its associated data is the whole
 * header, the context (which file this is: "<item id>/p0", "index"...), i and the final flag. So a chunk can't be
 * moved, dropped, repeated, cut short, marked last early (a truncation at a chunk edge fails: that chunk was sealed
 * as "not last"), or swapped in from another file (another prefix, another context). An empty file is one final chunk
 * holding only its tag. Any failure is [Tampered]: decryption fails closed and never returns unverified bytes.
 */
object VaultStream {
    const val MAGIC = "MYNV"
    const val VERSION: Byte = 2
    const val V1: Byte = 1
    const val CHUNK = 64 * 1024
    /** The header of what is written now (version 2); [HEADER_V1] for the older files still read. */
    const val HEADER = 25
    const val HEADER_V1 = 16
    const val TAG = 16
    private const val PREFIX = 7
    private const val SALT = 16
    private val INFO = "myna-vault|file|2".toByteArray(Charsets.US_ASCII)

    /** The file's own key (version 2): HKDF-SHA256 of [key]'s bytes with the file's [salt]. */
    internal fun fileKey(key: SecretKey, salt: ByteArray): SecretKey {
        val ikm = key.encoded ?: throw Tampered("key")
        try {
            val prk = javax.crypto.Mac.getInstance("HmacSHA256").run { init(javax.crypto.spec.SecretKeySpec(salt, "HmacSHA256")); doFinal(ikm) }
            try {
                val okm = javax.crypto.Mac.getInstance("HmacSHA256").run {
                    init(javax.crypto.spec.SecretKeySpec(prk, "HmacSHA256")); update(INFO); update(1); doFinal() }
                try { return javax.crypto.spec.SecretKeySpec(okm, "AES") } finally { Arrays.fill(okm, 0) }
            } finally { Arrays.fill(prk, 0) }
        } finally { Arrays.fill(ikm, 0) }
    }
    private val random = SecureRandom()

    /** The file is not what was sealed (or not a vault file at all). Nothing it held may be used. */
    class Tampered(why: String) : IOException(why)

    /** Encrypts all of [input] into [output]; returns the plaintext length. Neither stream is closed. */
    fun encrypt(key: SecretKey, context: String, input: InputStream, output: OutputStream, chunk: Int = CHUNK): Long {
        val enc = Encryptor(key, context, output, chunk)
        val buf = ByteArray(chunk)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            enc.write(buf, 0, n)
        }
        enc.finish()
        Arrays.fill(buf, 0)
        return enc.total
    }

    fun seal(key: SecretKey, context: String, plain: ByteArray, chunk: Int = CHUNK): ByteArray =
        ByteArrayOutputStream(plain.size + HEADER + TAG * (plain.size / chunk + 1)).also {
            encrypt(key, context, ByteArrayInputStream(plain), it, chunk)
        }.toByteArray()

    /** The whole plaintext; throws [Tampered]. */
    fun open(key: SecretKey, context: String, sealed: ByteArray): ByteArray =
        Decryptor(key, context, ByteArrayInputStream(sealed)).use { it.readBytes() }

    /**
     * An OutputStream that seals what is written into [out] chunk by chunk. [finish] (or [close], which also closes
     * [out]) writes the final chunk; without it the file is incomplete and will never open.
     */
    class Encryptor(key: SecretKey, context: String, private val out: OutputStream, private val chunk: Int = CHUNK,
                    version: Byte = VERSION) : OutputStream() {
        private val header = ByteBuffer.allocate(if (version == V1) HEADER_V1 else HEADER).put(MAGIC.toByteArray(Charsets.US_ASCII))
            .put(version).putInt(chunk).put(ByteArray(if (version == V1) PREFIX else SALT).also { random.nextBytes(it) }).array()
        private val key: SecretKey = if (version == V1) key else fileKey(key, header.copyOfRange(9, 9 + SALT))
        private val ctx = context.toByteArray(Charsets.UTF_8)
        private val buf = ByteArray(chunk)
        private var fill = 0
        private var index = 0
        private var done = false
        var total = 0L
            private set

        init {
            require(chunk in 16..(16 shl 20))
            out.write(header)
        }

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            check(!done)
            var o = off; var left = len
            while (left > 0) {
                // a full buffer is sealed only when more comes: the last chunk must be the one marked final
                if (fill == chunk) { flushChunk(last = false) }
                val n = minOf(left, chunk - fill)
                System.arraycopy(b, o, buf, fill, n)
                fill += n; o += n; left -= n; total += n
            }
        }

        private fun flushChunk(last: Boolean) {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG * 8, nonce(header, index, last)))
            c.updateAAD(aad(header, ctx, index, last))
            out.write(c.doFinal(buf, 0, fill))
            Arrays.fill(buf, 0, fill, 0)
            fill = 0
            index++
            if (index < 0) throw IOException("too long")
        }

        fun finish() {
            if (done) return
            flushChunk(last = true)
            done = true
            Arrays.fill(buf, 0)
            out.flush()
        }

        override fun flush() = out.flush()
        override fun close() { finish(); out.close() }
    }

    /**
     * Reads a sealed file as plaintext. Each chunk is verified (GCM: doFinal checks the tag before handing anything
     * out) before a byte of it is returned; a missing final chunk is [Tampered] at the end. [close] closes [src].
     */
    class Decryptor(key: SecretKey, context: String, src: InputStream, maxChunk: Int = 16 shl 20) : InputStream() {
        private val input = if (src.markSupported()) src else java.io.BufferedInputStream(src, CHUNK + TAG + 1)
        private val ctx = context.toByteArray(Charsets.UTF_8)
        private val header: ByteArray
        private val key: SecretKey
        private val chunk: Int
        private var plain = ByteArray(0)
        private var pos = 0
        private var index = 0
        private var ended = false
        private val ct: ByteArray

        init {
            val start = ByteArray(5)
            if (readFully(input, start) != 5) throw Tampered("short header")
            if (String(start, 0, 4, Charsets.US_ASCII) != MAGIC || (start[4] != VERSION && start[4] != V1)) throw Tampered("not a vault file")
            header = start.copyOf(if (start[4] == V1) HEADER_V1 else HEADER)
            if (readFully(input, header, 5) != header.size - 5) throw Tampered("short header")
            this.key = if (start[4] == V1) key else fileKey(key, header.copyOfRange(9, 9 + SALT))
            chunk = ByteBuffer.wrap(header, 5, 4).int
            if (chunk !in 16..maxChunk) throw Tampered("bad chunk size")   // bounded before the buffer is made
            ct = ByteArray(chunk + TAG)
        }

        private fun next(): Boolean {
            if (ended) return false
            val n = readFully(input, ct)
            if (n < TAG) throw Tampered("cut short")
            // the last chunk is the one with nothing after it
            val last = n < ct.size || run { input.mark(1); val b = input.read(); input.reset(); b < 0 }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            try {
                c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG * 8, nonce(header, index, last)))
                c.updateAAD(aad(header, ctx, index, last))
                Arrays.fill(plain, 0)
                plain = c.doFinal(ct, 0, n)
            } catch (e: Exception) {
                throw Tampered("chunk $index")
            }
            pos = 0
            index++
            if (last) ended = true
            return true
        }

        override fun read(): Int {
            while (pos >= plain.size) if (!next()) return -1
            return plain[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= plain.size) if (!next()) return -1
            val n = minOf(len, plain.size - pos)
            System.arraycopy(plain, pos, b, off, n)
            pos += n
            return n
        }

        /** Reads to the end, checking every chunk, and throws [Tampered] on any problem (a dry pass). */
        fun verifyAll(): Long {
            var total = 0L
            val buf = ByteArray(CHUNK)
            while (true) { val n = read(buf); if (n < 0) break; total += n }
            return total
        }

        override fun close() { Arrays.fill(plain, 0); input.close() }
    }

    private fun readFully(input: InputStream, b: ByteArray, from: Int = 0): Int {
        var n = from
        while (n < b.size) { val r = input.read(b, n, b.size - n); if (r < 0) break; n += r }
        return n - from
    }

    private fun nonce(header: ByteArray, index: Int, last: Boolean) =
        ByteBuffer.allocate(12).put(header, 9, PREFIX).putInt(index).put(if (last) 1 else 0).array()

    private fun aad(header: ByteArray, ctx: ByteArray, index: Int, last: Boolean) =
        ByteBuffer.allocate(header.size + 4 + ctx.size + 5).put(header).putInt(ctx.size).put(ctx).putInt(index)
            .put(if (last) 1 else 0).array()

    /** True when [head] starts like a sealed vault file (used to tell a migrated file from an old plain one). */
    fun looksSealed(head: ByteArray) = head.size >= 5 && String(head, 0, 4, Charsets.US_ASCII) == MAGIC && (head[4] == VERSION || head[4] == V1)
}
