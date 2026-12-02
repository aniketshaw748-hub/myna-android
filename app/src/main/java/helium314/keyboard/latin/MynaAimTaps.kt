// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

/**
 * Myna: the bookkeeping of aim-offset learning, free of Android so it can be tested on the JVM ([MynaAim] drives it).
 *
 * [MynaAimTaps] is the raw touch of every tap of the word being typed (before aim offsets, with the identity of the
 * layout it was made on, and whether it was private). A word teaches only if its taps spell exactly the word the
 * composer typed ([spells]): a resumed word, a word edited with the cursor, a gesture or a letter from a long-press
 * popup never matches, so no invented or mismatched coordinate is ever learned.
 *
 * [MynaAimLearner] holds a committed word's samples back until the next commit, in two reusable buffers: the new word
 * is captured into the spare one, the held word is learned, then they swap. Nothing allocates per tap or per word.
 */
class MynaAimTaps(val capacity: Int = 48) {
    private val codes = IntArray(capacity)
    private val xs = IntArray(capacity)
    private val ys = IntArray(capacity)
    private val layouts = IntArray(capacity)
    var count = 0
        private set
    /** A tap of this word was made where learning is not allowed (incognito, password, no-learning field, opt-out). */
    var hasPrivateTap = false
        private set
    /** More taps than [capacity]: this word cannot teach. */
    var overflowed = false
        private set

    /** A tap that typed the letter [code] at raw ([x], [y]) on layout [layout]. */
    fun add(code: Int, x: Int, y: Int, layout: Int, isPrivate: Boolean) {
        if (isPrivate) hasPrivateTap = true
        if (count == capacity) {
            overflowed = true
            return
        }
        codes[count] = code; xs[count] = x; ys[count] = y; layouts[count] = layout
        count++
    }

    /** Backspace inside the word removed its last letter. */
    fun deleteLast() {
        if (count > 0) count--
    }

    fun clear() {
        count = 0
        hasPrivateTap = false
        overflowed = false
    }

    fun codeAt(i: Int) = codes[i]
    fun xAt(i: Int) = xs[i]
    fun yAt(i: Int) = ys[i]

    /**
     * True when these taps may teach for the word the composer [typed]: one tap per letter, the same letters (case
     * aside), all real coordinates, all on [layout] (the layout in use now), none private.
     */
    fun spells(typed: CharSequence, layout: Int, invalidCoordinate: Int): Boolean {
        if (hasPrivateTap || overflowed || count == 0) return false
        var i = 0
        var k = 0
        while (i < typed.length) {
            val cp = Character.codePointAt(typed, i)
            i += Character.charCount(cp)
            if (k >= count) return false
            if (Character.toLowerCase(cp) != Character.toLowerCase(codes[k])) return false
            if (xs[k] == invalidCoordinate || ys[k] == invalidCoordinate || layouts[k] != layout) return false
            k++
        }
        return k == count
    }
}

/** One word's learning samples: per tap its row / column band and its offset from the meant key, in key sizes. */
class MynaAimSamples(val capacity: Int = 48) {
    val row = IntArray(capacity)
    val col = IntArray(capacity)
    val dx = FloatArray(capacity)
    val dy = FloatArray(capacity)
    var count = 0

    fun add(r: Int, c: Int, x: Float, y: Float) {
        if (count == capacity) return
        row[count] = r; col[count] = c; dx[count] = x; dy[count] = y
        count++
    }
}

/** Holds the last committed word's samples until the next commit (see [MynaAimTaps]). */
class MynaAimLearner {
    private var held = MynaAimSamples()
    private var spare = MynaAimSamples()

    /** Where the word being committed puts its samples; cleared here. Then call [commit]. */
    fun capture(): MynaAimSamples {
        spare.count = 0
        return spare
    }

    /** The held word was kept: teach it to [offsets] and hold the captured one instead. Returns taps taught. */
    fun commit(offsets: MynaAimOffsets): Int {
        var taught = 0
        val h = held
        for (i in 0 until h.count) if (offsets.learn(h.row[i], h.col[i], h.dx[i], h.dy[i])) taught++
        h.count = 0
        held = spare
        spare = h
        return taught
    }

    /** The held word was not kept as is: drop it. */
    fun forget() {
        held.count = 0
    }

    /** Samples of the held word (for tests). */
    val heldCount: Int get() = held.count
}
