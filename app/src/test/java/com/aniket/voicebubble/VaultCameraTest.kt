// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle
import android.widget.FrameLayout
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * REVIEW-4 M2: the camera's plain photo (`cacheDir/vault-in/`) is deleted in every path: the Vault locking, a new
 * process, a screen re-created while the camera was out (with and without its saved state), and leaving the save sheet.
 */
@RunWith(RobolectricTestRunner::class)
class VaultCameraTest {
    private lateinit var activity: Activity

    private class Keys : VaultKeys {
        var key: SecretKey? = null
        override fun fileKey(create: Boolean): SecretKey = key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
        override fun exists() = key != null
        override fun setAside(into: File) { key = null }
        override fun dropSetAside(from: File) {}
    }

    @Before fun setUp() {
        Vault.keysForTests = Keys()
        Vault.resetForTests()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        File(activity.noBackupFilesDir, "vault").deleteRecursively()
        shadowOf(activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        Vault.get(activity)
    }

    @After fun tearDown() { VaultSession.lock(); Vault.keysForTests = null; Vault.resetForTests() }

    private fun capture(): File = VaultCameraProvider.arm(activity).second.apply { writeText("plain jpeg of a passport") }

    private fun tab(): VaultTab {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        return VaultTab(Ui(activity), object : VaultTab.Host {
            override fun startForResult(i: android.content.Intent, code: Int) = true
            override fun showTabs(visible: Boolean) {}
        }).also { host.addView(it.view()); it.start() }
    }

    @Test fun lockingDeletesTheCapture() {
        VaultSession.open()
        val f = capture()
        VaultSession.lock()
        assertFalse(f.exists(), "a plain photo outlived the lock")
    }

    @Test fun aNewProcessDeletesWhatTheLastOneLeft() {
        val f = File(VaultCameraProvider.folder(activity).apply { mkdirs() }, "1234abcd.jpg").apply { writeText("left by a killed process") }
        Vault.resetForTests()
        Vault.get(activity)
        assertFalse(f.exists())
    }

    @Test fun aRecreatedScreenWithoutItsPathStillDeletesThePhoto() {
        VaultSession.open()
        val f = capture()
        val t = tab()                                       // the camera came back to a screen that lost its field
        t.onResult(VaultTab.REQ_CAMERA, true, null)
        assertFalse(f.exists())
        t.stop()
    }

    @Test fun theSavedPathCarriesTheRoundTripAcrossARecreate() {
        VaultSession.open()
        val f = capture()
        val state = Bundle().apply { putString("vault_camera", f.path) }
        val cancelled = tab().apply { restoreState(state) }
        cancelled.onResult(VaultTab.REQ_CAMERA, false, null)
        assertFalse(f.exists(), "cancelled after a recreate, the photo stayed")
        cancelled.stop()
        val g = capture()
        val kept = tab().apply { restoreState(Bundle().apply { putString("vault_camera", g.path) }) }
        kept.onResult(VaultTab.REQ_CAMERA, true, null)
        assertTrue(kept.page is VaultTab.Page.Save, "the photo was not offered for saving")
        kept.stop()                                         // leaving the save sheet for good
        assertFalse(g.exists())
    }

    @Test fun lockingOnTheSaveSheetDeletesThePhoto() {
        VaultSession.open()
        val f = capture()
        val t = tab()
        t.go(VaultTab.Page.Save(listOf(Vault.get(activity).describe(f, "Photo", "image/jpeg")), f))
        VaultSession.lock()
        assertFalse(f.exists())
        t.stop()
    }
}
