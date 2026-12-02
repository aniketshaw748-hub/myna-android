// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import com.android.inputmethod.latin.BinaryDictionary
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardMode
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.dictionary.DictionaryFactory
import helium314.keyboard.latin.dictionary.DictionaryInfoUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.getSecondaryLocales
import java.io.File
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
    @Volatile private var table: MynaPrefixTable? = null
    /** The languages the table is (being) built for. */
    @Volatile private var tableLocales: List<Locale> = emptyList()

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

    private fun build(locales: List<Locale>) {
        val ctx = context ?: return
        val b = builder ?: Executors.newSingleThreadExecutor { r ->
            Thread(r, "MynaKeyTargets").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }.also { builder = it }
        b.execute {
            if (tableLocales != locales) return@execute // superseded before it started
            val built = runCatching { buildTable(ctx, locales) }
                .onFailure { Log.w(TAG, "could not build the letter table", it) }.getOrNull()
            if (tableLocales == locales) table = built
        }
    }

    /** Reads the main dictionaries of [locales] (background thread). */
    private fun buildTable(context: Context, locales: List<Locale>): MynaPrefixTable? {
        val best = HashMap<String, Int>()
        for (locale in locales) {
            for (file in mainDictFiles(context, locale)) {
                val dict = BinaryDictionary(file.absolutePath, 0, file.length(), false, locale, Dictionary.TYPE_MAIN, false)
                try {
                    if (!dict.isValidDictionary) continue
                    var token = 0
                    do {
                        val result = dict.getNextWordProperty(token)
                        val property = result.mWordProperty
                        val word = property?.mWord
                        if (property != null && word != null && !property.mIsNotAWord && word.isNotEmpty()
                                && word.all { MynaPrefixTable.letterIndex(it.code) >= 0 }) {
                            val lower = word.lowercase(Locale.ROOT)
                            val p = property.probability
                            if (p > (best[lower] ?: -1)) best[lower] = p
                        }
                        token = result.mNextToken
                    } while (token != 0)
                } finally {
                    dict.close()
                }
            }
        }
        if (best.isEmpty()) return null
        val words = best.keys.toList()
        return MynaPrefixTable.build(words, IntArray(words.size) { best[words[it]]!! })
    }

    /** The main dictionary files for [locale]: the user's own or downloaded first, else the built-in one. */
    private fun mainDictFiles(context: Context, locale: Locale): List<File> {
        val (extracted, assets) = DictionaryFactory.getAvailableDictsForLocale(locale, context, false)
        val cached = extracted.filter { it.name.startsWith(Dictionary.TYPE_MAIN) }
        if (cached.isNotEmpty()) return cached
        return assets.filter { it.startsWith(Dictionary.TYPE_MAIN + "_") }
            .mapNotNull { DictionaryInfoUtils.extractAssetsDictionary(it, locale, context) }
    }
}
