// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import java.io.File

/**
 * Installs a downloaded app update. Myna updates itself without asking (Android 12+ lets an app
 * update itself silently once it is the app's installer, which it is after its first update).
 * If Android still wants a tap, an update started in the background shows the "update ready"
 * notification instead, and one started from the Install button opens Android's prompt.
 */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                if (intent.getBooleanExtra(EXTRA_AUTO, false)) { Notify.updateReady(c); return }
                val confirm = if (Build.VERSION.SDK_INT >= 33)
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let(c::startActivity)
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i(TAG, "update installed")
            else -> {
                Log.w(TAG, "install status $status: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                Analytics.updateFailed("app", "install", status = status)
                if (intent.getBooleanExtra(EXTRA_AUTO, false)) Notify.updateReady(c)
            }
        }
    }

    companion object {
        private const val TAG = "Myna"
        private const val EXTRA_AUTO = "auto"

        /** Install from the Install button: Android may show its own prompt. */
        fun install(c: Context, apk: File) = commit(c, apk, auto = false)

        /** The keyboard tells us while it is on screen: installing would make it vanish for a moment mid-typing. */
        @Volatile private var keyboardUp = false
        private var triedQuietly: String? = null

        @JvmStatic
        fun keyboardShown(c: Context, shown: Boolean) {
            keyboardUp = shown
            if (shown) Analytics.keyboardShown(c)  // counted on the phone, sent as one number a day
            if (shown) Updater.maybeCheck(c)        // the keyboard is how most people meet Myna: look for updates from here too
            else installQuietly(c)                  // the keyboard just went away: a waiting update can go in now
        }

        /**
         * Install a freshly downloaded update in the background. Waits while you are dictating or the
         * keyboard is up (installing restarts the app); it is called again when the dictation ends
         * and when the keyboard hides.
         */
        fun installQuietly(c: Context) {
            if (Session.active || keyboardUp) return
            val apk = Updater.pendingApk(c) ?: return
            val which = "${apk.length()}:${apk.lastModified()}"
            if (which == triedQuietly) return        // one quiet try per download; if Android wanted a tap, the notification is up
            triedQuietly = which
            try { commit(c, apk, auto = true) }
            catch (e: Exception) { Log.w(TAG, "quiet install failed: ${e.message}"); Analytics.updateFailed("app", "install", e); Notify.updateReady(c) }
        }

        private fun commit(c: Context, apk: File, auto: Boolean) {
            val pi = c.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(c.packageName)
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = pi.createSession(params)
            pi.openSession(id).use { s ->
                s.openWrite("update.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                val cb = PendingIntent.getBroadcast(c, id, Intent(c, InstallReceiver::class.java).putExtra(EXTRA_AUTO, auto),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                s.commit(cb.intentSender)
            }
        }
    }
}
