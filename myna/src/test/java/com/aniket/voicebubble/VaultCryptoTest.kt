// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cipher part of the vault with a software key in place of AndroidKeyStore (which can't run in a plain JVM; the
 * Keystore path is checked on the emulator). Same AES-256-GCM code as on the phone.
 */
class VaultCryptoTest {
    private class SoftEngine : VaultCrypto.Engine {
        var key: SecretKey? = null
        var needsAuth = false
        var forgotten = false
        override fun key(create: Boolean): SecretKey {
            if (needsAuth) throw VaultCrypto.NeedsAuth()
            key?.let { return it }
            if (!create) throw VaultCrypto.KeyGone()
            return KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
        }
        override fun forget() { forgotten = true; key = null }
    }

    private fun ok(r: VaultCrypto.Result<ByteArray>) = (r as VaultCrypto.Result.Ok).value

    @Test fun roundTripAndWipe() {
        val c = VaultCrypto(SoftEngine())
        val secret = "Tr0ub4dor-test ünï €".toCharArray()
        val blob = ok(c.encrypt("abcd1234abcd1234", secret))
        assertEquals("the caller's array is untouched", "Tr0ub4dor-test ünï €", String(secret))
        assertEquals(VaultCrypto.VERSION, blob[0])
        assertEquals(1 + 12 + VaultCrypto.utf8(secret).size + 16, blob.size)
        val back = (c.decrypt("abcd1234abcd1234", blob) as VaultCrypto.Result.Ok).value
        assertArrayEquals(secret, back)
    }

    @Test fun freshIvEachTime() {
        val c = VaultCrypto(SoftEngine())
        val a = ok(c.encrypt("id", "same".toCharArray()))
        val b = ok(c.encrypt("id", "same".toCharArray()))
        assertNotEquals(a.copyOfRange(1, 13).toList(), b.copyOfRange(1, 13).toList())
        assertNotEquals(a.toList(), b.toList())
    }

    @Test fun blobIsBoundToItsItem() {
        val c = VaultCrypto(SoftEngine())
        val blob = ok(c.encrypt("item-a", "x".toCharArray()))
        assertEquals(VaultCrypto.Result.Corrupt, c.decrypt("item-b", blob))
    }

    @Test fun tamperedOrShortBlobsAreCorruptNotCrashes() {
        val c = VaultCrypto(SoftEngine())
        val blob = ok(c.encrypt("id", "secret".toCharArray()))
        blob[blob.size - 1] = (blob[blob.size - 1].toInt() xor 1).toByte()
        assertEquals(VaultCrypto.Result.Corrupt, c.decrypt("id", blob))
        assertEquals(VaultCrypto.Result.Corrupt, c.decrypt("id", ByteArray(5)))
        val wrongVersion = ok(c.encrypt("id", "s".toCharArray())).also { it[0] = 9 }
        assertEquals(VaultCrypto.Result.Corrupt, c.decrypt("id", wrongVersion))
    }

    @Test fun needsAuthIsReported() {
        val e = SoftEngine()
        val c = VaultCrypto(e)
        val blob = ok(c.encrypt("id", "s".toCharArray()))
        e.needsAuth = true
        assertEquals(VaultCrypto.Result.NeedsAuth, c.decrypt("id", blob))
        assertEquals(VaultCrypto.Result.NeedsAuth, c.encrypt("id", "s".toCharArray()))
    }

    @Test fun missingKeyMeansGoneAndForgets() {
        val e = SoftEngine()
        val c = VaultCrypto(e)
        val blob = ok(c.encrypt("id", "s".toCharArray()))
        e.key = null                                   // as after a restore onto another phone
        assertEquals(VaultCrypto.Result.KeyGone, c.decrypt("id", blob))
        assertTrue(e.forgotten)
    }

    @Test fun translatedPlatformExceptions() {
        val e = object : VaultCrypto.Engine {
            override fun key(create: Boolean): SecretKey = throw IllegalStateException("platform")
            override fun translate(e: Exception) = if (e is IllegalStateException) VaultCrypto.NoLock() else null
        }
        assertEquals(VaultCrypto.Result.NoLock, VaultCrypto(e).encrypt("id", "s".toCharArray()))
    }

    @Test fun utf8WithoutStrings() {
        val chars = "aé€😀".toCharArray()
        assertArrayEquals("aé€😀".toByteArray(Charsets.UTF_8), VaultCrypto.utf8(chars))
        assertArrayEquals(chars, VaultCrypto.chars("aé€😀".toByteArray(Charsets.UTF_8)))
    }
}
