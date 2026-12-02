// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.aniket.voicebubble.Bird
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.Corrections
import com.aniket.voicebubble.Keyboard
import com.aniket.voicebubble.Prefs
import com.aniket.voicebubble.Words
import helium314.keyboard.keyboard.KeyboardSwitcher
import kotlin.math.PI
import kotlin.math.sin

/**
 * Myna learns from your fixes. After a dictation is typed, its text box is watched for a few minutes. When
 * you change one of its words by hand (retype it, pick a suggestion, select and replace), Myna learns from
 * it: the new word goes in your words if it is a name or a term, and what Myna wrote for one of your words
 * becomes a correction ([Words.learn]). Whenever a fix teaches Myna something, a small "Learned Hapie" chip
 * pops up over the suggestions, once (tap it to undo exactly that). A fix that teaches nothing (an
 * ordinary-word fix the first time, a change of mind) shows nothing. Dictations made in incognito teach nothing.
 *
 * The box is never read per keystroke: a cursor or text change only (re)starts a short timer, and the
 * box is read when it runs out, while a dictation is being watched. The comparison is [Corrections].
 */
object MynaLearn {
    private const val WATCH_MS = 3 * 60_000L      // how long after a dictation a fix still counts
    private const val QUIET_MS = 700L             // read the box this long after the last cursor or text change
    private const val QUIET_TYPING_MS = 900L      // a little longer while a word is still being typed
    private const val SETTLE_MS = 1500L           // a fix seen mid-word counts once nothing changed for this long more
    private const val CONTEXT = 300               // chars around the dictation kept as anchors
    private const val CHIP_MS = 2500L
    private const val UNDONE_MS = 1200L
    private const val LATE_CHIP_MS = 60_000L      // a chip the hidden keyboard could not show waits this long for it

    private class Watch(val dictated: String, val before: String, val after: String, val field: String?, val until: Long) {
        val done = HashSet<String>()                         // fixes already handled, "heard>typed" in lower case
        var pending: List<Corrections.Fix> = emptyList()     // seen while a word was still being typed
    }

    private val main = Handler(Looper.getMainLooper())
    private var ime: LatinIME? = null
    private var watch: Watch? = null
    private var typing = false                               // the box has a word being composed
    private var chip: Chip? = null
    private var late: Lesson? = null                         // learned while the keys were hidden: shown when they return
    private val check = Runnable { readBox() }
    private val fade = Runnable { hideChip(animated = true) }
    private var lateTries = 0
    private val showLate = object : Runnable {
        override fun run() {
            val l = late ?: return
            if (SystemClock.uptimeMillis() > l.at + LATE_CHIP_MS) { late = null; return }
            if (keysShown()) { late = null; showChip(l) }
            else if (++lateTries < 10) main.postDelayed(this, 200)   // the keys are still coming up
        }
    }

    /** What some fixes taught: the words for the chip, and how to take exactly that back. */
    private class Lesson(val words: List<String>, val undo: () -> Unit, val at: Long = SystemClock.uptimeMillis())

    /** The voice panel's "type": types [text] at the cursor, then watches it for fixes unless [keep] is false. */
    fun type(ime: LatinIME, text: String, keep: Boolean) {
        val ic = ime.mInputLogic.mConnection
        val before = if (keep) ic.getTextBeforeCursor(CONTEXT, 0)?.toString() else null
        val after = if (keep) ic.getTextAfterCursor(CONTEXT, 0)?.toString() else null
        ime.onDictatedText(text)
        forget()
        if (before == null || after == null || text.isBlank()) return
        this.ime = ime
        watch = Watch(text, edged(before, CONTEXT, start = true), edged(after, CONTEXT, start = false),
            field(ime), SystemClock.uptimeMillis() + WATCH_MS)
    }

    /** From LatinIME.onUpdateSelection: the cursor moved or the text changed. Cheap: no reading here. */
    fun onSelectionChanged(ime: LatinIME, composingStart: Int, composingEnd: Int) {
        val w = watch ?: return
        if (SystemClock.uptimeMillis() > w.until || field(ime) != w.field) { forget(); return }
        typing = composingStart in 0 until composingEnd
        main.removeCallbacks(check)
        main.postDelayed(check, if (typing) QUIET_TYPING_MS else QUIET_MS)
    }

    /**
     * From LatinIME.onFinishInputView: the keys went away. The box is read one last time (a fix made just
     * before is not lost), and what it taught is shown when the keys come back soon after.
     */
    fun onKeyboardHidden() {
        main.removeCallbacks(check)
        main.removeCallbacks(showLate)
        hideChip()
        val w = watch ?: return
        readBox(final = true)
        settle(w, w.pending, quiet = true)
        w.pending = emptyList()
    }

    /** From LatinIME.onStartInputView: the keys are back. A chip learned while they were hidden shows now. */
    fun onKeyboardShown() {
        log { "keys shown, late=${late?.words}" }
        if (late == null) return
        lateTries = 0
        main.removeCallbacks(showLate)
        main.postDelayed(showLate, 350)                      // once the keys are laid out
    }

    private fun keysShown(): Boolean {
        val root = KeyboardSwitcher.getInstance().inputRoot
        return root != null && root.isShown && root.width > 0
    }

    private fun readBox(final: Boolean = false) {
        val w = watch ?: return
        val c = ime ?: return
        val rich = c.mInputLogic.mConnection
        // Read the app's box directly, and never skip a read because the connection was once slow: HeliBoard
        // marks it "slow" for 10 minutes after any read of 200 ms (ours are long), longer than a dictation is
        // watched, so fixes went unnoticed. We only read once the box has been still, so a slow read costs little.
        val ic = c.currentInputConnection ?: return
        if (rich.hasSelection()) return                      // selecting to replace: the next change brings the result
        val n = minOf(6000, 1000 + 2 * w.dictated.length)
        val before = ic.getTextBeforeCursor(n, 0)?.toString() ?: return
        val after = ic.getTextAfterCursor(n, 0)?.toString() ?: return
        val r = Corrections.check(w.dictated, edged(before, n, start = true) + edged(after, n, start = false), w.before, w.after)
        log { "read there=${r.there} typing=$typing final=$final fixes=${r.fixes.map { it.heard + ">" + it.typed }} pending=${w.pending.map { it.heard + ">" + it.typed }}" }
        if (!r.there) {                                      // sent, cleared or rewritten: what was last seen mid-word counts
            settle(w, w.pending, quiet = final)
            forget()
            return
        }
        if (typing && !final) {                              // don't learn "Hap" on the way to "Hapie"
            if (r.fixes.isNotEmpty() && same(r.fixes, w.pending)) { w.pending = emptyList(); settle(w, r.fixes, quiet = false) }
            else { w.pending = r.fixes; if (r.fixes.isNotEmpty()) main.postDelayed(check, SETTLE_MS) }
            return
        }
        w.pending = emptyList()
        settle(w, r.fixes, quiet = final)
    }

    /**
     * Learns from [fixes] not handled yet. Whatever they taught (a new word, or a correction Myna will now
     * make) gets one chip: now, or when the keys come back if [quiet] (they are hidden).
     */
    private fun settle(w: Watch, fixes: List<Corrections.Fix>, quiet: Boolean) {
        val c = ime ?: return
        val words = ArrayList<String>()
        val undo = ArrayList<() -> Unit>()
        for (f in fixes) {
            if (!w.done.add(f.heard.lowercase() + ">" + f.typed.lowercase())) continue
            val oneForOne = ' ' !in f.heard && ' ' !in f.typed
            val isNew = ' ' !in f.typed && worthSaving(c, f)     // a new word of yours is one word
            val yours = isNew || Words.list(c).any { it.equals(f.typed, ignoreCase = true) }
            // Words made into one only count as a fix when that made one of your words ("every one" to "everyone" does not).
            if (oneForOne || yours) Words.noteFix(c, f.heard, f.typed)
            if (isNew) Words.add(c, f.typed)
            val taught = Words.learn(c, f.heard, f.typed)       // what Myna wrote for your word, or a change of its own you took back
            log { "settle ${f.heard}>${f.typed} new=$isNew correction=${taught.correction} quiet=$quiet" }
            if (!isNew && !taught.correction) continue          // nothing Myna will do differently: no chip
            words += f.typed
            undo += { Words.unlearn(c, taught); if (isNew) Words.drop(c, f.typed) }
        }
        if (words.isEmpty()) return
        val lesson = Lesson(words, { undo.asReversed().forEach { it() } })
        if (!quiet) { showChip(lesson); return }
        val before = late
        late = if (before == null) lesson else Lesson(before.words + words, { lesson.undo(); before.undo() })
    }

    private inline fun log(s: () -> String) { if (BuildConfig.DEBUG) android.util.Log.i("MynaLearn", s()) }

    /** A name or a term: unknown to the keyboard's dictionary, or capitalised inside a sentence. Not one of yours yet. */
    private fun worthSaving(c: Context, f: Corrections.Fix): Boolean {
        val w = f.typed
        if (w.length < 2 || w.none { it.isLetter() } || w.startsWith("I'") || w.startsWith("I’")) return false
        if (Words.list(c).any { it.equals(w, ignoreCase = true) }) return false
        val unknown = runCatching { Keyboard.link?.isWord(w) }.getOrNull() == false
        val capital = w.drop(1).any { it.isUpperCase() } || (w[0].isUpperCase() && !f.startsSentence)
        return unknown || capital
    }

    private fun same(a: List<Corrections.Fix>, b: List<Corrections.Fix>) =
        a.size == b.size && a.indices.all { a[it].heard == b[it].heard && a[it].typed == b[it].typed }

    private fun forget() {
        main.removeCallbacks(check)
        watch = null
        typing = false
    }

    /** [s] read from the box with a limit of [n] chars: marks the box's edge when the read reached it. */
    private fun edged(s: String, n: Int, start: Boolean) =
        if (s.length >= n) s else if (start) Corrections.EDGE + s else s + Corrections.EDGE

    private fun field(ime: LatinIME): String? =
        ime.currentInputEditorInfo?.let { "${it.packageName}/${it.fieldId}/${it.inputType}" }

    // ---- the chip ------------------------------------------------------------------------

    /**
     * "Learned <word>" over the suggestions, clear of the menu button (left) and the bird key (right).
     * If the keys cannot show it right now, it waits for them like one learned while they were hidden.
     */
    private fun showChip(lesson: Lesson) {
        hideChip()
        val c = ime ?: return
        val switcher = KeyboardSwitcher.getInstance()
        val root = switcher.inputRoot as? FrameLayout
        if (root == null || !keysShown()) { late = lesson; return }
        val word = lesson.words.joinToString(", ")
        val dp = c.resources.displayMetrics.density
        val strip = switcher.stripContainer?.takeIf { it.isShown && it.height > 0 }
        val band: View = strip ?: switcher.mainFrame ?: return
        val rootAt = IntArray(2).also { root.getLocationInWindow(it) }
        val bandAt = IntArray(2).also { band.getLocationInWindow(it) }
        val bandH = strip?.height ?: (44 * dp).toInt()
        val h = (bandH - 10 * dp).toInt().coerceIn((28 * dp).toInt(), (36 * dp).toInt())
        val v = Chip(root.context, word, h, root.width - 2 * (56 * dp).toInt()) { undo(it, lesson) }
        root.addView(v, FrameLayout.LayoutParams(WRAP_CONTENT, h, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = bandAt[1] - rootAt[1] + (bandH - h) / 2 })
        chip = v
        v.pop(Prefs(c).buzz)
        main.postDelayed(fade, CHIP_MS)
    }

    private fun undo(v: Chip, lesson: Lesson) {
        lesson.undo()
        log { "undo ${lesson.words}" }
        v.undone()
        main.removeCallbacks(fade)
        main.postDelayed(fade, UNDONE_MS)
    }

    private fun hideChip(animated: Boolean = false) {
        main.removeCallbacks(fade)
        val v = chip ?: return
        chip = null
        v.animate().cancel()
        if (!animated) { (v.parent as? ViewGroup)?.removeView(v); return }
        v.isClickable = false
        v.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(200)
            .withEndAction { (v.parent as? ViewGroup)?.removeView(v) }.start()
    }

    /** A melon pill: the bird, then "Learned" and the word. Tap to undo. */
    private class Chip(c: Context, private val word: String, h: Int, maxW: Int, onTap: (Chip) -> Unit) : LinearLayout(c) {
        private val dp = resources.displayMetrics.density
        private val bird = Chirp(c)
        private val lead = TextView(c)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padStart = (h * 0.34f).toInt(); val padEnd = (h * 0.48f).toInt()
            setPadding(padStart, 0, padEnd, 0)
            background = GradientDrawable().apply { setColor(Brand.MELON); cornerRadius = h / 2f }
            elevation = 2 * dp
            val birdW = (h * 0.62f).toInt(); val gap = (6 * dp).toInt(); val space = (4 * dp).toInt()
            addView(bird, LayoutParams(birdW, (birdW * 0.8f).toInt()).apply { marginEnd = gap })
            lead.text = "Learned"
            Brand.type(lead, 520, 14f)
            lead.setTextColor(Color.argb(200, Color.red(Brand.INK), Color.green(Brand.INK), Color.blue(Brand.INK)))
            addView(lead, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(TextView(c).apply {
                text = word
                Brand.type(this, 720, 14f)
                setTextColor(Brand.INK)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = (maxW - padStart - padEnd - birdW - gap - space - lead.paint.measureText("Learned").toInt()).coerceAtLeast(h)
            }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = space })
            contentDescription = "Learned $word. Tap to undo."
            isClickable = true
            Brand.pressable(this, 0.96f)
            setOnClickListener { onTap(this) }
        }

        /** In with a small overshoot (0.9 to 1.03 to 1, about 220 ms), one chirp, one light tick. */
        fun pop(buzz: Boolean) {
            alpha = 0f; scaleX = 0.9f; scaleY = 0.9f
            animate().alpha(1f).scaleX(1.03f).scaleY(1.03f).setDuration(140).setInterpolator(DecelerateInterpolator())
                .withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(80).setInterpolator(AccelerateDecelerateInterpolator()).start() }
                .start()
            bird.chirp(110)
            post {
                if (buzz) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                announceForAccessibility(contentDescription)
            }
        }

        fun undone() {
            lead.text = "Removed"
            bird.open = 0f
            setOnClickListener(null)
            isClickable = false
            contentDescription = "Removed $word"
            announceForAccessibility(contentDescription)
        }
    }

    /** The bird, facing the words, with a bill that can open. */
    private class Chirp(c: Context) : View(c) {
        private val bird = Bird()
        private var anim: ValueAnimator? = null
        var open = 0f
            set(v) { field = v; invalidate() }

        /** The bill opens once and closes, like a chirp. */
        fun chirp(delay: Long) {
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = delay; duration = 320
                addUpdateListener { open = 0.85f * sin(PI * it.animatedFraction).toFloat() }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            anim?.cancel(); anim = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = minOf(width.toFloat(), height * Bird.W / Bird.H) * 0.9f
            bird.draw(canvas, width / 2f, height / 2f, w, Brand.INK, open, faceRight = true)
        }
    }
}
