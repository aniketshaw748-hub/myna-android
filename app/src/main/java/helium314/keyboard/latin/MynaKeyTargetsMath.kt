// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.math.abs
import kotlin.math.ln

/**
 * Myna: "Bigger likely keys" (letter-by-letter guessing, anchored key-target resizing), the math half, free of Android
 * so it can be tested on the JVM; [MynaKeyTargets] applies it. Mirrored in `dictionaries/bench/kt_bench.py`, where the
 * constants were tuned.
 *
 * A tap inside the central [ANCHOR] of a key (in both directions) always types that key. Nearer a border, each nearby
 * letter scores `-((dx/keyWidth)^2 + (dy/keyHeight)^2) / (2 SIGMA^2) + LAMBDA * ln P(letter | the word so far)` and the
 * best one is typed, so a likely next letter "grows" into its neighbours' borders. P comes from [MynaPrefixTable].
 */
object MynaKeyTargetsMath {
    /** Central fraction of a key, in both directions, that always types that key. */
    const val ANCHOR = 0.8f
    /** Weight of the language term (nats of touch per nat of language). */
    const val LAMBDA = 0.5f
    /** The touch model, in key sizes: aim assist's (ScoringParams::MYNA_AIM_SIGMA). */
    const val SIGMA = 0.35f

    /** Inside the anchor of a key whose centre is ([dx], [dy]) key sizes away. */
    fun isAnchored(dx: Float, dy: Float): Boolean = abs(dx) < ANCHOR / 2 && abs(dy) < ANCHOR / 2

    /** Score of a letter [dx], [dy] key sizes from the tap with language log-probability [logP]. */
    fun score(dx: Float, dy: Float, logP: Float): Float = -(dx * dx + dy * dy) / (2 * SIGMA * SIGMA) + LAMBDA * logP

    /**
     * Nats by which the border tap must favour a neighbour over the key under it before the neighbour is typed (a
     * clear margin, not any gain). Chosen with `design/gboard-parity/bench/kt_learn_bench.py`.
     */
    const val MARGIN = 1.0f

    /**
     * How much better the neighbour [dxN], [dyN] key sizes away with language log-probability [logPN] explains the tap
     * than the key under it ([dxK], [dyK], [logPK]), the language term weighted by [LAMBDA] times [strength] (the
     * self-correction, 0..1). The neighbour is typed only when this exceeds [MARGIN].
     */
    fun gain(dxN: Float, dyN: Float, logPN: Float, dxK: Float, dyK: Float, logPK: Float, strength: Float): Float =
        (dxK * dxK + dyK * dyK - dxN * dxN - dyN * dyN) / (2 * SIGMA * SIGMA) + LAMBDA * strength * (logPN - logPK)

    /**
     * Whether a tap while no word is being composed may be judged as the first letter of a word. Only in a box that
     * composes words ([fieldComposes]: suggestions on) and only at a real word start: the cursor position is known
     * ([cursorKnown]) and the character before it ([codePointBefore], negative at the start of the box) is not a letter
     * or digit. Usernames, UPI ids, codes, no-suggestion search boxes, and the middle of a word the keyboard is not
     * composing ("rohit" typed in such a box) always get the key under the finger.
     */
    fun mayGuessWordStart(fieldComposes: Boolean, cursorKnown: Boolean, codePointBefore: Int): Boolean =
        fieldComposes && cursorKnown && (codePointBefore < 0 || !Character.isLetterOrDigit(codePointBefore))
}

/**
 * Myna: P(next letter | the letters of the word so far) from the dictionaries, for a-z words, prefixes of up to
 * [MAX_DEPTH] letters. Flat sorted arrays, looked up by binary search: no allocation per lookup. Built once per set of
 * languages off the main thread ([build]).
 */
class MynaPrefixTable private constructor(
    private val prefixKeys: LongArray, private val totals: FloatArray,
    private val childKeys: LongArray, private val weights: FloatArray,
) {
    companion object {
        const val MAX_DEPTH = 8
        /** Most frequent words used (by dictionary probability). */
        const val TOP_WORDS = 60_000
        /** Share of probability spread evenly over the 26 letters. */
        const val SMOOTH = 0.02f
        /** A prefix that cannot be looked up (not a-z, or longer than [MAX_DEPTH]). */
        const val NO_PREFIX = -1L

        /** 0..25 for a-z / A-Z, else -1. */
        @JvmStatic
        fun letterIndex(code: Int): Int = when (code) {
            in 'a'.code..'z'.code -> code - 'a'.code
            in 'A'.code..'Z'.code -> code - 'A'.code
            else -> -1
        }

        /** Key of [text] as a prefix (base 27, letters 1..26), or [NO_PREFIX]. No allocation. */
        @JvmStatic
        fun prefixKey(text: CharSequence): Long {
            if (text.length > MAX_DEPTH) return NO_PREFIX
            var key = 0L
            for (i in 0 until text.length) {
                val l = letterIndex(text[i].code)
                if (l < 0) return NO_PREFIX
                key = key * 27 + (l + 1)
            }
            return key
        }

        /** Most distinct (prefix, next letter) pairs a table may hold: 12 bytes each, twice, so at most ~7 MB. */
        const val MAX_NODES = 300_000

        private const val FILE_MAGIC = 0x4d594c54 // "MYLT"
        /** Bumped whenever the table's layout or how it is built changes: an older file is rebuilt. */
        const val FILE_FORMAT = 1

        /**
         * The table in [bytes] ([toBytes]) if it was built from [key] and is whole; null for any other file (another
         * key or format, cut, corrupt, unsorted): the caller rebuilds. Never throws.
         */
        fun fromBytes(bytes: ByteArray, key: String): MynaPrefixTable? = runCatching {
            val b = java.nio.ByteBuffer.wrap(bytes)
            if (bytes.size < 4 * 5 + 8 || b.getInt() != FILE_MAGIC || b.getInt() != FILE_FORMAT) return null
            val kLen = b.getInt()
            if (kLen < 0 || kLen > 4096 || kLen > b.remaining()) return null
            val k = ByteArray(kLen).also { b.get(it) }
            if (String(k, Charsets.UTF_8) != key) return null
            val prefixes = b.getInt()
            val children = b.getInt()
            if (prefixes !in 1..MAX_NODES || children !in 1..MAX_NODES) return null
            if (bytes.size.toLong() != b.position() + prefixes * 12L + children * 12L + 8) return null
            val crc = java.util.zip.CRC32()
            crc.update(bytes, 0, bytes.size - 8)
            if (java.nio.ByteBuffer.wrap(bytes, bytes.size - 8, 8).getLong() != crc.value) return null
            val prefixKeys = LongArray(prefixes); b.asLongBuffer().get(prefixKeys); b.position(b.position() + prefixes * 8)
            val totals = FloatArray(prefixes); b.asFloatBuffer().get(totals); b.position(b.position() + prefixes * 4)
            val childKeys = LongArray(children); b.asLongBuffer().get(childKeys); b.position(b.position() + children * 8)
            val weights = FloatArray(children); b.asFloatBuffer().get(weights)
            for (i in 1 until prefixes) if (prefixKeys[i] <= prefixKeys[i - 1]) return null // binary search needs order
            for (i in 1 until children) if (childKeys[i] <= childKeys[i - 1]) return null
            MynaPrefixTable(prefixKeys, totals, childKeys, weights)
        }.getOrNull()

        /** Whether [word] can go into a table: a-z only (case aside), not empty. */
        @JvmStatic
        fun isTableWord(word: CharSequence): Boolean {
            if (word.isEmpty()) return false
            for (i in 0 until word.length) if (letterIndex(word[i].code) < 0) return false
            return true
        }

        /**
         * The table for the words kept by [top] (dictionary probabilities 0..255; a word's weight is 2^(p/8), as
         * LatinIME; the same word from two dictionaries counts once, with its higher probability), or null when it
         * would be empty or hold more than [MAX_NODES] pairs. Memory stays bounded by [top]'s capacity: one array of
         * packed longs, sorted in place, no boxed maps.
         */
        fun build(top: MynaTopWords): MynaPrefixTable? {
            if (top.size == 0) return null
            // distinct words, best probability first: "word\u0000" + (255 - p), sorted
            val keyed = Array(top.size) { top.word(it).lowercase() + '\u0000' + (255 - top.probability(it).coerceIn(0, 255)).toChar() }
            keyed.sort()
            val entries = LongArray(top.size * (MAX_DEPTH + 1))
            var n = 0
            var previous = ""
            for (k in keyed) {
                val end = k.indexOf('\u0000')
                val w = k.substring(0, end)
                if (w == previous) continue
                previous = w
                val p = 255 - k[end + 1].code
                var key = 0L
                for (d in 0..minOf(MAX_DEPTH, w.length - 1)) {
                    key = key * 27 + (letterIndex(w[d].code) + 1)
                    entries[n++] = (key shl 8) or p.toLong()
                }
            }
            java.util.Arrays.sort(entries, 0, n)
            // children: distinct (prefix, letter) keys with their summed weights
            var children = 0
            for (i in 0 until n) if (i == 0 || entries[i] ushr 8 != entries[i - 1] ushr 8) children++
            if (children > MAX_NODES) return null
            val childKeys = LongArray(children)
            val weights = FloatArray(children)
            var c = -1
            for (i in 0 until n) {
                val key = entries[i] ushr 8
                if (c < 0 || childKeys[c] != key) childKeys[++c] = key
                weights[c] += Math.pow(2.0, (entries[i] and 0xff).toDouble() / 8.0).toFloat()
            }
            // prefixes: a child's prefix is key / 27; children of one prefix are consecutive in sorted order
            var prefixes = 0
            for (i in 0 until children) if (i == 0 || childKeys[i] / 27 != childKeys[i - 1] / 27) prefixes++
            val prefixKeys = LongArray(prefixes)
            val totals = FloatArray(prefixes)
            var q = -1
            for (i in 0 until children) {
                val parent = childKeys[i] / 27
                if (q < 0 || prefixKeys[q] != parent) prefixKeys[++q] = parent
                totals[q] += weights[i]
            }
            return MynaPrefixTable(prefixKeys, totals, childKeys, weights)
        }
    }

    /** Words' prefixes known to the table. */
    val size: Int get() = prefixKeys.size

    /**
     * The table as the bytes of its cache file (MynaKeyTargets): a header with [key] (what it was built from), the
     * four arrays, and a CRC32 of everything before it. [fromBytes] reads it back.
     */
    fun toBytes(key: String): ByteArray {
        val k = key.toByteArray(Charsets.UTF_8)
        val n = 4 * 4 + k.size + 4 + prefixKeys.size * 12 + childKeys.size * 12 + 8
        val b = java.nio.ByteBuffer.allocate(n)
        b.putInt(FILE_MAGIC).putInt(FILE_FORMAT).putInt(k.size).put(k).putInt(prefixKeys.size).putInt(childKeys.size)
        b.asLongBuffer().put(prefixKeys); b.position(b.position() + prefixKeys.size * 8)
        b.asFloatBuffer().put(totals); b.position(b.position() + totals.size * 4)
        b.asLongBuffer().put(childKeys); b.position(b.position() + childKeys.size * 8)
        b.asFloatBuffer().put(weights); b.position(b.position() + weights.size * 4)
        val crc = java.util.zip.CRC32()
        crc.update(b.array(), 0, b.position())
        b.putLong(crc.value)
        return b.array()
    }

    /** ln P(letter [letter] (0..25) | prefix [prefixKey]), smoothed; NaN when the prefix is unknown. */
    fun logP(prefixKey: Long, letter: Int): Float {
        if (prefixKey == NO_PREFIX || letter !in 0..25) return Float.NaN
        val p = prefixKeys.binarySearch(prefixKey)
        if (p < 0) return Float.NaN
        val c = childKeys.binarySearch(prefixKey * 27 + (letter + 1))
        val w = if (c < 0) 0f else weights[c]
        return ln((1 - SMOOTH) * w / totals[p] + SMOOTH / 26)
    }
}

/**
 * Myna: the [capacity] most probable words seen so far, a min-heap on primitive arrays: words stream through [offer]
 * while dictionaries are read, so memory never grows past the cap, however big the dictionaries are.
 */
class MynaTopWords(val capacity: Int = MynaPrefixTable.TOP_WORDS) {
    private val words = arrayOfNulls<String>(capacity)
    private val probabilities = IntArray(capacity)
    var size = 0
        private set

    fun word(i: Int): String = words[i]!!
    fun probability(i: Int): Int = probabilities[i]

    /** Keep [word] (probability [p]) if it is among the [capacity] most probable so far. */
    fun offer(word: String, p: Int) {
        if (capacity == 0) return
        if (size < capacity) {
            var i = size++
            words[i] = word; probabilities[i] = p
            while (i > 0) { // sift up
                val parent = (i - 1) / 2
                if (probabilities[parent] <= probabilities[i]) break
                swap(i, parent)
                i = parent
            }
            return
        }
        if (p <= probabilities[0]) return
        words[0] = word; probabilities[0] = p
        var i = 0
        while (true) { // sift down
            val l = 2 * i + 1
            if (l >= size) break
            val r = l + 1
            val m = if (r < size && probabilities[r] < probabilities[l]) r else l
            if (probabilities[i] <= probabilities[m]) break
            swap(i, m)
            i = m
        }
    }

    private fun swap(a: Int, b: Int) {
        val w = words[a]; words[a] = words[b]; words[b] = w
        val p = probabilities[a]; probabilities[a] = probabilities[b]; probabilities[b] = p
    }
}
