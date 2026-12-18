// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.UserNotAuthenticatedException
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.fail

/**
 * B1 (REVIEW-4): which Keystore failures mean "the Vault's key is gone" and which only "not right now". Before the fix
 * every failure became KeyGone, and the key-lost screen's Restore button then deleted every document.
 */
@RunWith(RobolectricTestRunner::class)
class VaultFileKeyTest {
    private val wrapper: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val blob = ByteArray(1 + 12 + 32 + 16).also { it[0] = 1 }
    private val raw = ByteArray(32) { 7 }

    private fun run(hasAlias: () -> Boolean = { true }, wrap: () -> SecretKey? = { wrapper }, b: ByteArray = blob,
                    decrypt: (SecretKey, ByteArray) -> ByteArray = { _, _ -> raw }) =
        VaultFileKey.unwrap(b, hasAlias, wrap, decrypt)

    private fun gone(what: String, block: () -> Unit) {
        try { block(); fail("$what: opened") } catch (e: VaultCrypto.KeyGone) { } catch (e: Exception) { fail("$what: $e is not 'gone'") }
    }

    private fun notNow(what: String, block: () -> Unit) {
        try { block(); fail("$what: opened") } catch (e: VaultIndex.Unavailable) { } catch (e: Exception) { fail("$what: $e is not 'try again'") }
    }

    @Test fun onlyDefiniteEvidenceMeansGone() {
        assertContentEquals(raw, run())
        gone("no such Keystore key") { run(hasAlias = { false }) }
        gone("permanently invalidated (unwrap)") { run(decrypt = { _, _ -> throw KeyPermanentlyInvalidatedException() }) }
        gone("permanently invalidated (getKey)") { run(wrap = { throw KeyPermanentlyInvalidatedException() }) }
        gone("failed authentication tag") { run(decrypt = { _, _ -> throw AEADBadTagException() }) }
        gone("dek.bin not a wrapped key") { run(b = ByteArray(10)) }
    }

    @Test fun everythingElseIsTryAgain() {
        notNow("Keystore busy (containsAlias)") { run(hasAlias = { throw KeyStoreException("busy") }) }
        notNow("Keystore system error (getKey)") { run(wrap = { throw java.security.UnrecoverableKeyException("system error") }) }
        notNow("getKey null with the alias there") { run(wrap = { null }) }
        notNow("busy / pruned operation") { run(decrypt = { _, _ -> throw ProviderException("Keystore operation failed: BUSY") }) }
        notNow("not authenticated / device locked") { run(decrypt = { _, _ -> throw UserNotAuthenticatedException() }) }
        notNow("a block-size error") { run(decrypt = { _, _ -> throw IllegalBlockSizeException() }) }
        notNow("I/O, timeout") { run(decrypt = { _, _ -> throw java.io.IOException("timeout") }) }
        notNow("anything odd") { run(decrypt = { _, _ -> throw IllegalStateException() }) }
    }
}
