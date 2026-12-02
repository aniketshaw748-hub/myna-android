// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.InputPointers
import helium314.keyboard.latin.utils.ExecutorUtils
import helium314.keyboard.latin.utils.Log
import java.io.File
import kotlin.math.roundToInt

/**
 * Myna: aim offsets, the Android half (the math is [MynaAimOffsets]). Part of "Aim assist" (on by default).
 *
 * - Every tap on a letter layout is moved by minus this user's offset before the key under it is chosen and before
 *   its coordinates go to the decoder ([aimX], [aimY], called by the main keyboard's
 *   [KeyDetector][helium314.keyboard.keyboard.KeyDetector]). HeliBoard's own touch position correction only moved the
 *   decoder's key centres, never the key detector, so the typed letters stayed the wrong row's.
 * - Before anything is learned the offset is the static thumb correction ([MynaAimOffsets.STATIC_Y]). Taps of words
 *   the user kept teach it ([onWordCommitted]): a word is held back until the next word is committed and learned only
 *   if it was not backspaced into, reverted or left by moving the cursor ([forgetPendingWord]). Never in password or
 *   incognito fields, and not while "Personalized suggestions" is off (then only the static correction is used).
 * - Everything runs on the keyboard's UI thread in O(1) per tap with no allocation; the learned state is saved to
 *   `files/myna/aim_offsets.txt` on a background thread, at most every [SAVE_EVERY_TAPS] learned taps.
 *
 * Call [init] once (App.onCreate). Before that, and in unit tests, nothing is loaded or saved.
 */
object MynaAim {
    private const val TAG = "MynaAim"
    /** Learned taps between two saves. */
    const val SAVE_EVERY_TAPS = 40
    private const val MAX_WORD = 48

    private var file: File? = null
    /** What the user's taps taught; replaced once by the background load. */
    @Volatile private var learned = MynaAimOffsets()
    @Volatile private var loaded = false
    /** Used while learning is not allowed: the static correction only. */
    private val staticOnly = MynaAimOffsets()
    private var unsavedTaps = 0

    /** Taps are moved: aim assist is on and the main keyboard shows letters. */
    private var enabled = false
    /** Aim assist is on (learning may also happen from a word finished on the symbols layout). */
    private var aimAssist = false
    private var personal = true
    // geometry of the last letter layout (shifted or not, its letters are in the same places), read per tap
    private var keyboard: Keyboard? = null
    private var rowTops = IntArray(0)
    private var rowBottoms = IntArray(0)
    private var keyWidth = 1f
    private var rowHeight = 1f
    private var width = 1

    // the last committed word, learned when the next one is committed
    private val pendingRow = IntArray(MAX_WORD)
    private val pendingCol = IntArray(MAX_WORD)
    private val pendingDx = FloatArray(MAX_WORD)
    private val pendingDy = FloatArray(MAX_WORD)
    private var pendingCount = 0

    fun init(context: Context) {
        val f = File(File(context.filesDir, "myna"), "aim_offsets.txt")
        file = f
        ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute {
            val text = runCatching { if (f.exists()) f.readText() else null }.getOrNull()
            text?.let { MynaAimOffsets.parse(it) }?.let { learned = it }
            loaded = true
        }
    }

    private fun current(): MynaAimOffsets = if (personal) learned else staticOnly

    /**
     * The main keyboard changed (MainKeyboardView.setKeyboard). Offsets apply only to letter layouts and only with aim
     * assist on; [personalized] is the "Personalized suggestions" switch.
     */
    @JvmStatic
    fun setKeyboard(keyboard: Keyboard, aimAssist: Boolean, personalized: Boolean) {
        this.aimAssist = aimAssist
        personal = personalized
        if (!keyboard.mId.element.isAlphabet) {
            enabled = false
            return
        }
        this.keyboard = keyboard
        // rows of keys by their hit boxes, top to bottom
        val tops = ArrayList<Int>()
        val bottoms = ArrayList<Int>()
        for (key in keyboard.sortedKeys) {
            if (key.isSpacer) continue
            val box = key.hitBox
            val i = tops.indexOf(box.top)
            if (i < 0) {
                tops.add(box.top); bottoms.add(box.bottom)
            } else if (box.bottom > bottoms[i]) bottoms[i] = box.bottom
        }
        val order = tops.indices.sortedBy { tops[it] }
        rowTops = IntArray(order.size) { tops[order[it]] }
        rowBottoms = IntArray(order.size) { bottoms[order[it]] }
        keyWidth = keyboard.mMostCommonKeyWidth.coerceAtLeast(1).toFloat()
        rowHeight = keyboard.mMostCommonKeyHeight.coerceAtLeast(1).toFloat()
        width = keyboard.mOccupiedWidth.coerceAtLeast(1)
        enabled = aimAssist && rowTops.isNotEmpty()
    }

    /** Row of a point, counted from the bottom row (0). */
    private fun rowOf(y: Int): Int {
        val n = rowTops.size
        for (i in 0 until n) if (y < rowBottoms[i]) return n - 1 - i
        return 0
    }

    private fun columnOf(o: MynaAimOffsets, x: Int) = o.column(x.toFloat(), width.toFloat())

    /** [x] (keyboard coordinates) of a tap at ([x], [y]) after aim offsets. */
    @JvmStatic
    fun aimX(x: Int, y: Int): Int {
        if (!enabled) return x
        val o = current()
        val shifted = x - o.offsetX(rowOf(y), columnOf(o, x)) * keyWidth
        return shifted.roundToInt().coerceIn(0, width - 1)
    }

    /** [y] (keyboard coordinates) of a tap at ([x], [y]) after aim offsets; kept on the keys. */
    @JvmStatic
    fun aimY(x: Int, y: Int): Int {
        if (!enabled) return y
        val o = current()
        val shifted = y - o.offsetY(rowOf(y), columnOf(o, x)) * rowHeight
        return shifted.roundToInt().coerceIn(rowTops[0], rowBottoms[rowBottoms.size - 1] - 1)
    }

    /**
     * A word was committed (InputLogic.commitChosenWord, before the composer forgets it). The previous word was kept,
     * so it is learned now; this one is held back until the next. [pointers] are the taps (keyboard coordinates, after
     * aim offsets); only a tapped word with one tap per letter of [committed] can teach.
     */
    @JvmStatic
    fun onWordCommitted(committed: CharSequence, typed: CharSequence, pointers: InputPointers, isBatchMode: Boolean,
                        mayLearn: Boolean) {
        // this word's samples first: they need the offsets its taps were made with
        val count = if (aimAssist && personal && mayLearn && loaded && !isBatchMode) samples(committed, typed, pointers) else 0
        learnPendingWord()
        pendingCount = count
    }

    /** The last committed word was not kept as is (backspace into it, an undone autocorrect, the cursor moved). */
    @JvmStatic
    fun forgetPendingWord() {
        pendingCount = 0
    }

    /** Leaving the field: the last word was kept. */
    @JvmStatic
    fun onFinishInput() {
        learnPendingWord()
    }

    /** Forget what was learned (back to the static correction), also on disk. */
    @JvmStatic
    fun reset() {
        forgetPendingWord()
        learned = MynaAimOffsets()
        unsavedTaps = 0
        save(learned.serialize())
    }

    private fun learnPendingWord() {
        if (pendingCount == 0) return
        val o = learned
        var taught = 0
        for (i in 0 until pendingCount) if (o.learn(pendingRow[i], pendingCol[i], pendingDx[i], pendingDy[i])) taught++
        pendingCount = 0
        unsavedTaps += taught
        if (unsavedTaps >= SAVE_EVERY_TAPS) {
            unsavedTaps = 0
            save(o.serialize())
        }
    }

    private fun save(text: String) {
        val f = file ?: return
        ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute {
            if (!writeFileAtomically(f, text)) Log.w(TAG, "could not save aim offsets")
        }
    }

    /** Fills the pending arrays with each tap's offset from the centre of the key of its letter; returns how many. */
    private fun samples(committed: CharSequence, typed: CharSequence, pointers: InputPointers): Int {
        val kb = keyboard ?: return 0
        val letters = Character.codePointCount(committed, 0, committed.length)
        val size = pointers.pointerSize
        if (letters != size || letters > MAX_WORD || Character.codePointCount(typed, 0, typed.length) != letters) return 0
        val xs = pointers.xCoordinates
        val ys = pointers.yCoordinates
        val o = learned
        var n = 0
        var i = 0
        var index = 0
        while (i < committed.length) {
            val cp = Character.codePointAt(committed, i)
            i += Character.charCount(cp)
            val px = xs[index]
            val py = ys[index]
            index++
            if (!Character.isLetter(cp) || px == Constants.NOT_A_COORDINATE || py == Constants.NOT_A_COORDINATE) continue
            val key = kb.getKey(cp) ?: kb.getKey(Character.toLowerCase(cp)) ?: kb.getKey(Character.toUpperCase(cp)) ?: continue
            // where the finger really was: undo the shift (filed by the raw point, found in two steps)
            var rx = px + o.offsetX(rowOf(py), columnOf(o, px)) * keyWidth
            var ry = py + o.offsetY(rowOf(py), columnOf(o, px)) * rowHeight
            val row = rowOf(ry.roundToInt())
            val col = columnOf(o, rx.roundToInt())
            rx = px + o.offsetX(row, col) * keyWidth
            ry = py + o.offsetY(row, col) * rowHeight
            pendingRow[n] = row
            pendingCol[n] = col
            pendingDx[n] = (rx - (key.x + key.width / 2f)) / keyWidth
            pendingDy[n] = (ry - (key.y + key.height / 2f)) / rowHeight
            n++
        }
        return n
    }
}
