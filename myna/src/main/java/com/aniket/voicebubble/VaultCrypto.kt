// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Secret values in the vault: AES-256-GCM, one random 12-byte IV per encryption, the item id bound in as associated
 * data (a blob copied onto another item does not decrypt). The key comes from an [Engine]: on the phone that is
 * [VaultKeystore] (AndroidKeyStore, needs a recent unlock); in the JVM tests a plain software key.
 *
 * Plaintext only ever lives in CharArray / ByteArray that are zeroed after use. Nothing here logs.
 *
 * Blob layout: version (1 byte) | IV (12 bytes) | ciphertext with the 16-byte GCM tag.
 */
class VaultCrypto(private val engine: Engine) {

    /** Where the key lives. [key] throws [NeedsAuth], [KeyGone] or [NoLock] (see below) instead of Android's own exceptions. */
    interface Engine {
        fun key(create: Boolean): SecretKey
        /** Called when the key turned out unusable for good (lock screen removed, restored onto another phone). */
        fun forget() {}
        /** Android's own exceptions from Cipher.init turned into [NeedsAuth] / [KeyGone] / [NoLock]; null if not one of them. */
        fun translate(e: Exception): Exception? = null
    }

    /** The key needs a fresh unlock (Android's UserNotAuthenticatedException). */
    class NeedsAuth : Exception()
    /** The key is gone or invalidated: the stored secrets can never be read again. */
    class KeyGone : Exception()
    /** The phone has no secure lock screen, so no key can be made. */
    class NoLock : Exception()

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object NeedsAuth : Result<Nothing>()
        object KeyGone : Result<Nothing>()
        object NoLock : Result<Nothing>()
        object Corrupt : Result<Nothing>()
    }

    /** Encrypts [secret] for item [id]. [secret] is left as it is (the caller zeroes it). */
    fun encrypt(id: String, secret: CharArray): Result<ByteArray> {
        val plain = utf8(secret)
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, engine.key(create = true))   // the provider picks a random IV
            cipher.updateAAD(aad(id))
            val iv = cipher.iv
            if (iv == null || iv.size != IV_BYTES) return Result.Corrupt
            val ct = cipher.doFinal(plain)
            return Result.Ok(ByteBuffer.allocate(1 + IV_BYTES + ct.size).put(VERSION).put(iv).put(ct).array())
        } catch (e: Exception) {
            return classify(e)
        } finally {
            Arrays.fill(plain, 0)
        }
    }

    /** The secret of item [id] from [blob]; the caller must zero the returned array after use. */
    fun decrypt(id: String, blob: ByteArray): Result<CharArray> {
        if (blob.size < 1 + IV_BYTES + TAG_BYTES || blob[0] != VERSION) return Result.Corrupt
        var plain: ByteArray? = null
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, engine.key(create = false), GCMParameterSpec(TAG_BYTES * 8, blob, 1, IV_BYTES))
            cipher.updateAAD(aad(id))
            plain = cipher.doFinal(blob, 1 + IV_BYTES, blob.size - 1 - IV_BYTES)
            return Result.Ok(chars(plain))
        } catch (e: Exception) {
            return classify(e)
        } finally {
            plain?.let { Arrays.fill(it, 0) }
        }
    }

    private fun classify(raw: Exception): Result<Nothing> = when (val e = engine.translate(raw) ?: raw) {
        is NeedsAuth -> Result.NeedsAuth
        is KeyGone -> { engine.forget(); Result.KeyGone }
        is NoLock -> Result.NoLock
        is javax.crypto.AEADBadTagException -> Result.Corrupt
        else -> Result.Corrupt
    }

    companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
        const val IV_BYTES = 12
        const val TAG_BYTES = 16

        fun aad(id: String) = "myna-vault|$VERSION|secret|$id".toByteArray(Charsets.UTF_8)

        /** UTF-8 bytes of [c] without making a String (which could not be wiped). */
        fun utf8(c: CharArray): ByteArray {
            val enc = Charsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
            val bb = enc.encode(CharBuffer.wrap(c))
            val out = ByteArray(bb.remaining())
            bb.get(out)
            if (bb.hasArray()) Arrays.fill(bb.array(), 0)
            return out
        }

        fun chars(b: ByteArray): CharArray {
            val cb = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
                .decode(ByteBuffer.wrap(b))
            val out = CharArray(cb.remaining())
            cb.get(out)
            if (cb.hasArray()) Arrays.fill(cb.array(), '\u0000')
            return out
        }
    }
}
