// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context

/** The user's settings, in one place. Read them fresh each time; they are cheap. */
class Prefs(c: Context) {
    private val p = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var expressive: Boolean
        get() = p.getBoolean("expressive", false)
        set(v) { p.edit().putBoolean("expressive", v).apply() }

    /** A short vibration when the bird starts and stops listening. */
    var buzz: Boolean
        get() = p.getBoolean("buzz", true)
        set(v) { val was = p.getBoolean("buzz", true); p.edit().putBoolean("buzz", v).apply(); if (was != v) Analytics.setting("buzz", v) }

    /** Take "um", "uh" and similar out before typing. */
    var removeFillers: Boolean
        get() = p.getBoolean("fillers", true)
        set(v) { val was = p.getBoolean("fillers", true); p.edit().putBoolean("fillers", v).apply(); if (was != v) Analytics.setting("fillers", v) }

    /** Leave out "like" where it is only a filler ("and like the files" -> "and the files"). On by default: the owner
     *  asked for clean-up and the desktop measured 89 of 89 removals correct on his recordings. */
    var leaveOutLike: Boolean
        get() = p.getBoolean("leave_out_like", LEAVE_OUT_LIKE_DEFAULT)
        set(v) { val was = p.getBoolean("leave_out_like", LEAVE_OUT_LIKE_DEFAULT); p.edit().putBoolean("leave_out_like", v).apply(); if (was != v) Analytics.setting("leave_out_like", v) }

    /** Days to keep history; 0 = always. */
    var keepDays: Int
        get() = p.getInt("keep_days", 30)
        set(v) { val was = p.getInt("keep_days", 30); p.edit().putInt("keep_days", v).apply(); if (was != v) Analytics.setting("keep_days", v) }

    /** Keep the recording of each dictation in history. */
    var saveAudio: Boolean
        get() = p.getBoolean("save_audio", true)
        set(v) { val was = p.getBoolean("save_audio", true); p.edit().putBoolean("save_audio", v).apply(); if (was != v) Analytics.setting("save_audio", v) }

    /** Download a new speech model (hundreds of MB) on mobile data too; otherwise it waits for Wi-Fi. App updates never wait. */
    var modelOnMobileData: Boolean
        get() = p.getBoolean("model_mobile_data", false)
        set(v) { val was = p.getBoolean("model_mobile_data", false); p.edit().putBoolean("model_mobile_data", v).apply(); if (was != v) Analytics.setting("model_mobile_data", v) }

    /** The user agreed to share recordings and fixes to train Myna (see Donor). Off by default. */
    var donate: Boolean
        get() = p.getBoolean("donate", false)
        set(v) { val was = p.getBoolean("donate", false); p.edit().putBoolean("donate", v).apply(); if (was != v) Analytics.setting("donate", v) }

    /** Light or dark for the app's own screens (not the keyboard): [Look.SYSTEM] (follow the phone), [Look.LIGHT] or [Look.DARK]. */
    var look: Int
        get() = p.getInt("look", Look.LIGHT)
        set(v) { val was = p.getInt("look", Look.LIGHT); p.edit().putInt("look", v).apply(); if (was != v) Analytics.setting("look", v) }

    /** Offer a screenshot just taken as a one-tap paste above the keys (also needs [ScreenshotAccess.granted]). */
    var pasteScreenshots: Boolean
        get() = p.getBoolean("paste_screenshots", true)
        set(v) { val was = p.getBoolean("paste_screenshots", true); p.edit().putBoolean("paste_screenshots", v).apply(); if (was != v) Analytics.setting("paste_screenshots", v) }

    /** Anonymous usage counts ([Analytics]). On by default; off drops anything not yet sent. */
    var analytics: Boolean
        get() = p.getBoolean("analytics", true)
        set(v) = p.edit().putBoolean("analytics", v).apply()

    companion object {
        /** "Leave out filler like" for a phone that never touched the switch (see [leaveOutLike]). */
        const val LEAVE_OUT_LIKE_DEFAULT = true
    }
}
