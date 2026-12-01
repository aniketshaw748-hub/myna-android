// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build

/**
 * Light or dark, twice over: Settings > Look (System / Light / Dark) is for Myna's own screens, Settings > Keyboard look
 * (and Dark keys in the keyboard's menu) is for the keyboard. The two are separate.
 *
 * The app: plain Android, no AppCompat. On Android 12 and newer the system keeps the choice for the app
 * ([UiModeManager.setApplicationNightMode]) and re-creates the screens itself; on older phones [MainActivity] starts
 * each screen in the chosen mode ([override]) and re-creates itself when the choice changes.
 *
 * The keyboard: its choice lives in the keyboard's own colour settings ([KeyboardLink.applyLook], read back with
 * [KeyboardLink.lookDark]), so the app's row and the keyboard's menu always agree.
 */
object Look {
    const val SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2

    /** Set once the keyboard got its first look (dark), so a later start never overrides the user's pick. */
    private const val KEYBOARD_LOOK_SET = "keyboard_look_set"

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
     * First looks, called at app start: the app starts Light and the keyboard starts Dark (Myna Night), whatever the
     * phone is set to, until the user picks something else. Each is set once, so a later pick is never overridden.
     *
     * Users from 2.6 to 2.8 had one Look for both. System or Dark there was their own pick (2.8 only ever saved Light by
     * itself), so the keyboard keeps it; Light could be 2.8's own default, so the keyboard goes Dark like a new user's.
     */
    fun defaults(c: Context) {
        val p = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (!p.contains("look")) Prefs(c).look = LIGHT
        if (p.getBoolean(KEYBOARD_LOOK_SET, false)) return
        val link = Keyboard.link ?: return
        if (Prefs(c).look == LIGHT) link.applyLook(true)
        p.edit().putBoolean(KEYBOARD_LOOK_SET, true).apply()
    }

    /** Once per process: Android 12+ keeps the app's mode itself, this only puts it back if that was lost. */
    fun applyOnStart(c: Context) {
        if (appliedOnce) return
        appliedOnce = true
        applyApp(c, Prefs(c).look)
    }

    /** Saves [mode] for the app's screens and switches them to it at once. The keyboard is left as it is. */
    fun set(a: Activity, mode: Int) {
        Prefs(a).look = mode
        if (Build.VERSION.SDK_INT >= 31) { applyApp(a, mode); return }   // Android re-creates the screen if it changes
        val want = dark(mode) ?: isPhoneDark(a)
        if (want != Brand.dark) a.recreate()
    }

    /** The keyboard's look as [SYSTEM], [LIGHT] or [DARK]. */
    fun keyboard(): Int = when (Keyboard.link?.lookDark) { null -> SYSTEM; false -> LIGHT; true -> DARK }

    /** Switches the keyboard to [mode] ([SYSTEM], [LIGHT] or [DARK]); the app's screens are left as they are. */
    fun setKeyboard(mode: Int) {
        Keyboard.link?.applyLook(dark(mode))
    }

    private fun dark(mode: Int) = when (mode) { LIGHT -> false; DARK -> true; else -> null }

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
