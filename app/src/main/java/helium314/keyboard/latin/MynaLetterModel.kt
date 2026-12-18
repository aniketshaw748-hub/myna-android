// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.math.ln

/**
 * Myna: what "Bigger likely keys" learned from the user's own typing, free of Android so the JVM tests can check it
 * ([MynaKeyTargets] owns one, on the keyboard's UI thread).
 *
 * - Letter counts: how often a kept word continued its first letters (up to [MAX_DEPTH]) with each letter, and which
 *   letter started the word after a given word ("thank" then a word starting with "y"). Only words the user kept teach
 *   it ([MynaKept]): never a word from a password, incognito or no-learning field, never one dropped by backspace.
 * - [blend] mixes them into the dictionary's P(letter | prefix): the personal share is `n / (n + [K])` for a prefix seen
 *   n times, capped at [W_MAX], so a new user is exactly the dictionary and a heavy user is never only themselves. A
 *   prefix no dictionary word has gets an opinion only from [MIN_EVIDENCE] kept words (a name, a Hinglish spelling).
 * - Strength, the self-correction: a reassigned letter the user at once backspaced and retyped as the key under the
 *   finger lowers that key pair's strength and, less, the global one ([onWrongFlip]); kept reassignments and kept words
 *   bring them back slowly ([onKeptFlip], [onKeptWord]). [MynaKeyTargets] multiplies the language weight by [strength].
 *
 * Bounded: at most [MAX_PREFIX_ENTRIES] and [MAX_WORD_ENTRIES] counts; past that every count is halved and the ones
 * under one dropped (older habits fade first). Prefixes are stored as numbers ([MynaPrefixTable.prefixKey]) and previous
 * words only as 58-bit hashes. The file is still learned text: the prefix counts spell out the first [MAX_DEPTH] letters
 * of words the user typed, so it is cleared with everything else learned from typing (MynaLearnedWords.clearLearning).
 */
class MynaLetterModel {
    companion object {
        const val MAX_DEPTH = MynaPrefixTable.MAX_DEPTH
        /** Pseudo-count of the dictionary: a prefix seen [K] times is half personal (before the cap). */
        const val K = 8f
        /** Largest personal share. */
        const val W_MAX = 0.5f
        /** Pseudo-count of the dictionary for the first letter after a known previous word. */
        const val PREV_K = 4f
        const val PREV_W_MAX = 0.6f
        /** Kept words a prefix needs before it is used where no dictionary word starts that way. */
        const val MIN_EVIDENCE = 3f
        /** Per-letter pseudo-count smoothing the personal distribution. */
        const val SMOOTH = 0.05f
        const val MAX_PREFIX_ENTRIES = 40_000
        const val MAX_WORD_ENTRIES = 20_000
        /** Longest word taught (and previous word used). */
        const val MAX_WORD_LENGTH = 24

        /** Strength of a pair after a wrong reassignment: times this. */
        const val WRONG_PAIR = 0.5f
        const val WRONG_GLOBAL = 0.85f
        const val PAIR_FLOOR = 0.05f
        const val GLOBAL_FLOOR = 0.25f
        /** A kept reassignment brings its pair this share of the way back to 1. */
        const val KEPT_PAIR = 0.1f
        const val KEPT_GLOBAL = 0.02f
        /** Every kept word brings everything this share of the way back to 1 (slow recovery). */
        const val KEPT_WORD = 0.004f

        /** No previous word. */
        const val NO_WORD = -1L

        /** The 58-bit key of a previous word (a-z only, case aside), or [NO_WORD]. No allocation. */
        @JvmStatic
        fun wordKey(word: CharSequence?): Long {
            if (word == null || word.isEmpty() || word.length > MAX_WORD_LENGTH) return NO_WORD
            var h = -0x340d631b7bdddcdbL // FNV-1a 64
            for (i in 0 until word.length) {
                val l = MynaPrefixTable.letterIndex(word[i].code)
                if (l < 0) return NO_WORD
                h = (h xor (l + 1).toLong()) * 0x100000001b3L
            }
            return h ushr 6
        }

        private const val FILE_MAGIC = 0x4d594c4d // "MYLM"
        private const val FILE_FORMAT = 1

        /**
         * The model in [bytes] ([Snapshot.toBytes]), or null when they are not a whole model file (cut, corrupt,
         * another format): the caller then falls back to the old text file or starts empty. Never throws.
         */
        fun fromBytes(bytes: ByteArray): MynaLetterModel? = runCatching {
            val b = java.nio.ByteBuffer.wrap(bytes)
            if (bytes.size < 4 * 4 + 26 * 26 * 4 + 8 + 8 || b.getInt() != FILE_MAGIC || b.getInt() != FILE_FORMAT) return null
            val crc = java.util.zip.CRC32()
            crc.update(bytes, 0, bytes.size - 8)
            if (java.nio.ByteBuffer.wrap(bytes, bytes.size - 8, 8).getLong() != crc.value) return null
            val m = MynaLetterModel()
            m.learnedWords = b.getInt().coerceAtLeast(0)
            m.global = b.getFloat().let { if (it.isNaN()) 1f else it.coerceIn(GLOBAL_FLOOR, 1f) }
            for (i in m.pair.indices) m.pair[i] = b.getFloat().let { if (it.isNaN()) 1f else it.coerceIn(PAIR_FLOOR, 1f) }
            val np = b.getInt()
            val nw = b.getInt()
            if (np < 0 || nw < 0 || np > MAX_PREFIX_ENTRIES * 2 || nw > MAX_WORD_ENTRIES * 2) return null
            if (b.remaining().toLong() != np * 12L + nw * 12L + 8) return null
            repeat(np) { val k = b.getLong(); val v = b.getFloat(); if (k >= 0 && v > 0f && !v.isNaN()) m.prefixChildren.set(k, v) }
            repeat(nw) { val k = b.getLong(); val v = b.getFloat(); if (k >= 0 && v > 0f && !v.isNaN()) m.wordChildren.set(k, v) }
            m.rebuildTotals()
            m
        }.getOrNull()

        fun parse(text: String): MynaLetterModel {
            val m = MynaLetterModel()
            for (line in text.lineSequence()) {
                val p = line.trim().split(' ')
                runCatching {
                    when (p[0]) {
                        "p" -> m.prefixChildren.set(p[1].toLong(), p[2].toFloat())
                        "w" -> m.wordChildren.set(p[1].toLong(), p[2].toFloat())
                        "s" -> m.pair[p[1].toInt() * 26 + p[2].toInt()] = p[3].toFloat().coerceIn(PAIR_FLOOR, 1f)
                        "g" -> m.global = p[1].toFloat().coerceIn(GLOBAL_FLOOR, 1f)
                        "n" -> m.learnedWords = p[1].toInt()
                    }
                }
            }
            m.rebuildTotals()
            return m
        }
    }

    // (prefix key * 27 + letter + 1) -> count, and prefix key -> total
    private val prefixChildren = MynaLongFloatMap()
    private val prefixTotals = MynaLongFloatMap()
    // (word key shl 5 or letter) -> count, and word key -> total
    private val wordChildren = MynaLongFloatMap()
    private val wordTotals = MynaLongFloatMap()
    private val pair = FloatArray(26 * 26) { 1f }
    var global = 1f
        private set
    var learnedWords = 0
        private set

    val prefixEntries: Int get() = prefixChildren.size
    val wordEntries: Int get() = wordChildren.size

    /**
     * Learns a kept [word] (a-z only, else nothing; case aside), typed after [previous] (null: none, or not a-z).
     * Returns whether it taught anything.
     */
    fun learnWord(word: CharSequence, previous: CharSequence?): Boolean {
        if (word.isEmpty() || word.length > MAX_WORD_LENGTH || !MynaPrefixTable.isTableWord(word)) return false
        var key = 0L
        for (d in 0..minOf(MAX_DEPTH, word.length - 1)) {
            val l = MynaPrefixTable.letterIndex(word[d].code)
            prefixChildren.add(key * 27 + (l + 1), 1f)
            prefixTotals.add(key, 1f)
            key = key * 27 + (l + 1)
        }
        val prev = wordKey(previous)
        if (prev != NO_WORD) {
            val first = MynaPrefixTable.letterIndex(word[0].code)
            wordChildren.add((prev shl 5) or first.toLong(), 1f)
            wordTotals.add(prev, 1f)
        }
        learnedWords++
        if (prefixChildren.size > MAX_PREFIX_ENTRIES) fade(prefixChildren)
        if (wordChildren.size > MAX_WORD_ENTRIES) fade(wordChildren)
        return true
    }

    private fun fade(children: MynaLongFloatMap) {
        children.scaleAndDropBelow(0.5f, 1f)
        rebuildTotals()
    }

    private fun rebuildTotals() {
        prefixTotals.clear()
        prefixChildren.forEach { k, v -> prefixTotals.add(k / 27, v) }
        wordTotals.clear()
        wordChildren.forEach { k, v -> wordTotals.add(k ushr 5, v) }
    }

    /** Kept words that went through [prefixKey]. */
    fun prefixCount(prefixKey: Long): Float = if (prefixKey < 0) 0f else prefixTotals.get(prefixKey)

    /**
     * ln P([letter] | [prefixKey]) with the user's counts mixed into the dictionary's [dictLogP] (NaN: no dictionary
     * word starts so). NaN when neither has an opinion. Same personal share for every letter of a prefix.
     */
    fun blend(prefixKey: Long, letter: Int, dictLogP: Float): Float {
        if (prefixKey < 0 || letter !in 0..25) return dictLogP
        val n = prefixTotals.get(prefixKey)
        if (n <= 0f) return dictLogP
        val pu = (prefixChildren.get(prefixKey * 27 + (letter + 1)) + SMOOTH) / (n + 26 * SMOOTH)
        if (dictLogP.isNaN()) return if (n >= MIN_EVIDENCE) ln(pu) else Float.NaN
        val w = minOf(W_MAX, n / (n + K))
        return ln((1 - w) * Math.exp(dictLogP.toDouble()).toFloat() + w * pu)
    }

    /**
     * ln P(first [letter] of a word | the word before it, [previousKey] from [wordKey]) mixed into [logP] (the first
     * letter's probability without it, from [blend] of the empty prefix). Unchanged without a previous word or counts.
     */
    fun blendFirst(previousKey: Long, letter: Int, logP: Float): Float {
        if (previousKey == NO_WORD || letter !in 0..25 || logP.isNaN()) return logP
        val m = wordTotals.get(previousKey)
        if (m <= 0f) return logP
        val pu = (wordChildren.get((previousKey shl 5) or letter.toLong()) + SMOOTH) / (m + 26 * SMOOTH)
        val w = minOf(PREV_W_MAX, m / (m + PREV_K))
        return ln((1 - w) * Math.exp(logP.toDouble()).toFloat() + w * pu)
    }

    /** How strongly a tap whose key is [from] may become [to] (letters 0..25): global times the pair's own. */
    fun strength(from: Int, to: Int): Float = global * pair[from * 26 + to]

    fun pairStrength(from: Int, to: Int): Float = pair[from * 26 + to]

    /** [from] was typed as [to], and the user at once backspaced it and typed [from]: that reassignment was wrong. */
    fun onWrongFlip(from: Int, to: Int) {
        val i = from * 26 + to
        pair[i] = maxOf(PAIR_FLOOR, pair[i] * WRONG_PAIR)
        global = maxOf(GLOBAL_FLOOR, global * WRONG_GLOBAL)
    }

    /** A reassignment of [from] to [to] was in a word the user kept. */
    fun onKeptFlip(from: Int, to: Int) {
        val i = from * 26 + to
        pair[i] += (1 - pair[i]) * KEPT_PAIR
        global += (1 - global) * KEPT_GLOBAL
    }

    /** A word was kept: everything recovers a little. */
    fun onKeptWord() {
        if (global < 1f) global += (1 - global) * KEPT_WORD
        for (i in pair.indices) if (pair[i] < 1f) pair[i] += (1 - pair[i]) * KEPT_WORD
    }

    fun copy(): MynaLetterModel = parse(serialize())

    fun serialize(): String = snapshot().serialize()

    /**
     * A copy of what [serialize] writes, made with array copies only (cheap on the UI thread, which owns the model), so
     * the text (1-1.5 MB for a heavy user) is built on the writer thread ([MynaKeyTargets]).
     */
    fun snapshot(): Snapshot = Snapshot(learnedWords, global, pair.copyOf(), prefixChildren.packedKeys(),
        prefixChildren.packedValues(), wordChildren.packedKeys(), wordChildren.packedValues())

    /** A copy of the model: only the entries in use (about 12 bytes each), never the maps' empty slots. */
    class Snapshot internal constructor(
        private val learnedWords: Int, private val global: Float, private val pair: FloatArray,
        private val prefixKeys: LongArray, private val prefixValues: FloatArray,
        private val wordKeys: LongArray, private val wordValues: FloatArray,
    ) {
        fun serialize(): String {
            val sb = StringBuilder()
            sb.append("v 1\n").append("n ").append(learnedWords).append('\n').append("g ").append(global).append('\n')
            for (i in pair.indices) if (pair[i] < 1f) sb.append("s ").append(i / 26).append(' ').append(i % 26).append(' ').append(pair[i]).append('\n')
            for (i in prefixKeys.indices) sb.append("p ").append(prefixKeys[i]).append(' ').append(prefixValues[i]).append('\n')
            for (i in wordKeys.indices) sb.append("w ").append(wordKeys[i]).append(' ').append(wordValues[i]).append('\n')
            return sb.toString()
        }

        /** The binary model file (`letter_model.bin`): no text is built, about 12 bytes per entry, with a CRC32. */
        fun toBytes(): ByteArray {
            val n = 4 * 3 + 4 + pair.size * 4 + 8 + (prefixKeys.size + wordKeys.size) * 12 + 8
            val b = java.nio.ByteBuffer.allocate(n)
            b.putInt(FILE_MAGIC).putInt(FILE_FORMAT).putInt(learnedWords).putFloat(global)
            for (v in pair) b.putFloat(v)
            b.putInt(prefixKeys.size).putInt(wordKeys.size)
            for (i in prefixKeys.indices) b.putLong(prefixKeys[i]).putFloat(prefixValues[i])
            for (i in wordKeys.indices) b.putLong(wordKeys[i]).putFloat(wordValues[i])
            val crc = java.util.zip.CRC32()
            crc.update(b.array(), 0, b.position())
            b.putLong(crc.value)
            return b.array()
        }
    }
}

/**
 * Myna: a map from non-negative longs to floats on primitive arrays (open addressing, linear probing): [get] allocates
 * nothing, so the keyboard can ask it on every tap.
 */
class MynaLongFloatMap(initialCapacity: Int = 64) {
    private var keys = LongArray(capacityFor(initialCapacity)) { EMPTY }
    private var values = FloatArray(keys.size)
    var size = 0
        private set

    private companion object {
        const val EMPTY = -1L
        fun capacityFor(n: Int): Int {
            var c = 16
            while (c < n * 2) c = c shl 1
            return c
        }
        fun mix(k: Long): Int {
            var h = k * -0x61c8864680b583ebL
            h = h xor (h ushr 29)
            return h.toInt()
        }
    }

    private fun slot(key: Long): Int {
        val mask = keys.size - 1
        var i = mix(key) and mask
        while (true) {
            val k = keys[i]
            if (k == key || k == EMPTY) return i
            i = (i + 1) and mask
        }
    }

    fun get(key: Long): Float {
        if (key < 0) return 0f
        val i = slot(key)
        return if (keys[i] == key) values[i] else 0f
    }

    fun set(key: Long, value: Float) {
        require(key >= 0)
        if ((size + 1) * 2 > keys.size) grow()
        val i = slot(key)
        if (keys[i] != key) { keys[i] = key; size++ }
        values[i] = value
    }

    fun add(key: Long, delta: Float): Float {
        require(key >= 0)
        if ((size + 1) * 2 > keys.size) grow()
        val i = slot(key)
        if (keys[i] != key) { keys[i] = key; values[i] = 0f; size++ }
        values[i] += delta
        return values[i]
    }

    fun clear() {
        keys.fill(EMPTY)
        size = 0
    }

    /** An independent copy (two array copies). */
    fun copy(): MynaLongFloatMap {
        val m = MynaLongFloatMap()
        m.keys = keys.copyOf()
        m.values = values.copyOf()
        m.size = size
        return m
    }

    inline fun forEach(action: (Long, Float) -> Unit) {
        val k = keysForIteration()
        val v = valuesForIteration()
        for (i in k.indices) if (k[i] >= 0) action(k[i], v[i])
    }

    /** The keys in use, in slot order ([packedValues] gives their values in the same order). */
    fun packedKeys(): LongArray {
        val out = LongArray(size)
        var n = 0
        for (i in keys.indices) if (keys[i] >= 0) out[n++] = keys[i]
        return out
    }

    fun packedValues(): FloatArray {
        val out = FloatArray(size)
        var n = 0
        for (i in keys.indices) if (keys[i] >= 0) out[n++] = values[i]
        return out
    }

    @PublishedApi internal fun keysForIteration(): LongArray = keys
    @PublishedApi internal fun valuesForIteration(): FloatArray = values

    /** Every value times [factor]; entries then below [min] are dropped. */
    fun scaleAndDropBelow(factor: Float, min: Float) {
        val oldK = keys
        val oldV = values
        keys = LongArray(oldK.size) { EMPTY }
        values = FloatArray(oldK.size)
        size = 0
        for (i in oldK.indices) {
            if (oldK[i] < 0) continue
            val v = oldV[i] * factor
            if (v >= min) set(oldK[i], v)
        }
    }

    private fun grow() {
        val oldK = keys
        val oldV = values
        keys = LongArray(oldK.size * 2) { EMPTY }
        values = FloatArray(keys.size)
        size = 0
        for (i in oldK.indices) if (oldK[i] >= 0) set(oldK[i], oldV[i])
    }
}
