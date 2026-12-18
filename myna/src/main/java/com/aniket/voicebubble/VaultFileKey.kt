// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Where the vault's file key comes from: on the phone [VaultFileKey], in the JVM tests a plain software key. */
interface VaultKeys {
    /**
     * The key every stored file is sealed with. [create]: make one when there is none. Throws VaultCrypto.KeyGone only
     * on definite evidence that it can never be had again, and VaultIndex.Unavailable for anything else ("try again").
     */
    fun fileKey(create: Boolean): SecretKey
    /** A key file exists (so sealed files may exist that only it opens). */
    fun exists(): Boolean
    /**
     * Moves the wrapped key into [into] (with the name of the Keystore key that wraps it) and forgets it here, so the
     * next [fileKey] with create makes a new key under a new Keystore name. Nothing is deleted.
     */
    fun setAside(into: File)
    /** The set-aside copy in [from] is being deleted by the user: its Keystore key goes too (never the live one). */
    fun dropSetAside(from: File)
    /** Forgets the unwrapped key kept in memory (the next use unwraps it again). */
    fun dropCache() {}
}

/**
 * The vault's file key: one random 256-bit data key (`dek.bin`) wrapped by an AndroidKeyStore AES-256-GCM key
 * ([ALIAS], or the name in `dek.alias` after a fresh start) that needs NO unlock per use, so pinned documents still
 * paste from the keyboard; StrongBox where the phone has it, else the secure hardware (TEE); never exportable. The
 * data key is unwrapped once and kept in memory while Myna runs (on Android 15+ it is dropped when the screen goes
 * off: VaultSession). Passwords keep their own auth-bound key (VaultKeystore).
 *
 * Wrapped layout: version 1 | IV (12) | ciphertext + tag of the 32-byte key, associated data "myna-vault|dek|1".
 *
 * "The key is gone" ([VaultCrypto.KeyGone]) is decided only on definite evidence ([unwrap]): the Keystore has no key
 * of that name, Android says it is permanently invalidated, the unwrap fails its authentication tag (or `dek.bin` is
 * not a wrapped key at all, which can never pass it), or the folder listing shows no `dek.bin` while sealed files
 * exist. Anything else (Keystore busy, a system error after an update, the device locked, an I/O error) is
 * [VaultIndex.Unavailable]: "try again", never cached, and never a reason to offer to start over.
 */
class VaultFileKey(private val context: Context, private val dir: File) : VaultKeys {
    private val file get() = File(dir, DEK)
    private val aliasFile get() = File(dir, ALIAS_FILE)
    @Volatile private var cached: SecretKey? = null

    override fun exists() = file.exists()

    override fun dropCache() { cached = null }

    /** The names in the vault folder, or empty for a vault never created; throws Unavailable when it can't be listed. */
    private fun names(): Set<String> {
        dir.list()?.let { return it.toHashSet() }
        val parent = dir.parentFile?.list() ?: throw VaultIndex.Unavailable()
        if (dir.name in parent) throw VaultIndex.Unavailable()      // it is there, but can't be listed right now
        return emptySet()
    }

    /** The Keystore name of the key that wraps dek.bin. */
    private fun aliasOf(folder: File, listed: Boolean): String {
        if (!listed) return ALIAS
        val s = try { File(folder, ALIAS_FILE).readText().trim() } catch (e: Exception) { throw VaultIndex.Unavailable() }
        return s.takeIf { it.matches(ALIAS_NAME) } ?: ALIAS
    }

    private fun keyStore(): KeyStore = try { KeyStore.getInstance(STORE).apply { load(null) } } catch (e: Exception) { throw VaultIndex.Unavailable() }

    @Synchronized override fun fileKey(create: Boolean): SecretKey {
        cached?.let { return it }
        val names = names()
        val alias = aliasOf(dir, ALIAS_FILE in names)
        val ks = keyStore()
        if (DEK in names) {
            val blob = try { file.readBytes() } catch (e: Exception) { throw VaultIndex.Unavailable() }
            val raw = unwrap(blob, { ks.containsAlias(alias) }, { ks.getKey(alias, null) as? SecretKey }) { w, b ->
                Cipher.getInstance("AES/GCM/NoPadding").run {
                    init(Cipher.DECRYPT_MODE, w, GCMParameterSpec(128, b, 1, 12))
                    updateAAD(AAD)
                    doFinal(b, 13, b.size - 13)
                }
            }
            return SecretKeySpec(raw, "AES").also { Arrays.fill(raw, 0); cached = it }
        }
        if (!create) throw VaultCrypto.KeyGone()      // sealed files exist (the caller knows) and the listing has no dek.bin
        // a new data key: never under a Keystore name that may still wrap a key set aside (a fresh start)
        val use = when {
            ALIAS_FILE in names -> alias
            runCatching { ks.containsAlias(ALIAS) }.getOrElse { throw VaultIndex.Unavailable() } -> ALIAS + "_" + System.currentTimeMillis()
            else -> ALIAS
        }
        dir.mkdirs()
        if (use != ALIAS && ALIAS_FILE !in names) VaultStore.writeWhole(aliasFile, use.toByteArray(Charsets.UTF_8))
        val wrapper = (runCatching { ks.getKey(use, null) as? SecretKey }.getOrNull())
            ?: generate(use, context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE))
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, wrapper)
            c.updateAAD(AAD)
            val ct = c.doFinal(raw)
            val blob = ByteBuffer.allocate(1 + 12 + ct.size).put(1).put(c.iv).put(ct).array()
            // written only where the listing showed no dek.bin, and checked again right before: never over a key
            if (dir.list()?.contains(DEK) != false) throw VaultIndex.Unavailable()
            VaultStore.writeWhole(file, blob)
            return SecretKeySpec(raw, "AES").also { cached = it }
        } finally { Arrays.fill(raw, 0) }
    }

    private fun generate(alias: String, strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(false)
            .apply {
                if (strongBox) setIsStrongBoxBacked(true)
                // as VaultKeystore: buggy on 12-14 (keys lost when the lock screen changes); fixed in 15
                if (Build.VERSION.SDK_INT >= 35 && isSecure()) setUnlockedDeviceRequired(true)
            }
            .build()
        return try {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
        } catch (e: StrongBoxUnavailableException) {
            if (strongBox) generate(alias, false) else throw e
        } catch (e: java.security.ProviderException) {
            if (strongBox) generate(alias, false) else throw e
        } catch (e: java.security.InvalidAlgorithmParameterException) {
            if (strongBox) generate(alias, false) else throw e
        }
    }

    private fun isSecure() = context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure == true

    @Synchronized override fun setAside(into: File) {
        val names = names()
        val alias = aliasOf(dir, ALIAS_FILE in names)
        cached = null
        into.mkdirs()
        VaultStore.writeWhole(File(into, ALIAS_FILE), alias.toByteArray(Charsets.UTF_8))
        if (DEK in names && !file.renameTo(File(into, DEK))) throw java.io.IOException("move")
        if (ALIAS_FILE in names) aliasFile.delete()                 // only its name; the copy aside has it
    }

    @Synchronized override fun dropSetAside(from: File) {
        val old = aliasOf(from, File(from, ALIAS_FILE).isFile)
        val live = runCatching { names() }.getOrNull()?.let { n -> if (DEK in n || ALIAS_FILE in n) aliasOf(dir, ALIAS_FILE in n) else null }
        if (old != live) runCatching { keyStore().deleteEntry(old) }
    }

    /** "StrongBox", "Secure hardware" or "Software", for "How this is kept safe"; null before the first document. */
    fun protection(): String? = runCatching {
        val names = names()
        if (DEK !in names) return null
        val key = keyStore().getKey(aliasOf(dir, ALIAS_FILE in names), null) as? SecretKey ?: return null
        val info = javax.crypto.SecretKeyFactory.getInstance(key.algorithm, STORE)
            .getKeySpec(key, android.security.keystore.KeyInfo::class.java) as android.security.keystore.KeyInfo
        if (Build.VERSION.SDK_INT >= 31) when (info.securityLevel) {
            KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox"
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "Secure hardware"
            else -> "Software"
        } else @Suppress("DEPRECATION") if (info.isInsideSecureHardware) "Secure hardware" else "Software"
    }.getOrNull()

    companion object {
        const val STORE = "AndroidKeyStore"
        const val ALIAS = "myna_vault_files_v1"
        const val DEK = "dek.bin"
        const val ALIAS_FILE = "dek.alias"
        private val ALIAS_NAME = Regex("myna_vault_files_v1(_[0-9]{1,20})?")
        private const val BLOB = 1 + 12 + 32 + 16
        private val AAD = "myna-vault|dek|1".toByteArray(Charsets.UTF_8)

        /**
         * Unwraps [blob] with the Keystore key, deciding what a failure means. [VaultCrypto.KeyGone] only on definite
         * evidence: [hasAlias] says no such key, Android reports it permanently invalidated, or the unwrap fails its
         * authentication tag (a [blob] that is not a wrapped key can never pass it). Every other failure (Keystore
         * busy or pruning, a KeyStoreException system error, UserNotAuthenticated, a locked device, a timeout) is
         * [VaultIndex.Unavailable].
         */
        fun unwrap(blob: ByteArray, hasAlias: () -> Boolean, wrapper: () -> SecretKey?,
                   decrypt: (SecretKey, ByteArray) -> ByteArray): ByteArray {
            val present = try { hasAlias() } catch (e: Exception) { throw VaultIndex.Unavailable() }
            if (!present) throw VaultCrypto.KeyGone()
            val w = try { wrapper() } catch (e: Exception) { throw if (definite(e)) VaultCrypto.KeyGone() else VaultIndex.Unavailable() }
                ?: throw VaultIndex.Unavailable()
            if (blob.size != BLOB || blob[0] != 1.toByte()) throw VaultCrypto.KeyGone()
            return try { decrypt(w, blob) } catch (e: Exception) { throw if (definite(e)) VaultCrypto.KeyGone() else VaultIndex.Unavailable() }
        }

        /** The failures that prove the wrapped key can never be opened again. */
        fun definite(e: Throwable): Boolean = e is KeyPermanentlyInvalidatedException || e is AEADBadTagException
    }
}
