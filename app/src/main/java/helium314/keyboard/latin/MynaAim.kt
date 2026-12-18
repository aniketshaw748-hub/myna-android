// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.utils.Log
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Myna: aim offsets, the Android half (the math is [MynaAimOffsets], the bookkeeping [MynaAimTaps]). Part of "Aim
 * assist" (on by default).
 *
 * - Taps on a letter layout are moved by minus this user's offset before the key under them is chosen and before their
 *   coordinates go to the decoder ([aimX], [aimY], used by the main keyboard's
 *   [KeyDetector][helium314.keyboard.keyboard.KeyDetector], which moves a tap only from a letter to a letter).
 *   HeliBoard's own touch position correction only moved the decoder's key centres, never the key detector.
 * - Before anything is learned the offset is the static thumb correction ([MynaAimOffsets.STATIC_Y]). Words the user
 *   kept teach it from the raw touches of their taps ([onTap], [onWordCommitted]): a word is held back until the next
 *   word is committed or the editor is left ([onEditorExit]), and dropped if it is backspaced into, reverted, left by
 *   moving the cursor or edited with a swipe ([forgetPendingWord]). Never from a tap made in a password, incognito or
 *   no-learning field or while "Personalized suggestions" is off ([onPrivacyChanged] drops what was waiting).
 * - All of it runs on the keyboard's UI thread, which alone reads and changes the model: O(1) per tap, no allocation.
 *   Loading and saving (`files/myna/aim_offsets.txt`) run on one writer thread of their own; a save copies the model
 *   on the UI thread (three small arrays, at most every [SAVE_EVERY_TAPS] learned taps) and formats it on the writer,
 *   and a snapshot stays queued until a write of it (or a newer one) succeeds.
 *
 * Call [init] once (App.onCreate). Before that, and in unit tests, nothing is loaded or saved.
 */
object MynaAim {
    private const val TAG = "MynaAim"
    /** Learned taps between two saves. */
    const val SAVE_EVERY_TAPS = 40

    private var file: File? = null
    private var writer: ExecutorService? = null
    /** The newest snapshot not yet on disk (taken by the writer, put back if the write failed). */
    private val toWrite = AtomicReference<MynaAimOffsets?>(null)
    /** Set by the writer once the file was read; adopted on the UI thread ([adoptLoaded]). */
    @Volatile private var fromDisk: MynaAimOffsets? = null
    @Volatile private var loaded = false
    private var adopted = false

    // the model, UI thread only
    private var learned = MynaAimOffsets()
    /** Used while learning is not allowed: the static correction only. */
    private val staticOnly = MynaAimOffsets()
    private var unsavedTaps = 0
    /** Bumped whenever what [aimX] / [aimY] return may change (KeyDetector caches the last tap's result). */
    @JvmStatic var version = 0
        private set

    /** Taps are moved: aim assist is on and the main keyboard shows letters. */
    @JvmStatic var isEnabled = false
        private set
    private var aimAssist = false
    private var personal = true
    // geometry of the last letter layout (shifted or not, its letters are in the same places)
    private var keyboard: Keyboard? = null
    private var rowTops = IntArray(0)
    private var rowBottoms = IntArray(0)
    private var keyWidth = 1f
    private var rowHeight = 1f
    private var width = 1
    /** Identity of that geometry: changes when the keyboard is resized, re-laid out or its height changes. */
    private var layout = 0
    private var layoutSignature = 0

    private val taps = MynaAimTaps()
    private val learner = MynaAimLearner()

    fun init(context: Context) {
        val f = File(File(context.filesDir, "myna"), "aim_offsets.txt")
        file = f
        val w = Executors.newSingleThreadExecutor { r ->
            Thread(r, "MynaAimWriter").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }
        writer = w
        w.execute {
            val text = runCatching { if (f.exists()) f.readText() else null }.getOrNull()
            fromDisk = text?.let { MynaAimOffsets.parse(it) }
            loaded = true
        }
    }

    /** The file was read: start from it (UI thread; learning waits for this, so nothing is learned twice or lost). */
    private fun adoptLoaded() {
        if (adopted || !loaded) return
        fromDisk?.let { learned = it }
        fromDisk = null
        adopted = true
        version++
    }

    private fun current(): MynaAimOffsets = if (personal) learned else staticOnly

    /**
     * The main keyboard changed (MainKeyboardView.setKeyboard). Offsets apply only to letter layouts and only with aim
     * assist on; [personalized] is "Personalized suggestions".
     */
    @JvmStatic
    fun setKeyboard(keyboard: Keyboard, aimAssist: Boolean, personalized: Boolean, incognito: Boolean) {
        adoptLoaded()
        version++
        this.aimAssist = aimAssist
        // a field (or a restart of the same field) where nothing may be learned: what was waiting is dropped, so the
        // word typed before is not taught when this editor is left
        if (!personalized || incognito) onPrivacyChanged()
        personal = personalized
        if (!keyboard.mId.element.isAlphabet) {
            isEnabled = false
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
        val newTops = IntArray(order.size) { tops[order[it]] }
        val newBottoms = IntArray(order.size) { bottoms[order[it]] }
        val newKeyWidth = keyboard.mMostCommonKeyWidth.coerceAtLeast(1).toFloat()
        val newRowHeight = keyboard.mMostCommonKeyHeight.coerceAtLeast(1).toFloat()
        val newWidth = keyboard.mOccupiedWidth.coerceAtLeast(1)
        // the layout's identity: its name and language and where every letter is (case aside, so shift keeps it)
        var signature = keyboard.mId.subtype.mainLayoutName.hashCode() * 31 + keyboard.mId.subtype.locale.hashCode()
        for (key in keyboard.sortedKeys) {
            if (!MynaAimOffsets.isLetterCode(key.code)) continue
            signature = ((signature * 31 + Character.toLowerCase(key.code)) * 31 + key.x) * 31 + key.y
            signature = (signature * 31 + key.width) * 31 + key.height
        }
        if (!newTops.contentEquals(rowTops) || !newBottoms.contentEquals(rowBottoms) || newKeyWidth != keyWidth
                || newRowHeight != rowHeight || newWidth != width || signature != layoutSignature) layout++
        layoutSignature = signature
        rowTops = newTops
        rowBottoms = newBottoms
        keyWidth = newKeyWidth
        rowHeight = newRowHeight
        width = newWidth
        isEnabled = aimAssist && rowTops.isNotEmpty()
    }

    /** Row of a point, counted from the bottom row (0). */
    private fun rowOf(y: Int): Int {
        val n = rowTops.size
        for (i in 0 until n) if (y < rowBottoms[i]) return n - 1 - i
        return 0
    }

    /** [x] (keyboard coordinates) of a tap at ([x], [y]) after aim offsets. */
    @JvmStatic
    fun aimX(x: Int, y: Int): Int {
        if (!isEnabled) return x
        val o = current()
        val shifted = x - o.offsetX(rowOf(y), o.column(x.toFloat(), width.toFloat())) * keyWidth
        return shifted.roundToInt().coerceIn(0, width - 1)
    }

    /** [y] (keyboard coordinates) of a tap at ([x], [y]) after aim offsets; kept on the keys. */
    @JvmStatic
    fun aimY(x: Int, y: Int): Int {
        if (!isEnabled) return y
        val o = current()
        val shifted = y - o.offsetY(rowOf(y), o.column(x.toFloat(), width.toFloat())) * rowHeight
        return shifted.roundToInt().coerceIn(rowTops[0], rowBottoms[rowBottoms.size - 1] - 1)
    }

    /** The identity of the layout a tap is made on, taken before the keyboard handles it (-1: aim offsets are off). */
    @JvmStatic
    fun tapLayout(): Int = if (isEnabled) layout else -1

    /**
     * A key typed [code] (after the keyboard handled it). [x], [y] are the raw touch in keyboard coordinates, before
     * aim offsets ([Constants.NOT_A_COORDINATE] when it had none, e.g. a long-press popup), on layout [tapLayout]
     * (both taken before the event, which may switch keyboards). A letter joins the word being typed; anything else
     * that types text (space, punctuation, digits) ends it. [isPrivate]: learning is not allowed right now.
     */
    @JvmStatic
    fun onTap(code: Int, x: Int, y: Int, tapLayout: Int, isPrivate: Boolean) {
        if (code <= 0) return // shift, symbols, delete...: no text
        MynaKeyTargets.onTyped(code) // "Bigger likely keys" notices a reassigned letter that is backspaced and retyped
        MynaKept.onText(code) // punctuation ends the chain of kept words
        if (MynaAimOffsets.isLetterCode(code)) taps.add(code, x, y, tapLayout, isPrivate)
        else taps.clear()
    }

    /** Backspace inside the word being typed: [wholeWord] when it removed all of it. */
    @JvmStatic
    fun onDeleteInWord(wholeWord: Boolean) {
        if (wholeWord) taps.clear() else taps.deleteLast()
        MynaKeyTargets.onDeleteInWord(wholeWord)
    }

    /**
     * A word was committed (InputLogic.commitChosenWord, before the composer forgets it). The word held back before it
     * was kept, so it is learned now; this one is held back until the next. [typed] is what the taps spelled,
     * [committed] the word that went in (the keys meant). [mayLearn]: not incognito, personalized suggestions on.
     */
    @JvmStatic
    fun onWordCommitted(committed: CharSequence, typed: CharSequence, isBatchMode: Boolean, mayLearn: Boolean) {
        adoptLoaded()
        // the same held-back rule teaches the letter model of "Bigger likely keys" and whole-phrase suggestions
        MynaKept.onWordCommitted(committed, typed, isBatchMode, mayLearn && personal)
        val samples = learner.capture()
        if (aimAssist && personal && mayLearn && adopted && !isBatchMode && taps.spells(typed, layout, Constants.NOT_A_COORDINATE))
            capture(committed, samples)
        taps.clear()
        if (!mayLearn || !personal) {
            learner.forget() // the held word is not learned once learning was turned off
            samples.count = 0
        }
        val taught = learner.commit(learned)
        heldSession = session // the word now held was typed in this input session
        if (taught > 0) afterLearning(taught)
    }

    // Myna: input sessions (LatinIME.onStartInput, shown or hidden): the held word belongs to the one it was typed in
    private var session = 0
    private var sessionPrivate = false
    private var heldSession = -1

    /**
     * An input session started (LatinIME.onStartInput, also a restart without the keyboard shown). [isPrivate]: nothing
     * may be learned there (password, no-learning or incognito field, personalization off): the held word is dropped.
     */
    @JvmStatic
    fun onStartInput(isPrivate: Boolean) {
        session++
        sessionPrivate = isPrivate
        MynaKept.onStartInput(isPrivate)
        if (isPrivate) onPrivacyChanged()
    }

    /** The word held back was not kept as is (backspace into it, an undone autocorrect, the cursor moved, a swipe). */
    @JvmStatic
    fun forgetPendingWord() {
        learner.forget()
        taps.clear()
        MynaKept.forget()
    }

    /** Incognito or personalization was turned on / off: nothing typed so far may teach. */
    @JvmStatic
    fun onPrivacyChanged() {
        learner.forget()
        taps.clear()
        MynaKept.forget()
    }

    /**
     * The editor was left (LatinIME.onFinishInput). The word held back is dropped, not learned: Android can deliver
     * this exit after a hidden restart into a private field (e.g. during rotation), and one word's taps are not worth
     * that risk. Words teach only when the next word is committed in the same session.
     */
    @JvmStatic
    fun onEditorExit() {
        learner.forget()
        taps.clear()
        MynaKept.forget()
    }

    /** Forget what was learned (back to the static correction), also on disk. */
    @JvmStatic
    fun reset() {
        forgetPendingWord()
        learned = MynaAimOffsets()
        adopted = true
        unsavedTaps = 0
        version++
        save()
    }

    private fun afterLearning(taught: Int) {
        version++
        unsavedTaps += taught
        if (unsavedTaps >= SAVE_EVERY_TAPS) {
            unsavedTaps = 0
            save()
        }
    }

    /** Queue the model for the writer: copied here (the UI thread owns it), formatted and written there. */
    private fun save() {
        val f = file ?: return
        val w = writer ?: return
        toWrite.set(learned.copy())
        w.execute {
            val snapshot = toWrite.getAndSet(null) ?: return@execute // a later job already wrote a newer one
            if (!writeFileAtomically(f, snapshot.serialize())) {
                Log.w(TAG, "could not save aim offsets")
                toWrite.compareAndSet(null, snapshot) // stays dirty: the next save writes it (or a newer one)
            }
        }
    }

    /** Fills [samples] with each tap's raw offset from the centre of the key of its letter in [committed]. */
    private fun capture(committed: CharSequence, samples: MynaAimSamples) {
        val kb = keyboard ?: return
        if (Character.codePointCount(committed, 0, committed.length) != taps.count) return
        val o = learned
        var i = 0
        var index = 0
        while (i < committed.length) {
            val cp = Character.codePointAt(committed, i)
            i += Character.charCount(cp)
            val x = taps.xAt(index)
            val y = taps.yAt(index)
            index++
            if (!Character.isLetter(cp)) continue
            val key = kb.getKey(cp) ?: kb.getKey(Character.toLowerCase(cp)) ?: kb.getKey(Character.toUpperCase(cp)) ?: continue
            samples.add(rowOf(y), o.column(x.toFloat(), width.toFloat()),
                (x - (key.x + key.width / 2f)) / keyWidth, (y - (key.y + key.height / 2f)) / rowHeight)
        }
    }
}
