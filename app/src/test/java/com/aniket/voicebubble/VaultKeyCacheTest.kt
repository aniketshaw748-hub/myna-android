// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * REVIEW-4 minor 5: on Android 15+ (where the file key's Keystore key needs an unlocked device) the unwrapped data key
 * is dropped when the screen goes off, so a running process needs the device unlocked again too. Before 15 it stays
 * (there is no such requirement to keep).
 */
@RunWith(RobolectricTestRunner::class)
class VaultKeyCacheTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()

    private class Keys : VaultKeys {
        var dropped = 0
        var key: SecretKey? = null
        override fun fileKey(create: Boolean): SecretKey = key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
        override fun exists() = key != null
        override fun setAside(into: File) { key = null }
        override fun dropSetAside(from: File) {}
        override fun dropCache() { dropped++ }
    }

    @After fun tearDown() { Vault.keysForTests = null; Vault.resetForTests() }

    private fun screenOff(): Int {
        val keys = Keys()
        Vault.keysForTests = keys; Vault.resetForTests()
        Vault.get(app)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        return keys.dropped
    }

    @Config(sdk = [35]) @Test fun android15DropsTheKeyWhenTheScreenGoesOff() { assertEquals(1, screenOff()) }

    @Config(sdk = [34]) @Test fun android14KeepsIt() { assertEquals(0, screenOff()) }
}
