// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * The vault's one key, in AndroidKeyStore: AES-256 for GCM, usable only for [VALIDITY_S] seconds after the user
 * proved it is them (fingerprint or face of the strong class, or the PIN / pattern / password), never exportable.
 *
 * - Android 11+: setUserAuthenticationParameters(30 s, BIOMETRIC_STRONG | DEVICE_CREDENTIAL).
 * - Android 9-10: setUserAuthenticationValidityDurationSeconds(30) (the lock screen's credential or fingerprint).
 * - StrongBox when the phone has it, else the normal secure hardware (TEE).
 * - A time-bound key is not invalidated by a new fingerprint (setInvalidatedByBiometricEnrollment only applies to
 *   per-use biometric-only keys; set to false anyway), so enrolling a finger keeps the vault.
 * - Removing the screen lock destroys the key (Android does that): then [VaultCrypto] reports KeyGone and the app
 *   offers to reset the passwords. A key missing after a restore onto another phone is the same case.
 */
class VaultKeystore(private val context: Context) : VaultCrypto.Engine {

    fun isDeviceSecure(): Boolean = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    override fun key(create: Boolean): SecretKey {
        val ks = KeyStore.getInstance(STORE).apply { load(null) }
        val existing = try {
            ks.getKey(ALIAS, null) as? SecretKey
        } catch (e: UnrecoverableKeyException) {
            throw VaultCrypto.KeyGone()
        }
        if (existing != null) return existing
        if (!create) throw VaultCrypto.KeyGone()
        if (!isDeviceSecure()) throw VaultCrypto.NoLock()
        return generate(strongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE))
    }

    private fun generate(strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(false)
            .apply {
                if (Build.VERSION.SDK_INT >= 30)
                    setUserAuthenticationParameters(VALIDITY_S, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                else @Suppress("DEPRECATION") setUserAuthenticationValidityDurationSeconds(VALIDITY_S)
                if (strongBox) setIsStrongBoxBacked(true)
                // buggy on 12-14 (keys lost when the lock screen changes); fixed in 15
                if (Build.VERSION.SDK_INT >= 35) setUnlockedDeviceRequired(true)
            }
            .build()
        return try {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
        } catch (e: StrongBoxUnavailableException) {
            if (strongBox) generate(strongBox = false) else throw e
        } catch (e: IllegalStateException) {
            throw VaultCrypto.NoLock()            // "Secure lock screen must be enabled"
        } catch (e: java.security.InvalidAlgorithmParameterException) {
            if (strongBox) generate(strongBox = false)
            else if (!isDeviceSecure()) throw VaultCrypto.NoLock() else throw e
        } catch (e: java.security.ProviderException) {
            if (strongBox) generate(strongBox = false) else throw e   // some StrongBox chips fail at generation time
        }
    }

    override fun translate(e: Exception): Exception? = when (e) {
        is UserNotAuthenticatedException -> VaultCrypto.NeedsAuth()
        is KeyPermanentlyInvalidatedException -> VaultCrypto.KeyGone()
        is UnrecoverableKeyException -> VaultCrypto.KeyGone()
        else -> null
    }

    override fun forget() {
        runCatching { KeyStore.getInstance(STORE).apply { load(null) }.deleteEntry(ALIAS) }
    }

    /** Whether a key exists now (no auth needed to ask). */
    fun hasKey(): Boolean = runCatching { KeyStore.getInstance(STORE).apply { load(null) }.containsAlias(ALIAS) }.getOrDefault(false)

    /** "StrongBox", "Secure hardware" or "Software", for the vault screen; null when there is no key yet. */
    fun protection(): String? = runCatching {
        val key = KeyStore.getInstance(STORE).apply { load(null) }.getKey(ALIAS, null) as? SecretKey ?: return null
        val info = SecretKeyFactory.getInstance(key.algorithm, STORE).getKeySpec(key, KeyInfo::class.java) as KeyInfo
        if (Build.VERSION.SDK_INT >= 31) when (info.securityLevel) {
            KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox"
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "Secure hardware"
            else -> "Software"
        } else @Suppress("DEPRECATION") if (info.isInsideSecureHardware) "Secure hardware" else "Software"
    }.getOrNull()

    companion object {
        const val STORE = "AndroidKeyStore"
        const val ALIAS = "myna_vault_v1"
        const val VALIDITY_S = 30
    }
}
