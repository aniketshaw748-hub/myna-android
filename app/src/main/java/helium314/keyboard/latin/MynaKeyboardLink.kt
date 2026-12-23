// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.ContentValues
import android.content.Context
import android.os.SystemClock
import android.provider.UserDictionary
import android.view.inputmethod.InputMethodManager
import androidx.core.content.edit
import com.aniket.voicebubble.KeyboardLink
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.latin.common.Constants.Separators
import helium314.keyboard.latin.common.Constants.Subtype.ExtraValue
import helium314.keyboard.latin.define.DecoderSpecificConstants
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.dictionary.DictionaryFactory
import helium314.keyboard.latin.dictionary.ExpandableDictionaryUtils
import helium314.keyboard.latin.dictionary.UserBinaryDictionary
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsSubtype
import helium314.keyboard.latin.settings.SettingsSubtype.Companion.toSettingsSubtype
import helium314.keyboard.latin.utils.ChecksumCalculator
import helium314.keyboard.latin.utils.JniUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.SubtypeUtilsAdditional
import helium314.keyboard.latin.utils.getSecondaryLocales
import helium314.keyboard.latin.utils.locale
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.protectedPrefs
import java.io.File
import java.util.Locale

/**
 * The keyboard's side of Myna's [KeyboardLink]: Hinglish as a second language on English, teaching words, and asking
 * whether a word is an ordinary dictionary word, and installing Google's swipe library. Registered once in [App].
 *
 * Words are written to Android's own personal dictionary (UserDictionary), the store HeliBoard's
 * [UserBinaryDictionary] already reads and its "Personal dictionary" screen edits. So taught words show up there
 * (the user can see and delete them), survive a reinstall of the keyboard's own data, are used for every language
 * (locale is left empty), and need no new storage. The cost: Android only lets the enabled keyboard read and write that
 * dictionary, so nothing is saved until Myna is enabled as a keyboard (checked in [canUsePersonalDictionary]).
 * Phones with no personal dictionary at all get the words in the keyboard's own store instead ([MynaLearnedWords]),
 * which [UserBinaryDictionary] reads too (words only: shortcuts need the system dictionary).
 */
class MynaKeyboardLink(context: Context) : KeyboardLink {
    private val context: Context = context.applicationContext

    // ---- sentences and contacts ---------------------------------------------------------------------------------

    /** The user's own chat lines go to user history as word sequences (MynaHistoryFeed), in memory until the keys run. */
    override fun learnSentences(lines: List<String>): Int = MynaHistoryFeed.learnLines(lines)

    /**
     * HeliBoard's "Use contact names" (off by default), only ever on with the contacts permission granted: Myna's
     * Settings asks for the permission before turning it on. The keyboard reloads its dictionaries on the change.
     */
    override var contactNames: Boolean
        get() = context.prefs().getBoolean(Settings.PREF_USE_CONTACTS, Defaults.PREF_USE_CONTACTS) && contactsGranted()
        set(value) {
            context.prefs().edit { putBoolean(Settings.PREF_USE_CONTACTS, value && contactsGranted()) }
        }

    private fun contactsGranted() = helium314.keyboard.latin.permissions.PermissionsUtil.checkAllPermissionsGranted(
        context, android.Manifest.permission.READ_CONTACTS)

    // ---- Hinglish -----------------------------------------------------------------------------------------------

    /**
     * True when at least one enabled English layout also suggests and corrects Hinglish. Setting it adds or removes
     * Hinglish (hi-Latn) as a secondary language on every enabled English layout, leaving any other secondary
     * languages the user picked by hand alone. Stored in the keyboard's own subtype preferences, so it survives
     * restarts and shows in Keyboard settings > Languages. Call the setter from the main thread.
     */
    override var hinglish: Boolean
        get() = runCatching { englishSubtypes().any { s -> getSecondaryLocales(s.extraValue).any(::isHinglish) } }
            .getOrElse { Log.w(TAG, "could not read Hinglish state", it); false }
        set(value) {
            runCatching { applyHinglish(value) }.onFailure { Log.w(TAG, "could not set Hinglish to $value", it) }
        }

    private fun applyHinglish(on: Boolean) {
        // A keyboard still on the phone's default languages gets them written down by changeAdditionalSubtype itself,
        // so the changed layout stays enabled and selected (the same path as the keyboard's own layout settings).
        for (subtype in englishSubtypes()) { // a copy: changeAdditionalSubtype reloads the enabled list
            val from = subtype.toSettingsSubtype()
            val current = getSecondaryLocales(from.extraValues)
            val others = current.filterNot(::isHinglish)
            val wanted = if (on) others + HINGLISH else others
            if (wanted == current) continue
            val to = if (wanted.isEmpty()) from.without(ExtraValue.SECONDARY_LOCALES)
                else from.with(ExtraValue.SECONDARY_LOCALES, wanted.joinToString(Separators.KV) { it.toLanguageTag() })
            SubtypeUtilsAdditional.changeAdditionalSubtype(from, to, context)
        }
    }

    /**
     * 2.7: Hinglish on, once, on a phone set to India's time: it was a switch few people find, and with it off one in five
     * words of Hinglish chats is unknown to the keyboard, so it is "corrected" or never helped. Whoever switches it off
     * afterwards keeps it off. Main thread, after the keyboard's settings are up.
     */
    fun hinglishInIndiaOnce() {
        val prefs = context.prefs()
        if (prefs.getBoolean(HINGLISH_OFFERED, false)) return
        prefs.edit { putBoolean(HINGLISH_OFFERED, true) }
        if (java.util.TimeZone.getDefault().id in INDIA && !hinglish) hinglish = true
    }
    private val HINGLISH_OFFERED = "myna_hinglish_india_v1"
    private val INDIA = setOf("Asia/Kolkata", "Asia/Calcutta")

    private fun englishSubtypes() = SubtypeSettings.getEnabledSubtypes(true).filter { it.locale().language == "en" }

    private fun isHinglish(l: Locale) = l.language == "hi" && (l.script == "Latn" || l.country == "ZZ")

    // ---- teaching words -----------------------------------------------------------------------------------------

    /** Adds [words] to the phone's personal dictionary (all languages). Returns how many were not there before. */
    override fun addWords(words: Collection<String>): Int {
        val clean = words.asSequence().map { it.trim().replace(SPACES, " ") }.filter(::isStorable).distinct().toList()
        if (clean.isEmpty() || !canUsePersonalDictionary()) return 0
        MynaLearnedWords.noteImported(clean) // Myna: the typo clean-up never removes an imported word
        val knownWords = knownEntries()?.mapTo(hashSetOf()) { it.first }
            // the phone has no personal dictionary: keep them in the keyboard's own store (MynaLearnedWords)
            ?: return MynaLearnedWords.addToFallbackPersonalDictionary(clean)
        // words the system dictionary would not take go to the keyboard's own store too, so none is lost
        return insert(clean.filter { it !in knownWords }.map { it to null }) { failed ->
            MynaLearnedWords.addToFallbackPersonalDictionary(failed.map { it.first })
        }
    }

    /**
     * Adds typing shortcuts (typed shortcut -> word, e.g. "omw" -> "on my way") to the phone's personal dictionary,
     * the way Gboard's own shortcuts work. Returns how many were new.
     */
    override fun addShortcuts(shortcuts: Map<String, String>): Int {
        val clean = shortcuts.entries.asSequence()
            .map { it.value.trim().replace(SPACES, " ") to it.key.trim() }
            .filter { (word, shortcut) -> isStorable(word) && shortcut.isNotEmpty() && isStorable(shortcut) && shortcut != word }
            .distinct().toList()
        if (clean.isEmpty() || !canUsePersonalDictionary()) return 0
        val known = knownEntries() ?: return 0
        return insert(clean.filter { it !in known })
    }

    /**
     * Inserts (word, shortcut) rows; returns how many were written. Rows of a batch the system dictionary did not take
     * go to [onFailed], which returns how many of them it kept instead.
     */
    private fun insert(rows: List<Pair<String, String?>>, onFailed: ((List<Pair<String, String?>>) -> Int)? = null): Int {
        if (rows.isEmpty()) return 0
        var written = 0
        for (chunk in rows.chunked(500)) {
            val values = chunk.map { (word, shortcut) ->
                ContentValues(5).apply {
                    put(UserDictionary.Words.WORD, word)
                    put(UserDictionary.Words.FREQUENCY, FREQUENCY)
                    putNull(UserDictionary.Words.LOCALE) // all languages, English and Hinglish alike
                    put(UserDictionary.Words.APP_ID, 0)
                    if (shortcut == null) putNull(UserDictionary.Words.SHORTCUT) else put(UserDictionary.Words.SHORTCUT, shortcut)
                }
            }.toTypedArray()
            // Some phones have no personal dictionary at all ("Unknown URL content://user_dictionary/words").
            val n = runCatching { context.contentResolver.bulkInsert(UserDictionary.Words.CONTENT_URI, values) }
                .onFailure { Log.w(TAG, "could not add words to the personal dictionary", it) }
                .getOrDefault(0)
            written += when {
                onFailed == null || n >= chunk.size -> n
                n <= 0 -> onFailed(chunk)
                else -> { // only some rows were taken: ask which, and keep the rest in the keyboard's own store
                    val saved = knownEntries()?.mapTo(hashSetOf()) { it.first }
                    if (saved == null) onFailed(chunk) // cannot tell which: keep them all there (counted once)
                    else n + onFailed(chunk.filter { it.first !in saved })
                }
            }
        }
        // The keyboard reloads its copy of the personal dictionary next time it needs it (same as StuffReceiver's
        // observer does, which only listens while the keyboard is running).
        if (written > 0) ExpandableDictionaryUtils.setNeedsUpdate(UserBinaryDictionary.NAME)
        return written
    }

    /**
     * (word, shortcut) of every personal-dictionary row that applies to a language in use (or to all languages),
     * null if the dictionary can't be read: it throws, or gives no cursor (what a phone without one may do).
     */
    private fun knownEntries(): Set<Pair<String, String?>>? {
        val languages = usedLocales().mapTo(hashSetOf()) { it.language }
        return runCatching {
            context.contentResolver.query(
                UserDictionary.Words.CONTENT_URI,
                arrayOf(UserDictionary.Words.WORD, UserDictionary.Words.SHORTCUT, UserDictionary.Words.LOCALE),
                null, null, null
            )?.use { c ->
                val out = HashSet<Pair<String, String?>>(c.count * 2)
                while (c.moveToNext()) {
                    val word = c.getString(0) ?: continue
                    val shortcut = c.getString(1)?.takeIf { it.isNotEmpty() }
                    val locale = c.getString(2)
                    if (locale.isNullOrEmpty() || locale.substringBefore('_').lowercase(Locale.ROOT) in languages)
                        out.add(word to shortcut)
                }
                out
            }
        }.onFailure { Log.w(TAG, "could not read the personal dictionary", it) }.getOrNull()
    }

    /** Android lets only an enabled keyboard (or spell checker) use the personal dictionary; it fails silently otherwise. */
    private fun canUsePersonalDictionary(): Boolean = runCatching {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.enabledInputMethodList.any { it.packageName == context.packageName }
    }.getOrDefault(false)

    private fun isStorable(s: String) =
        s.isNotEmpty() && s.length <= DecoderSpecificConstants.DICTIONARY_MAX_WORD_LENGTH && s.none { it.isISOControl() }

    // ---- is it an ordinary word? ----------------------------------------------------------------------------------

    private val lock = Any()
    private var mainDicts: Map<Locale, List<Dictionary>> = emptyMap()
    private var mainDictsLoadedAt = 0L

    /**
     * True if the main dictionary of the current language(s) (the selected layout's language plus its secondary
     * languages, e.g. Hinglish) contains [word], ignoring case. Personal words, contacts and history don't count.
     * The first call may read dictionary files from disk: call it off the main thread.
     */
    override fun isWord(word: String): Boolean {
        val w = word.trim()
        if (w.isEmpty() || w.length > DecoderSpecificConstants.DICTIONARY_MAX_WORD_LENGTH) return false
        return runCatching {
            synchronized(lock) {
                val dicts = currentMainDicts()
                dicts.any { (locale, list) ->
                    val lower = w.lowercase(locale)
                    val forms = linkedSetOf(w, lower, lower.replaceFirstChar { it.titlecase(locale) }, w.uppercase(locale))
                    list.any { dict -> forms.any { dict.isInDictionary(it) } }
                }
            }
        }.onFailure { Log.w(TAG, "isWord failed for a word of length ${w.length}", it) }.getOrDefault(false)
    }

    /** Main dictionaries for [usedLocales], reopened when the languages change or every few minutes (a new dictionary may have been added). */
    private fun currentMainDicts(): Map<Locale, List<Dictionary>> {
        val locales = usedLocales()
        val fresh = SystemClock.elapsedRealtime() - mainDictsLoadedAt < DICTS_MAX_AGE_MS
        if (fresh && mainDicts.keys == locales.toSet()) return mainDicts
        mainDicts.values.flatten().forEach { runCatching { it.close() } }
        mainDicts = locales.associateWith { DictionaryFactory.getMainDictsForLocale(context, it, false) }
        mainDictsLoadedAt = SystemClock.elapsedRealtime()
        return mainDicts
    }

    /** The selected layout's language plus its secondary languages. */
    private fun usedLocales(): List<Locale> {
        val selected = SubtypeSettings.getSelectedSubtype(context.prefs())
        return (listOf(selected.locale()) + getSecondaryLocales(selected.extraValue)).distinct()
    }

    // ---- swipe typing ---------------------------------------------------------------------------------------------

    /** Google's swipe library was loaded when this process started ([JniUtils]) and gesture input is switched on. */
    override val swipeReady: Boolean
        get() = JniUtils.sHaveGestureLib &&
            context.prefs().getBoolean(Settings.PREF_GESTURE_INPUT, Defaults.PREF_GESTURE_INPUT)

    /**
     * The same steps as HeliBoard's LoadGestureLibPreference (Keyboard settings > Advanced > Load gesture typing
     * library), minus its "use it anyway" path for an unknown file and minus its exit: the checksum goes to
     * [protectedPrefs] (JniUtils reads it there at start-up), the file is copied to `filesDir/libjni_latinime.so` and
     * made read-only. [JniUtils] loads it when the process next starts. Gesture input is switched on too, in case the
     * user had turned it off.
     */
    override fun installSwipeLibrary(file: File): Boolean {
        val expected = JniUtils.expectedDefaultChecksum()
        val checksum = ChecksumCalculator.checksum(file)
        if (checksum != expected) {
            Log.w(TAG, "swipe library refused: checksum does not match the known one for this ABI")
            return false
        }
        val libFile = File(context.filesDir, JniUtils.JNI_LIB_IMPORT_FILE_NAME)
        val prefs = context.protectedPrefs()
        return runCatching {
            libFile.setWritable(true)
            libFile.delete()
            prefs.edit(commit = true) { putString(Settings.PREF_LIBRARY_CHECKSUM, checksum) }
            file.copyTo(libFile)
            libFile.setReadOnly()
            // What JniUtils will load must be the file that was checked, byte for byte.
            check(ChecksumCalculator.checksum(libFile) == expected) { "copied library does not match" }
            context.prefs().edit(commit = true) { putBoolean(Settings.PREF_GESTURE_INPUT, true) }
            true
        }.getOrElse {
            Log.w(TAG, "could not install the swipe library", it)
            libFile.setWritable(true)
            libFile.delete()
            prefs.edit(commit = true) { remove(Settings.PREF_LIBRARY_CHECKSUM) }
            false
        }
    }

    override val keyboardShowing: Boolean
        get() = KeyboardSwitcher.getInstance().mainKeyboardView?.isShown == true

    // ---- Look (day / night) ---------------------------------------------------------------------------------------

    /**
     * Uses the keyboard's own colour settings, the same ones Keyboard settings > Appearance changes
     * ([KeyboardTheme.getColorsForCurrentTheme] reads them):
     * - follow the phone: "auto day/night" on, the day and night colours as they are;
     * - always day: "auto day/night" off;
     * - always night: "auto day/night" off and Myna Night as the day colours, with the day colours they replace kept
     *   aside and put back when the user leaves Dark.
     * The keyboard's settings listener reloads the colours; [KeyboardSwitcher.reloadThemeInPlace] redraws it, in place when it is on screen.
     */
    override fun applyLook(dark: Boolean?) {
        val prefs = context.prefs()
        val day = prefs.getString(Settings.PREF_THEME_COLORS, Defaults.PREF_THEME_COLORS)
        prefs.edit {
            if (dark == true) {
                if (day != KeyboardTheme.THEME_MYNA_NIGHT) putString(PREF_DAY_COLORS_KEPT, day)
                putString(Settings.PREF_THEME_COLORS, KeyboardTheme.THEME_MYNA_NIGHT)
                putBoolean(Settings.PREF_THEME_DAY_NIGHT, false)
            } else {
                if (day == KeyboardTheme.THEME_MYNA_NIGHT)
                    putString(Settings.PREF_THEME_COLORS, prefs.getString(PREF_DAY_COLORS_KEPT, null) ?: Defaults.PREF_THEME_COLORS)
                remove(PREF_DAY_COLORS_KEPT)
                putBoolean(Settings.PREF_THEME_DAY_NIGHT, dark == null)
            }
        }
        runCatching { KeyboardSwitcher.getInstance().reloadThemeInPlace() }
            .onFailure { Log.w(TAG, "could not reload the keyboard's colours", it) }
    }

    /** Read back from the same settings [applyLook] writes: "auto day/night" on = follow the phone, else Myna Night or not. */
    override val lookDark: Boolean?
        get() {
            val prefs = context.prefs()
            if (prefs.getBoolean(Settings.PREF_THEME_DAY_NIGHT, Defaults.PREF_THEME_DAY_NIGHT)) return null
            return prefs.getString(Settings.PREF_THEME_COLORS, Defaults.PREF_THEME_COLORS) == KeyboardTheme.THEME_MYNA_NIGHT
        }

    companion object {
        private const val TAG = "MynaKeyboardLink"
        private val HINGLISH: Locale = Locale.forLanguageTag("hi-Latn")
        private val SPACES = Regex("\\s+")
        /** Android's default for a word the user adds by hand (the keyboard scales it to its own range). */
        private const val FREQUENCY = 250
        private const val DICTS_MAX_AGE_MS = 5 * 60_000L
        /** The day colours Myna Night replaced while the keyboard's look is Dark. */
        private const val PREF_DAY_COLORS_KEPT = "myna_day_colors_kept"
    }
}
