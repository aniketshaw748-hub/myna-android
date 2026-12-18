// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * What the Vault copies to the clipboard (a detail, a note) and how the keyboard keeps it out of its clipboard history
 * (REVIEW-4 M5). A copy is marked sensitive (`android.content.extra.IS_SENSITIVE`, which is ClipDescription.
 * EXTRA_IS_SENSITIVE on Android 13+: the system hides it in its preview there) and carries Myna's own marker with a
 * random token, so the keyboard skips it on every Android version. The keyboard and the app share one process, so a
 * SHA-256 of the last copied text is also kept in memory: a clip whose extras the clipboard service dropped is still
 * recognised. A vault copy is cleared from the system clipboard after [CLEAR_MS] if it is still the primary clip
 * (where Android lets Myna read the clipboard: in front, or as the keyboard in use).
 */
object VaultClip {
    const val IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    const val MARKER = "com.aniket.voicebubble.extra.VAULT_CLIP"
    const val CLEAR_MS = 60_000L
    private val random = SecureRandom()
    @Volatile private var lastHash: ByteArray? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Copies [value] marked sensitive and as the Vault's; cleared after [CLEAR_MS] if nothing replaced it. */
    fun copy(c: Context, label: String, value: String) {
        val cm = c.getSystemService(ClipboardManager::class.java) ?: return
        val token = java.lang.Long.toHexString(random.nextLong())
        val clip = ClipData.newPlainText(label, value)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(IS_SENSITIVE, true)
            putString(MARKER, token)
        }
        lastHash = sha(value)
        cm.setPrimaryClip(clip)
        main.postDelayed({ clearIfStill(cm, token) }, CLEAR_MS)
    }

    private fun clearIfStill(cm: ClipboardManager, token: String) {
        runCatching {
            val d = cm.primaryClipDescription ?: return
            if (d.extras?.getString(MARKER) == token) { cm.clearPrimaryClip(); lastHash = null }
        }
    }

    /** True for a clip the clipboard history must not keep: marked sensitive by any app, or one the Vault copied. */
    fun keepOutOfHistory(d: ClipDescription?, text: CharSequence?): Boolean {
        val x = d?.extras
        if (x != null && (x.getBoolean(IS_SENSITIVE, false) || x.containsKey(MARKER))) return true
        val h = lastHash ?: return false
        return text != null && MessageDigest.isEqual(h, sha(text.toString()))
    }

    private fun sha(s: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
}
