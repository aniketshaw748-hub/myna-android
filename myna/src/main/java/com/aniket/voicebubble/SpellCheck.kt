// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.textservice.TextServicesManager

/**
 * The phone's spell checker (the red underline in text boxes) is chosen in the phone's settings, not by the keyboard.
 * Most phones use Gboard's, which does not know the words Myna taught (your Words, imported and learned words), so it
 * marks them wrong. Myna ships its own spell checker (the keyboard's), which knows them. An app may not change the
 * setting itself, so Myna's Settings shows a row that opens the right system page.
 */
object SpellCheck {
    /** The system page that lists spell checkers. Not every phone has it under this name (some skins rename it). */
    private val SPELL_CHECKERS_PAGE = ComponentName("com.android.settings", "com.android.settings.Settings\$SpellCheckersSettingsActivity")

    /** True when the phone's spell checker is on and is Myna's. */
    fun isMynas(c: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val tsm = c.getSystemService(TextServicesManager::class.java) ?: return false
            return tsm.isSpellCheckerEnabled && tsm.currentSpellCheckerInfo?.packageName == c.packageName
        }
        // Android 9-11: the same setting, read directly (allowed for apps on these versions).
        return runCatching {
            val current = Settings.Secure.getString(c.contentResolver, "selected_spell_checker") ?: return false
            val enabled = Settings.Secure.getInt(c.contentResolver, "spell_checker_enabled", 1) != 0
            enabled && ComponentName.unflattenFromString(current)?.packageName == c.packageName
        }.getOrDefault(false)
    }

    /** Opens the phone's spell checker page, or its language and keyboard page where that one is missing. */
    fun open(a: Activity) {
        val direct = Intent(Intent.ACTION_MAIN).setComponent(SPELL_CHECKERS_PAGE)
        if (runCatching { a.startActivity(direct) }.isSuccess) return
        runCatching { a.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
    }
}
