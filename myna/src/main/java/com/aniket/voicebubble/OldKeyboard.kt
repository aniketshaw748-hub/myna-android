// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.inputmethod.InputMethodManager

/**
 * The keyboard used before Myna, the one to bring words from, and the one line that says how ([line], null when it
 * has no export). Shared by the onboarding's words step and Settings > Bring your words.
 */
class OldKeyboard private constructor(val pkg: String, val name: String, val line: String?, private val settings: ComponentName?) {

    /** Opens its settings, where its export is (Gboard: Dictionary > Personal dictionary). False if it can't be opened. */
    fun open(a: Activity): Boolean {
        val intent = settings?.let { Intent().setComponent(it) } ?: a.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return runCatching { a.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    companion object {
        /** Keyboards that can hand their words over on the phone, and the line that says how. */
        private val EXPORT = mapOf(
            "com.google.android.inputmethod.latin" to "In Gboard, tap Export, then Myna.",
            "dev.patrickgold.florisboard" to "In FlorisBoard, tap Export, then Myna.",
            "com.menny.android.anysoftkeyboard" to "In AnySoftKeyboard, tap Backup, then Myna.",
        )

        private fun prefs(c: Context) = c.getSharedPreferences("onboarding", Context.MODE_PRIVATE)

        /** Remembers the keyboard in use before Myna, the first time Myna opens (it is the one to bring words from). */
        fun remember(c: Context) {
            val p = prefs(c)
            if (p.contains("prev_ime")) return
            val current = Settings.Secure.getString(c.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: return
            val pkg = ComponentName.unflattenFromString(current)?.packageName ?: return
            if (pkg != c.packageName) p.edit().putString("prev_ime", pkg).apply()
        }

        /**
         * The one saved when Myna first opened, else another keyboard that is switched on (one that can export first),
         * or null when Myna is the only keyboard.
         */
        fun find(c: Context): OldKeyboard? {
            val imm = c.getSystemService(InputMethodManager::class.java)
            val list = imm.enabledInputMethodList.filter { it.packageName != c.packageName }
            val saved = prefs(c).getString("prev_ime", null)
            val typing = list.filter { imi -> (0 until imi.subtypeCount).any { imi.getSubtypeAt(it).mode == "keyboard" } || imi.subtypeCount == 0 }
            val imi = list.firstOrNull { it.packageName == saved } ?: typing.firstOrNull { it.packageName in EXPORT } ?: typing.firstOrNull()
            val pkg = imi?.packageName ?: saved ?: return null
            val name = runCatching { imi?.loadLabel(c.packageManager)?.toString() }.getOrNull()
                ?: runCatching { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
                ?: return null
            return OldKeyboard(pkg, name, EXPORT[pkg], imi?.settingsActivity?.let { ComponentName(pkg, it) })
        }

        /** The file picker for a keyboard's export (Gboard saves PersonalDictionary.zip); any file when [anyFile]. */
        fun pickFile(a: Activity, requestCode: Int, anyFile: Boolean = false) {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            if (anyFile) intent.type = "*/*"
            else intent.setType("application/zip").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed"))
            a.startActivityForResult(intent, requestCode)
        }
    }
}

/**
 * Words brought over so far, from the phone's own dictionary and from a keyboard's export file: every word found, and
 * how many were new to the keyboard. The reading happens off the main thread; [done] is called on it.
 */
class WordsImport(private val a: Activity) {
    val found = LinkedHashSet<String>()
    var added = 0
        private set

    /** The phone's own dictionary (words other keyboards saved there). [done] gets null if it could not be read. */
    fun fromPhone(done: (VocabularyImport.Result?) -> Unit) = Thread({
        val r = runCatching { VocabularyImport.fromPhoneDictionary(a.applicationContext) }.getOrNull()
        a.runOnUiThread { r?.let(::take); done(r) }
    }, "myna-words").start()

    /** A keyboard's export or any word list. */
    fun fromFile(uri: Uri, done: (VocabularyImport.Result) -> Unit) = Thread({
        val r = VocabularyImport.read(a.applicationContext, uri)
        a.runOnUiThread { take(r); done(r) }
    }, "myna-import").start()

    private fun take(r: VocabularyImport.Result) {
        found.addAll(r.words); found.addAll(r.shortcuts.values)   // listed even when they could not be taught yet
        added += r.added
    }

    companion object {
        /** Words the picture shows before any came over. */
        val SAMPLE = listOf("Aarav", "yaar", "Behala", "accha", "Zomato", "chai", "thik hai", "kal milte", "IIT", "bhai", "Howrah")
    }
}
