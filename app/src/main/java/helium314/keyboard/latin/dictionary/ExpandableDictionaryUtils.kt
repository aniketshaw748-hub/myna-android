// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.dictionary

import android.content.Context
import helium314.keyboard.latin.define.DebugFlags
import helium314.keyboard.latin.dictionary.contacts.ContactsBinaryDictionary
import helium314.keyboard.latin.dictionary.history.UserHistoryDictionary
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs

object ExpandableDictionaryUtils {
    // Myna: read and changed from several threads (dictionary rebuilds, Myna's imports and learning): all under [lock].
    private val lock = Any()
    private val upToDateDicts = hashSetOf<String>()
    /** Myna: bumped by every [setNeedsUpdate]; a rebuild that started before a bump must not mark itself up to date. */
    private var updateGeneration = 0L
    /** Myna: the generation at which each dictionary type was last marked for update. */
    private val markedAt = hashMapOf<String, Long>()

    /** fill with dicts from file system, so we don't recreate on app start (misses changes that were made while different keyboard were active) */
    fun initUpToDateDicts(context: Context) {
        val files = context.filesDir.listFiles {
            it.isDirectory && it.name.endsWith(".dict") && !it.name.startsWith(UserHistoryDictionary.NAME)
        }!!
        val prefs = context.prefs() // SettingsValues not initialized at this point on app start
        if (!prefs.getBoolean(Settings.PREF_USE_CONTACTS, Defaults.PREF_USE_CONTACTS))
            files.forEach { if (it.name.startsWith(ContactsBinaryDictionary.NAME)) it.deleteRecursively() }
        if (!prefs.getBoolean(Settings.PREF_KEY_USE_PERSONALIZED_DICTS, Defaults.PREF_KEY_USE_PERSONALIZED_DICTS))
            files.forEach { if (it.name.startsWith(UserBinaryDictionary.NAME)) it.deleteRecursively() }
        if (!prefs.getBoolean(Settings.PREF_USE_APPS, Defaults.PREF_USE_APPS))
            files.forEach { if (it.name.startsWith(AppsBinaryDictionary.NAME)) it.deleteRecursively() }
        // Myna: the spell checker's copies ("spellcheck_...") are rebuilt once per process start. They used to miss
        // updates (see setNeedsUpdate), so an old copy on disk may lack words Myna taught; rebuilding is cheap.
        val names = files.map { it.nameWithoutExtension }.filterNot { it.startsWith("spellcheck_") }
        synchronized(lock) { upToDateDicts.addAll(names) }
    }

    /** Myna: take this before a rebuild reads its contents, and pass it to [setHasUpdated] after. */
    @JvmStatic
    fun currentGeneration(): Long = synchronized(lock) { updateGeneration }

    /**
     * Marks [dict] up to date after a rebuild that started at [generation] ([currentGeneration]). If something marked
     * it for update meanwhile, the rebuild may have missed that change, so it stays marked and is rebuilt again.
     */
    @JvmStatic
    fun setHasUpdated(dict: ExpandableBinaryDictionary, generation: Long) {
        if (dict is UserHistoryDictionary) return
        synchronized(lock) {
            val name = dict.dictName
            val missedChange = markedAt.any { (type, at) -> at > generation && matches(name, type) }
            if (!missedChange) upToDateDicts.add(name)
        }
    }

    @JvmStatic
    fun needsUpdate(dict: ExpandableBinaryDictionary) =
        dict !is UserHistoryDictionary && synchronized(lock) { !upToDateDicts.contains(dict.dictName) }

    fun setNeedsUpdate(typeName: String) {
        if (DebugFlags.DEBUG_ENABLED)
            Log.d("ExpandableDictionaryUtils", "Dictionary \"$typeName\" needs update")
        // Myna: also the spell checker's copies, named "spellcheck_<type>.<locale>", so a word just added to the
        // personal dictionary stops being underlined without waiting for a restart.
        synchronized(lock) {
            markedAt[typeName] = ++updateGeneration
            upToDateDicts.removeAll { matches(it, typeName) }
        }
    }

    /** The dictionary [name] is one of [typeName]'s (its own, or the spell checker's copy "spellcheck_<type>.<locale>"). */
    private fun matches(name: String, typeName: String) = name.startsWith(typeName) || name.contains("_$typeName.")
}
