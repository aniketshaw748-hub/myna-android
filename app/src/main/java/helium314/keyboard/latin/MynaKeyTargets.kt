// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.android.inputmethod.latin.BinaryDictionary
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardMode
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.common.LocaleUtils
import helium314.keyboard.latin.dictionary.DictionaryInfoUtils
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.getSecondaryLocales
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Myna: "Bigger likely keys" (setting), the Android half; the rule is [MynaKeyTargetsMath], what it learned from the
 * user [MynaLetterModel].
 *
 * Called by the main keyboard's [KeyDetector][helium314.keyboard.keyboard.KeyDetector] after aim offsets, on the UI
 * thread, for a tap on a letter: near a key's border it may type a neighbouring letter that fits the word typed so far
 * clearly better ([MynaKeyTargetsMath.MARGIN]). The key it returns is the one shown in the key preview and typed;
 * nothing is drawn differently. Only letters a-z, never from or to another kind of key, never in password, URL, email,
 * number, phone or date fields, never for the tap right after a backspace inside the word (the user is retyping).
 *
 * The letter table ([MynaPrefixTable]) is built from the main dictionaries of the keyboard's languages on a background
 * thread of its own, once per set of languages; until it is ready taps are typed as usual. The word so far is read from
 * the composer without copying it. With "Personalized suggestions" on (and not incognito), the user's own letter
 * counts and the previous word are mixed in ([MynaLetterModel.blend]), learned from kept words only ([MynaKept]), and a
 * reassignment the user at once backspaces and retypes as the key under the finger weakens that key pair ([onTyped]).
 * The model is saved to `files/myna/letter_model.bin` (binary, not in any backup, never in analytics; the older
 * `letter_model.txt` is read once and removed) on one writer thread, when the keyboard hides and every
 * [SAVE_EVERY_WORDS] kept words. The built letter table is kept in `files/myna/letter_table_*.bin`, keyed by the
 * languages, their dictionary files and the app version, and read back in a few milliseconds after a restart.
 *
 * Call [init] once (App.onCreate).
 */
object MynaKeyTargets {
    private const val TAG = "MynaKeyTargets"
    /** Kept words between two saves (also saved whenever the keyboard hides: [saveNow]). */
    private const val SAVE_EVERY_WORDS = 200
    /** Cached letter tables kept for different sets of languages. */
    private const val MAX_TABLE_FILES = 3

    private var context: Context? = null
    private var builder: ExecutorService? = null
    private val mainThread = Handler(Looper.getMainLooper())
    // UI thread only: the table in use, the languages it is (being) built for, and the build asked for last
    private var table: MynaPrefixTable? = null
    private var tableLocales: List<Locale> = emptyList()
    private var generation = 0

    /** The composer of the word being typed (set by InputLogic). */
    @JvmStatic var composer: WordComposer? = null
    /** The box's text before the cursor, from the connection's cache (never a call to the app), set by InputLogic. */
    @JvmStatic var connection: RichInputConnection? = null
    /** The box composes words (suggestions on): only there is a tap with no word started a word's first letter. */
    private var fieldComposes = false

    private var active = false
    /** The user's own counts may be used and taught (personalized suggestions on, not incognito). */
    private var personal = false
    private var keyWidth = 1f
    private var keyHeight = 1f

    // ---- what was learned (UI thread), its file and writer ----
    private var model = MynaLetterModel()
    private var modelVersion = 0
    private var file: File? = null
    /** The older text form of the model: read once when there is no binary file, deleted after the first save. */
    private var legacyFile: File? = null
    private var writer: ExecutorService? = null
    /** Learned since the last save. */
    private var dirty = false
    private val toWrite = AtomicReference<MynaLetterModel.Snapshot?>(null)
    @Volatile private var fromDisk: MynaLetterModel? = null
    @Volatile private var loaded = false
    private var adopted = false
    private var unsavedWords = 0

    // ---- self-correction (UI thread) ----
    private var lastGeo = -1          // the last choice: letter under the finger, and letter typed
    private var lastTyped = -1
    private var flipFrom = -1         // a reassigned letter was typed ([FLIP_TYPED]) or then backspaced ([FLIP_DELETED])
    private var flipTo = -1
    private var flipState = 0
    private const val FLIP_TYPED = 1
    private const val FLIP_DELETED = 2
    /** The next tap types the key under it: the user just backspaced inside the word. */
    private var suppressNext = false
    /** Reassignments in the word being typed (pair indices), and in the word held back until the next commit. */
    private val wordFlips = IntArray(32)
    private var wordFlipCount = 0
    private val heldFlips = IntArray(32)
    private var heldFlipCount = 0
    private var lettersTyped = 0

    fun init(context: Context) {
        this.context = context.applicationContext
        val dir = File(context.filesDir, "myna")
        val f = File(dir, "letter_model.bin")
        val legacy = File(dir, "letter_model.txt")
        legacyFile = legacy
        file = f
        val w = Executors.newSingleThreadExecutor { r ->
            Thread(r, "MynaKeyTargetsWriter").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }
        writer = w
        w.execute {
            // the binary file; if it is missing or unreadable, the old text file once (a bad file never crashes)
            fromDisk = runCatching { if (f.isFile) MynaLetterModel.fromBytes(f.readBytes()) else null }.getOrNull()
                ?: runCatching { if (legacy.isFile) MynaLetterModel.parse(legacy.readText()) else null }.getOrNull()
            loaded = true
        }
    }

    /** The file was read: start from it (UI thread; learning waits for this, so nothing is learned twice or lost). */
    private fun adoptLoaded() {
        if (adopted || !loaded) return
        fromDisk?.let { model = it }
        fromDisk = null
        adopted = true
        modelVersion++
    }

    /**
     * The main keyboard changed: on only with the setting, on letter layouts, in text fields that are not passwords.
     */
    @JvmStatic
    fun setKeyboard(keyboard: Keyboard, enabled: Boolean, isPasswordField: Boolean) {
        adoptLoaded()
        val id = keyboard.mId
        val sv = runCatching { Settings.getValues() }.getOrNull()
        personal = sv != null && sv.mUsePersonalizedDicts && !sv.mIncognitoModeEnabled
        fieldComposes = sv != null && sv.needsToLookupSuggestions()
        // whole-phrase suggestions learn only in ordinary text fields (the mode is the field's, also on symbols)
        MynaPhrases.setField(!isPasswordField && (id.mode == KeyboardMode.TEXT || id.mode == KeyboardMode.IM))
        active = enabled && !isPasswordField && id.element.isAlphabet
                && (id.mode == KeyboardMode.TEXT || id.mode == KeyboardMode.IM)
        keyWidth = keyboard.mMostCommonKeyWidth.coerceAtLeast(1).toFloat()
        keyHeight = keyboard.mMostCommonKeyHeight.coerceAtLeast(1).toFloat()
        if (!active) return
        val locales = listOf(id.subtype.locale) + getSecondaryLocales(id.subtype.rawSubtype.extraValue)
        if (locales != tableLocales) {
            tableLocales = locales
            table = null
            build(locales)
        }
    }

    /** Changes whenever [choose] could answer differently for the same point (KeyDetector caches the last tap). */
    @JvmStatic
    fun stamp(): Int {
        if (!active) return 0
        val t = table ?: return 1
        var h = System.identityHashCode(t)
        h = h * 31 + modelVersion
        h = h * 31 + (if (suppressNext) 1 else 0) + (if (personal) 2 else 0)
        val c = composer
        if (c != null && c.isComposingWord) {
            val s = c.typedWordSequence
            for (i in 0 until s.length) h = h * 31 + s[i].code
            h = h * 31 + s.length
        } else {
            if (personal) h = h * 31 + MynaLetterModel.wordKey(MynaKept.lastWord).hashCode()
            // a word start or the middle of an uncomposed word (see choose)
            val ic = connection
            h = h * 31 + (ic?.codePointBeforeCursor ?: -2) + (if (fieldComposes) 7 else 0)
        }
        return h
    }

    /**
     * The key to type for a tap at ([x], [y]) (keyboard coordinates, after aim offsets) whose key under the point is
     * [key]. [keyboard] gives the neighbours. Allocation-free.
     */
    @JvmStatic
    fun choose(keyboard: Keyboard, key: Key?, x: Int, y: Int): Key? {
        lastGeo = -1
        if (!active || key == null) return key
        val t = table ?: return key
        val letter = MynaPrefixTable.letterIndex(key.code)
        if (letter < 0) return key
        lastGeo = letter
        lastTyped = letter
        if (suppressNext) return key
        val dxK = dxOf(key, x)
        val dyK = dyOf(key, y)
        if (MynaKeyTargetsMath.isAnchored(dxK, dyK)) return key
        val c = composer
        val composing = c != null && c.isComposingWord
        if (!composing) {
            // no word being composed: a word's first letter only at a real word start in a box that composes words
            val ic = connection
            if (!MynaKeyTargetsMath.mayGuessWordStart(fieldComposes, ic != null && ic.expectedSelectionStart >= 0,
                    ic?.codePointBeforeCursor ?: -1)) return key
        }
        val prefix = if (composing) MynaPrefixTable.prefixKey(c!!.typedWordSequence) else 0L
        if (prefix == MynaPrefixTable.NO_PREFIX) return key
        val previous = if (!composing && personal) MynaLetterModel.wordKey(MynaKept.lastWord) else MynaLetterModel.NO_WORD
        val lpK = logP(t, prefix, letter, previous)
        if (lpK.isNaN()) return key
        var best = key
        var bestGain = MynaKeyTargetsMath.MARGIN
        val keys = keyboard.getNearestKeys(x, y)
        for (i in 0 until keys.size) {
            val k = keys[i]
            if (k === key) continue
            val l = MynaPrefixTable.letterIndex(k.code)
            if (l < 0 || l == letter) continue
            val lp = logP(t, prefix, l, previous)
            if (lp.isNaN()) continue
            val strength = if (personal) model.strength(letter, l) else 1f
            val g = MynaKeyTargetsMath.gain(dxOf(k, x), dyOf(k, y), lp, dxK, dyK, lpK, strength)
            if (g > bestGain) {
                bestGain = g
                best = k
                lastTyped = l
            }
        }
        return best
    }

    /** The language term: the dictionary's, with the user's own counts and previous word mixed in when allowed. */
    private fun logP(t: MynaPrefixTable, prefix: Long, letter: Int, previous: Long): Float {
        val dict = t.logP(prefix, letter)
        if (!personal) return dict
        val p = model.blend(prefix, letter, dict)
        return if (prefix == 0L) model.blendFirst(previous, letter, p) else p
    }

    // ---- learning and self-correction (UI thread, from MynaAim's hooks via MynaKept) ----

    /** From MynaAim.onTap: the keyboard typed [code] (after handling it). */
    @JvmStatic
    fun onTyped(code: Int) {
        if (code <= 0) return
        val l = MynaPrefixTable.letterIndex(code)
        suppressNext = false
        if (l < 0) { flipState = 0; lastGeo = -1; return }
        // the retyped letter after backspacing a reassignment: that reassignment was wrong
        if (flipState == FLIP_DELETED && l == flipFrom && personal) adoptLoaded()
        if (flipState == FLIP_DELETED && l == flipFrom && personal && adopted) { // never before the file was read
            model.onWrongFlip(flipFrom, flipTo)
            modelVersion++
            dirty = true // saved when the keyboard hides
        }
        flipState = 0
        val flipped = lastGeo >= 0 && lastTyped == l && lastGeo != l
        if (flipped) {
            flipState = FLIP_TYPED
            flipFrom = lastGeo
            flipTo = l
            if (wordFlipCount < wordFlips.size) wordFlips[wordFlipCount++] = (lettersTyped shl 10) or (lastGeo * 26 + l)
        }
        lettersTyped++
        lastGeo = -1
    }

    /** From MynaAim.onDeleteInWord: backspace inside the word being typed ([wholeWord]: all of it). */
    @JvmStatic
    fun onDeleteInWord(wholeWord: Boolean) {
        // one backspace: a word of one letter goes whole, and it may be that letter which was reassigned
        val oneLetter = !wholeWord || lettersTyped <= 1
        flipState = if (flipState == FLIP_TYPED && oneLetter) FLIP_DELETED else 0
        suppressNext = oneLetter
        lettersTyped = if (wholeWord) 0 else maxOf(0, lettersTyped - 1)
        while (wordFlipCount > 0 && (wordFlips[wordFlipCount - 1] shr 10) >= lettersTyped) wordFlipCount--
    }

    /** From MynaKept: a word was committed; its reassignments wait with it until it is kept. */
    fun onWordCommitted(committed: CharSequence, typed: CharSequence, mayLearn: Boolean) {
        heldFlipCount = 0
        if (mayLearn && committed.toString().equals(typed.toString(), ignoreCase = true)) {
            System.arraycopy(wordFlips, 0, heldFlips, 0, wordFlipCount)
            heldFlipCount = wordFlipCount
        }
        wordFlipCount = 0
        lettersTyped = 0
        flipState = 0
        suppressNext = false
    }

    /** From MynaKept: the word held back was not kept. */
    fun forgetHeld() {
        heldFlipCount = 0
        wordFlipCount = 0
        lettersTyped = 0
        flipState = 0
    }

    /** From MynaKept: [word] was kept, typed after [previous] (null: none). [batch]: swiped (not taught, like aim). */
    fun onKept(word: String, previous: String?, batch: Boolean) {
        adoptLoaded()
        // MynaSecretSession: a vault password was typed into this box, nothing is learned until the box changes
        if (!personal || !adopted || MynaSecretSession.isActive()) { heldFlipCount = 0; return }
        for (i in 0 until heldFlipCount) {
            val p = heldFlips[i] and 0x3ff
            model.onKeptFlip(p / 26, p % 26)
        }
        heldFlipCount = 0
        if (batch) return
        if (!model.learnWord(word.lowercase(), previous?.lowercase())) return
        model.onKeptWord()
        modelVersion++
        dirty = true
        if (++unsavedWords >= SAVE_EVERY_WORDS) save()
    }

    /** Forget what was learned (the settings' "Reset what it learned"), also on disk. UI thread. */
    @JvmStatic
    fun reset() {
        model = MynaLetterModel()
        adopted = true
        fromDisk = null
        heldFlipCount = 0
        wordFlipCount = 0
        flipState = 0
        modelVersion++
        save()
    }

    /** [reset] from any thread (MynaLearnedWords.clearLearning: personalisation off or history cleared). */
    @JvmStatic
    fun resetFromAnyThread() {
        if (Looper.myLooper() == Looper.getMainLooper()) reset() else mainThread.post { reset() }
    }

    /** The keyboard hid or the service ends: what was learned since the last save is written (UI thread). */
    @JvmStatic
    fun saveNow() {
        if (dirty) save()
    }

    /**
     * Memory is low: the letter table goes (it is read back from its file in milliseconds at the next keyboard). The
     * model stays: it is what was learned. UI thread.
     */
    @JvmStatic
    fun onTrimMemory() {
        generation++ // a build or load running now is not installed
        table = null
        tableLocales = emptyList()
    }

    /**
     * Queue the model for the writer: copied here (only the entries in use: the UI thread owns the model), written
     * there in binary (no text is built).
     */
    private fun save() {
        unsavedWords = 0
        dirty = false
        val f = file ?: return
        val w = writer ?: return
        toWrite.set(model.snapshot())
        val legacy = legacyFile
        w.execute {
            val snapshot = toWrite.getAndSet(null) ?: return@execute // a later job already wrote a newer one
            if (!writeBytesAtomically(f, snapshot.toBytes())) {
                Log.w(TAG, "could not save the letter model")
                toWrite.compareAndSet(null, snapshot)
            } else legacy?.delete() // the old text form is not needed any more
        }
    }

    private fun dxOf(key: Key, x: Int) = (x - (key.x + key.width / 2f)) / keyWidth
    private fun dyOf(key: Key, y: Int) = (y - (key.y + key.height / 2f)) / keyHeight

    /**
     * Builds the table for [locales] in the background and publishes it on the UI thread only if no other build was
     * asked for in the meantime ([generation] still matches), so a finished build never installs the previous
     * languages' table.
     */
    private fun build(locales: List<Locale>) {
        val ctx = context ?: return
        val gen = ++generation
        val b = builder ?: Executors.newSingleThreadExecutor { r ->
            Thread(r, "MynaKeyTargets").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }.also { builder = it }
        b.execute {
            val built = runCatching { loadOrBuildTable(ctx, locales) }
                .onFailure { Log.w(TAG, "could not build the letter table", it) }.getOrNull()
            mainThread.post { if (gen == generation) table = built }
        }
    }

    /** Where a main dictionary is read from: the user's own (imported) file, or a built-in asset. */
    private class DictSource(val userFile: File?, val asset: String?) {
        /** What the cached table depends on: the file's path, size and time, or the asset's name (with the app version). */
        fun describe(): String = userFile?.let { "u:${it.absolutePath}:${it.length()}:${it.lastModified()}" } ?: "a:$asset"
    }

    private fun tableDir(context: Context) = File(context.filesDir, "myna")

    /**
     * The table for [locales]: read from its cache file when that was built from the same languages, dictionary files
     * and app version (a few milliseconds), else built from the dictionaries and written for next time. A cut or
     * corrupt file is rebuilt, never trusted.
     */
    private fun loadOrBuildTable(context: Context, locales: List<Locale>): MynaPrefixTable? {
        val sources = locales.map { mainDictionarySource(context, it) }
        val key = buildString {
            append("t").append(MynaPrefixTable.FILE_FORMAT).append('|').append(BuildConfig.VERSION_CODE)
            for ((i, l) in locales.withIndex()) append('|').append(l.toLanguageTag()).append('=').append(sources[i]?.describe() ?: "none")
        }
        val dir = tableDir(context)
        val f = File(dir, "letter_table_" + Integer.toHexString(locales.joinToString(",") { it.toLanguageTag() }.hashCode()) + ".bin")
        if (f.isFile) {
            runCatching { MynaPrefixTable.fromBytes(f.readBytes(), key) }.getOrNull()?.let {
                f.setLastModified(System.currentTimeMillis())
                return it
            }
        }
        val built = buildTable(context, locales, sources) ?: return null
        if (writeBytesAtomically(f, built.toBytes(key))) {
            // tables for other sets of languages: the newest few stay
            dir.listFiles { x -> x.name.startsWith("letter_table_") && x.name.endsWith(".bin") }
                ?.sortedByDescending { it.lastModified() }?.drop(MAX_TABLE_FILES)?.forEach { it.delete() }
        }
        return built
    }

    /**
     * Reads the main dictionaries of [locales] (background thread). Never opens or writes the files the suggestion
     * engine maps: each dictionary is copied (from the app's assets, or from the user's own dictionary file, read only)
     * into a private file of this builder, read, and deleted. Words stream through a bounded heap.
     */
    private fun buildTable(context: Context, locales: List<Locale>, sources: List<DictSource?>): MynaPrefixTable? {
        val top = MynaTopWords()
        val dir = File(context.cacheDir, "myna_letter_table")
        dir.mkdirs()
        for ((n, locale) in locales.withIndex()) {
            val copy = File(dir, "main_$n.dict")
            try {
                val source = sources.getOrNull(n) ?: continue
                if (!copyMainDictionary(context, locale, source, copy)) continue
                val dict = BinaryDictionary(copy.absolutePath, 0, copy.length(), false, locale, Dictionary.TYPE_MAIN, false)
                try {
                    if (!dict.isValidDictionary) continue
                    var token = 0
                    do {
                        val result = dict.getNextWordProperty(token)
                        val property = result.mWordProperty
                        val word = property?.mWord
                        if (property != null && word != null && !property.mIsNotAWord && MynaPrefixTable.isTableWord(word))
                            top.offer(word, property.probability)
                        token = result.mNextToken
                    } while (token != 0)
                } finally {
                    dict.close()
                }
            } finally {
                copy.delete()
            }
        }
        return MynaPrefixTable.build(top)
    }

    /** [locale]'s main dictionary: the user's own (imported) one if there is one, else the built-in asset; null: none. */
    private fun mainDictionarySource(context: Context, locale: Locale): DictSource? {
        val user = DictionaryInfoUtils.getCachedDictsForLocale(locale, context).firstOrNull {
            it.name.startsWith(Dictionary.TYPE_MAIN) && it.name.endsWith(DictionaryInfoUtils.USER_DICTIONARY_SUFFIX)
        }
        if (user != null) return DictSource(user, null)
        val assets = DictionaryInfoUtils.getAssetsDictionaryList(context).orEmpty()
            .filter { it.startsWith(Dictionary.TYPE_MAIN + "_") }
        val name = LocaleUtils.getBestMatch(locale, assets) { DictionaryInfoUtils.extractLocaleFromAssetsDictionaryFile(it) }
            ?: return null
        return DictSource(null, name)
    }

    /** Copies the main dictionary [source] (of [locale]) to [target]. Only reads the source. False when it fails. */
    private fun copyMainDictionary(context: Context, locale: Locale, source: DictSource, target: File): Boolean {
        val input = source.userFile?.let { FileInputStream(it) }
            ?: context.assets.open(DictionaryInfoUtils.ASSETS_DICTIONARY_FOLDER + File.separator + (source.asset ?: return false))
        // bounded copy: a dictionary over MAX_DICT_BYTES is skipped, because the native word iterator first lists every
        // word (one int each) before yielding any, so memory then grows with the dictionary
        var total = 0L
        input.use { inp ->
            FileOutputStream(target).use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > MAX_DICT_BYTES) {
                        Log.i(TAG, "main dictionary for $locale is over ${MAX_DICT_BYTES shr 20} MB: not used for the letter table")
                        return false
                    }
                    out.write(buffer, 0, n)
                }
            }
        }
        return total > 0
    }

    /** Largest dictionary read (the shipped ones are 0.7-3.4 MB). */
    private const val MAX_DICT_BYTES = 8L shl 20
}
