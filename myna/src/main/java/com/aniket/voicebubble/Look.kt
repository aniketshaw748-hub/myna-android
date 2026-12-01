// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build

/**
 * Settings > Look: System (follow the phone), Light or Dark, for Myna's own screens and its keyboard. Plain Android,
 * no AppCompat: on Android 12 and newer the system keeps the choice for the app ([UiModeManager.setApplicationNightMode])
 * and re-creates the screens itself; on older phones [MainActivity] starts each screen in the chosen mode ([override])
 * and re-creates itself when the choice changes.
 */
object Look {
    const val SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2

    private var appliedOnce = false

    /** The screen behind [c] is dark right now (after any override). */
    fun isDark(c: Context) = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /**
     * Android 11 and older: the configuration [MainActivity] should start with, or null to follow the phone. Call from
     * attachBaseContext and hand the result to applyOverrideConfiguration.
     */
    fun override(base: Context): Configuration? {
        if (Build.VERSION.SDK_INT >= 31) return null
        val night = when (Prefs(base).look) {
            LIGHT -> Configuration.UI_MODE_NIGHT_NO
            DARK -> Configuration.UI_MODE_NIGHT_YES
            else -> return null
        }
        return Configuration().apply {
            fontScale = 0f                       // 0 = "not set", so only the night bit below overrides the phone's
            uiMode = (base.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        }
    }

    /**
     * Myna starts light: the first time it runs (no choice saved yet) it saves Light and sets the keyboard to its
     * day colours, so neither follows a dark phone until the user picks System or Dark. Called at app start.
     */
    fun lightByDefault(c: Context) {
        val p = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (p.contains("look")) return
        Prefs(c).look = LIGHT
        Keyboard.link?.applyLook(false)
    }

    /** Once per process: Android 12+ keeps the app's mode itself, this only puts it back if that was lost. */
    fun applyOnStart(c: Context) {
        if (appliedOnce) return
        appliedOnce = true
        applyApp(c, Prefs(c).look)
    }

    /** Saves [mode] and switches the app and the keyboard to it at once. */
    fun set(a: Activity, mode: Int) {
        Prefs(a).look = mode
        Keyboard.link?.applyLook(keyboardDark(mode))
        if (Build.VERSION.SDK_INT >= 31) { applyApp(a, mode); return }   // Android re-creates the screen if it changes
        val want = keyboardDark(mode) ?: isPhoneDark(a)
        if (want != Brand.dark) a.recreate()
    }

    private fun keyboardDark(mode: Int) = when (mode) { LIGHT -> false; DARK -> true; else -> null }

    private fun applyApp(c: Context, mode: Int) {
        if (Build.VERSION.SDK_INT < 31) return
        c.getSystemService(UiModeManager::class.java).setApplicationNightMode(when (mode) {
            LIGHT -> UiModeManager.MODE_NIGHT_NO
            DARK -> UiModeManager.MODE_NIGHT_YES
            else -> UiModeManager.MODE_NIGHT_AUTO      // follow the phone
        })
    }

    /** The phone's own setting, ignoring Myna's override. */
    private fun isPhoneDark(c: Context) = (c.applicationContext.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}
