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
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.getSecondaryLocales
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Myna: "Bigger likely keys" (setting, off by default), the Android half; the rule is [MynaKeyTargetsMath].
 *
 * Called by the main keyboard's [KeyDetector][helium314.keyboard.keyboard.KeyDetector] after aim offsets, on the UI
 * thread, for a tap on a letter: near a key's border it may type a neighbouring letter that fits the word typed so far
 * better. The key it returns is the one shown in the key preview and typed. Only letters a-z, never from or to another
 * kind of key, never in password, URL, email, number, phone or date fields.
 *
 * The letter table ([MynaPrefixTable]) is built from the main dictionaries of the keyboard's languages on a background
 * thread of its own, once per set of languages; until it is ready taps are typed as usual. The word so far is read from
 * the composer without copying it.
 *
 * Call [init] once (App.onCreate).
 */
object MynaKeyTargets {
    private const val TAG = "MynaKeyTargets"

    private var context: Context? = null
    private var builder: ExecutorService? = null
    private val mainThread = Handler(Looper.getMainLooper())
    // UI thread only: the table in use, the languages it is (being) built for, and the build asked for last
    private var table: MynaPrefixTable? = null
    private var tableLocales: List<Locale> = emptyList()
    private var generation = 0

    /** The composer of the word being typed (set by InputLogic). */
    @JvmStatic var composer: WordComposer? = null

    private var active = false
    private var keyWidth = 1f
    private var keyHeight = 1f

    fun init(context: Context) {
        this.context = context.applicationContext
    }

    /**
     * The main keyboard changed: on only with the setting, on letter layouts, in text fields that are not passwords.
     */
    @JvmStatic
    fun setKeyboard(keyboard: Keyboard, enabled: Boolean, isPasswordField: Boolean) {
        val id = keyboard.mId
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
        val c = composer
        if (c != null && c.isComposingWord) {
            val s = c.typedWordSequence
            for (i in 0 until s.length) h = h * 31 + s[i].code
            h = h * 31 + s.length
        }
        return h
    }

    /**
     * The key to type for a tap at ([x], [y]) (keyboard coordinates, after aim offsets) whose key under the point is
     * [key]. [keyboard] gives the neighbours. Allocation-free.
     */
    @JvmStatic
    fun choose(keyboard: Keyboard, key: Key?, x: Int, y: Int): Key? {
        if (!active || key == null) return key
        val t = table ?: return key
        val letter = MynaPrefixTable.letterIndex(key.code)
        if (letter < 0) return key
        if (MynaKeyTargetsMath.isAnchored(dxOf(key, x), dyOf(key, y))) return key
        val c = composer
        val prefix = if (c != null && c.isComposingWord) MynaPrefixTable.prefixKey(c.typedWordSequence) else 0L
        if (prefix == MynaPrefixTable.NO_PREFIX || t.logP(prefix, letter).isNaN()) return key
        var best = key
        var bestScore = MynaKeyTargetsMath.score(dxOf(key, x), dyOf(key, y), t.logP(prefix, letter))
        val keys = keyboard.getNearestKeys(x, y)
        for (i in 0 until keys.size) {
            val k = keys[i]
            if (k === key) continue
            val l = MynaPrefixTable.letterIndex(k.code)
            if (l < 0) continue
            val s = MynaKeyTargetsMath.score(dxOf(k, x), dyOf(k, y), t.logP(prefix, l))
            if (s > bestScore) {
                bestScore = s
                best = k
            }
        }
        return best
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
            val built = runCatching { buildTable(ctx, locales) }
                .onFailure { Log.w(TAG, "could not build the letter table", it) }.getOrNull()
            mainThread.post { if (gen == generation) table = built }
        }
    }

    /**
     * Reads the main dictionaries of [locales] (background thread). Never opens or writes the files the suggestion
     * engine maps: each dictionary is copied (from the app's assets, or from the user's own dictionary file, read only)
     * into a private file of this builder, read, and deleted. Words stream through a bounded heap.
     */
    private fun buildTable(context: Context, locales: List<Locale>): MynaPrefixTable? {
        val top = MynaTopWords()
        val dir = File(context.cacheDir, "myna_letter_table")
        dir.mkdirs()
        for ((n, locale) in locales.withIndex()) {
            val copy = File(dir, "main_$n.dict")
            try {
                if (!copyMainDictionary(context, locale, copy)) continue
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

    /**
     * Copies [locale]'s main dictionary to [target]: the user's own (imported) one if there is one, else the built-in
     * one from the app's assets. Only reads the source. False when there is none.
     */
    private fun copyMainDictionary(context: Context, locale: Locale, target: File): Boolean {
        val user = DictionaryInfoUtils.getCachedDictsForLocale(locale, context).firstOrNull {
            it.name.startsWith(Dictionary.TYPE_MAIN) && it.name.endsWith(DictionaryInfoUtils.USER_DICTIONARY_SUFFIX)
        }
        val input = if (user != null) FileInputStream(user) else {
            val assets = DictionaryInfoUtils.getAssetsDictionaryList(context).orEmpty()
                .filter { it.startsWith(Dictionary.TYPE_MAIN + "_") }
            val name = LocaleUtils.getBestMatch(locale, assets) { DictionaryInfoUtils.extractLocaleFromAssetsDictionaryFile(it) }
                ?: return false
            context.assets.open(DictionaryInfoUtils.ASSETS_DICTIONARY_FOLDER + File.separator + name)
        }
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
