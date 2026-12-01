// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context

/** The user's settings, in one place. Read them fresh each time; they are cheap. */
class Prefs(c: Context) {
    private val p = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** A short vibration when the bird starts and stops listening. */
    var buzz: Boolean
        get() = p.getBoolean("buzz", true)
        set(v) = p.edit().putBoolean("buzz", v).apply()

    /** Take "um", "uh" and similar out before typing. */
    var removeFillers: Boolean
        get() = p.getBoolean("fillers", true)
        set(v) = p.edit().putBoolean("fillers", v).apply()

    /** Long-press on the bird pastes the last dictation again. */
    var pasteLast: Boolean
        get() = p.getBoolean("paste_last", true)
        set(v) = p.edit().putBoolean("paste_last", v).apply()

    /** Days to keep history; 0 = always. */
    var keepDays: Int
        get() = p.getInt("keep_days", 30)
        set(v) = p.edit().putInt("keep_days", v).apply()

    /** Keep the recording of each dictation in history. */
    var saveAudio: Boolean
        get() = p.getBoolean("save_audio", true)
        set(v) = p.edit().putBoolean("save_audio", v).apply()

    /** Switch Myna off when a UPI or banking app opens (they refuse to run while it is on). */
    var pauseForPayments: Boolean
        get() = p.getBoolean("pause_payments", true)
        set(v) = p.edit().putBoolean("pause_payments", v).apply()

    /** Download a new speech model (hundreds of MB) on mobile data too; otherwise it waits for Wi-Fi. App updates never wait. */
    var modelOnMobileData: Boolean
        get() = p.getBoolean("model_mobile_data", false)
        set(v) = p.edit().putBoolean("model_mobile_data", v).apply()

    /** The user agreed to share recordings and fixes to train Myna (see Donor). Off by default. */
    var donate: Boolean
        get() = p.getBoolean("donate", false)
        set(v) = p.edit().putBoolean("donate", v).apply()

    /** Light or dark for the app and the keyboard: [Look.SYSTEM] (follow the phone), [Look.LIGHT] or [Look.DARK]. */
    var look: Int
        get() = p.getInt("look", Look.SYSTEM)
        set(v) = p.edit().putInt("look", v).apply()

    /** Offer a screenshot just taken as a one-tap paste above the keys (also needs [ScreenshotAccess.granted]). */
    var pasteScreenshots: Boolean
        get() = p.getBoolean("paste_screenshots", true)
        set(v) = p.edit().putBoolean("paste_screenshots", v).apply()
}
