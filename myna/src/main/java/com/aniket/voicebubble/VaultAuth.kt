// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowManager
import java.security.SecureRandom

/**
 * Unlocking the vault's passwords. A keyboard can't show Android's fingerprint / PIN prompt itself (the prompt needs a
 * foreground Activity), so [VaultUnlockActivity] shows it and finishes. It only proves the user is there: Android then
 * lets this app use the vault key for 30 seconds, and the keyboard decrypts and types the password itself. No secret
 * ever goes into an Intent or a broadcast: the request carries a random number, the answer comes back in this process.
 */
object VaultAuth {
    /** Our own extra rule on top of the key's: a password is only typed within this long of an unlock made for the vault. */
    const val FRESH_MS = 28_000L

    @Volatile private var lastUnlock = 0L
    private val waiting = HashMap<Long, (Boolean) -> Unit>()
    private val reasons = HashMap<Long, String>()
    private val random = SecureRandom()

    /** An unlock for the vault happened within [FRESH_MS]. */
    fun fresh(now: Long = SystemClock.elapsedRealtime()) = lastUnlock > 0 && now - lastUnlock in 0 until FRESH_MS

    fun lastUnlockAt() = lastUnlock

    /** An unlock prompt is open (the app must not lock its Vault for leaving the screen to show it). */
    fun asking(): Boolean = synchronized(this) { waiting.isNotEmpty() }

    /** Forgets the last unlock (the next password needs a new one). */
    fun lock() { lastUnlock = 0 }

    /**
     * Shows the system prompt over whatever is on screen and calls [done] on the main thread with true after a
     * successful unlock. [reason] is the prompt's second line ("To paste Bank PIN"); it stays in this process.
     * From the keyboard pass [fromKeyboard] = true (starts a new task).
     */
    fun request(context: Context, reason: String, fromKeyboard: Boolean, done: (Boolean) -> Unit) {
        val token = random.nextLong()
        synchronized(this) { waiting[token] = done; reasons[token] = reason }
        val intent = Intent(context, VaultUnlockActivity::class.java).putExtra(VaultUnlockActivity.TOKEN, token)
            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        if (fromKeyboard || context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            answer(token, false)
        }
    }

    internal fun reason(token: Long) = synchronized(this) { reasons[token] } ?: "Unlock to use your passwords"

    internal fun answer(token: Long, ok: Boolean) {
        if (ok) lastUnlock = SystemClock.elapsedRealtime()
        val cb = synchronized(this) { reasons.remove(token); waiting.remove(token) } ?: return
        cb(ok)
    }
}

/**
 * Myna: a see-through screen that only shows Android's unlock prompt for the vault and closes. Secure (no screenshots,
 * not in Recents, closes when left). Android 11+: BiometricPrompt with fingerprint/face (strong) or the screen lock.
 * Android 9-10: the screen lock's own confirm screen (KeyguardManager), which the time-bound key accepts.
 */
class VaultUnlockActivity : Activity() {
    private var token = 0L
    private var answered = false
    private var waitingForKeyguard = false
    private var started = false
    private val cancel = CancellationSignal()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        token = intent.getLongExtra(TOKEN, 0L)
        if (savedInstanceState != null) { finishWith(false); return }   // re-created (rotation): start over, never guess
        if (Build.VERSION.SDK_INT < 30) keyguard()
        // REVIEW-2 minor 1: a screen that never gets the focus (Home pressed while it opened) never starts the prompt:
        // it would stay invisible in a hidden task with its callback waiting. Give up after a few seconds.
        else window.decorView.postDelayed({ if (!started && !answered) finishWith(false) }, FOCUS_TIMEOUT_MS)
    }

    /**
     * Android 11+: the prompt starts once this screen has the focus. Started from onCreate, SystemUI could still see the
     * app below as the top task while this one opened, and dismissed the prompt at once as "the app left" (QA on Android
     * 14: 2 of 3 taps from the keyboard ended with nothing shown and "Not unlocked").
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !started && !answered && Build.VERSION.SDK_INT >= 30) { started = true; prompt() }
    }

    private fun prompt() {
        if (Build.VERSION.SDK_INT < 30) return
        val prompt = BiometricPrompt.Builder(this)
            .setTitle("Unlock your vault")
            .setSubtitle(VaultAuth.reason(token))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .setConfirmationRequired(false)
            .build()
        try {
            prompt.authenticate(cancel, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = finishWith(true)
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = finishWith(false)
                // a finger not recognised: the prompt stays and says so itself
            })
        } catch (e: Exception) {
            finishWith(false)
        }
    }

    @Suppress("DEPRECATION")
    private fun keyguard() {
        val km = getSystemService(KeyguardManager::class.java)
        val i = km?.createConfirmDeviceCredentialIntent("Unlock your vault", VaultAuth.reason(token))
        if (i == null) { finishWith(false); return }   // no screen lock
        waitingForKeyguard = true
        startActivityForResult(i, ASK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == ASK) { waitingForKeyguard = false; finishWith(resultCode == RESULT_OK) }
    }

    /**
     * Leaving this screen (Home, another app) counts as cancel, like a screen with no history. While Android's own
     * prompt or confirm screen is up it decides (BiometricPrompt cancels itself when the app leaves the foreground).
     */
    override fun onStop() {
        super.onStop()
        if (!waitingForKeyguard && Build.VERSION.SDK_INT < 30 && !isChangingConfigurations) finishWith(false)
        // Android 11+: left before the prompt even started (it starts with the focus): nothing will ever end it
        if (Build.VERSION.SDK_INT >= 30 && !started && !isChangingConfigurations) finishWith(false)
    }

    override fun onDestroy() {
        if (!cancel.isCanceled) cancel.cancel()
        if (!answered) { answered = true; VaultAuth.answer(token, false) }
        super.onDestroy()
    }

    private fun finishWith(ok: Boolean) {
        if (answered) return
        answered = true
        VaultAuth.answer(token, ok)
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    companion object {
        const val TOKEN = "t"
        private const val ASK = 41
        private const val FOCUS_TIMEOUT_MS = 5_000L
    }
}
