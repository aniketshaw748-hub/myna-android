// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import android.os.PersistableBundle
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * REVIEW-4 M5: what the Vault copies (an Aadhaar number, a note) and any clip another app marks sensitive stay out of
 * the keyboard's clipboard history (ClipboardHistoryManager.fetchPrimaryClip asks [VaultClip.keepOutOfHistory]),
 * also where the flag is not known (before Android 13) or the extras were dropped, and a vault copy leaves the system
 * clipboard after a minute if it is still the clip.
 */
@RunWith(RobolectricTestRunner::class)
class VaultClipTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val cm = app.getSystemService(ClipboardManager::class.java)!!

    @Test fun aVaultCopyIsMarkedAndKeptOutOfHistory() {
        VaultClip.copy(app, "Aadhaar", "1234 5678 9012")
        val d = cm.primaryClip!!.description
        assertTrue(d.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
        assertTrue(d.extras.containsKey(VaultClip.MARKER))
        assertTrue(VaultClip.keepOutOfHistory(d, "1234 5678 9012"))
        // the same words with the extras gone (a clipboard service that drops them): still recognised
        assertTrue(VaultClip.keepOutOfHistory(ClipData.newPlainText("x", "1234 5678 9012").description, "1234 5678 9012"))
        // an ordinary clip is kept as before
        assertFalse(VaultClip.keepOutOfHistory(ClipData.newPlainText("x", "see you at 5").description, "see you at 5"))
    }

    @Test fun anyAppsSensitiveClipIsKeptOut() {
        val clip = ClipData.newPlainText("otp", "481516")
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        assertTrue(VaultClip.keepOutOfHistory(clip.description, "481516"))
    }

    @Test fun aVaultCopyIsClearedAfterAMinuteIfStillThere() {
        VaultClip.copy(app, "PAN", "ABCDE1234F")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(59))
        assertEquals("ABCDE1234F", cm.primaryClip?.getItemAt(0)?.text?.toString())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertTrue(cm.primaryClip == null || cm.primaryClip!!.itemCount == 0 || cm.primaryClip!!.getItemAt(0).text.isNullOrEmpty())
        // something the user copied since is left alone
        VaultClip.copy(app, "PAN", "ABCDE1234F")
        cm.setPrimaryClip(ClipData.newPlainText("mine", "lunch at 1"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertEquals("lunch at 1", cm.primaryClip?.getItemAt(0)?.text?.toString())
    }
}
