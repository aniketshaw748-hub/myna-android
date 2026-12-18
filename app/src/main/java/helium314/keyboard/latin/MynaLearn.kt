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
import helium314.keyboard.latin.settings.Settings
import android.os.Build
import android.view.inputmethod.InputConnection
import java.lang.ref.WeakReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.sin

/**
 * Myna learns from your fixes. After a dictation is typed, its text box is watched for a few minutes. When
 * you change one of its words by hand (retype it, pick a suggestion, select and replace), Myna learns from
 * it: the new word goes in your words if it is a name or a term, and what Myna wrote for one of your words
 * becomes a correction ([Words.learn]). Whenever a fix teaches Myna something, a small "Learned Notion" chip
 * pops up over the suggestions, once (tap it to undo exactly that). A fix that teaches nothing (an
 * ordinary-word fix the first time, a change of mind) shows nothing. Dictations made in incognito teach nothing.
 *
 * The box is never read per keystroke: a cursor or text change only (re)starts a short timer, and the
 * box is read when it runs out, while a dictation is being watched. The comparison is [Corrections].
 *
 * Nothing slow runs on the keyboard's main thread: the box is read, compared and learned from on one background
 * thread ([worker]), so an app that answers slowly can never freeze typing or the keyboard closing. A watch belongs
 * to one input session ([session]): it ends when the keys hide, the input finishes, the keyboard is destroyed, or the
 * field turns private (incognito, password), and a read or a result from an ended session is dropped. A read counts
 * only if the box did not change while it ran (the watch's [Watch.edits] still match). Hiding the keys never reads:
 * the last read that counted settles, if nothing changed after it. Learning is saved only while no private session
 * began since ([privacy]), and its chip shows only in the same box, in a field that is not private.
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

    private class Watch(
        val dictated: String, val before: String, val after: String, val field: String?, val until: Long,
        val session: Int, val privacy: Int,
    ) {
        val done = HashSet<String>()                         // fixes already handled, "heard>typed" in lower case
        var pending: List<Corrections.Fix> = emptyList()     // seen while a word was still being typed
        var edits = 0                                        // cursor or text changes seen; a read counts only if none came during it
        var verified = 0                                     // [edits] as of the last read that counted
        var reading = false                                  // a read is running on the worker
        var again = false                                    // and another was asked for meanwhile
        var seen: List<String>? = null                       // the dictation as the last read that counted saw it (tokens)
        var deletes = 0                                      // backspaces into the text (the keyboard's) during the watch
        var deletesAtRead = 0                                // [deletes] as of the last read that counted
        var historyDone = false                              // its final text went to the suggestions (MynaHistoryFeed)
    }

    private val main = Handler(Looper.getMainLooper())
    /** Reads the box, compares and learns, one job at a time, off the main thread (an app can be slow to answer). */
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MynaLearn").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }
    private var ime: LatinIME? = null                        // only while a watch runs; never kept by queued work
    /** The keyboard, for showing a chip in a later session; weak, so it never keeps a destroyed one alive. */
    private var keys: WeakReference<LatinIME>? = null
    private fun keysIme(): LatinIME? = keys?.get()
    private var watch: Watch? = null
    /** The input session a watch belongs to: bumped when the keys hide, the input finishes or the keyboard goes. */
    private var session = 0
    /** Bumped when a private session begins (incognito, a password field): learning queued before it is not saved. */
    @Volatile private var privacy = 0
    /** Bumped when the keyboard is destroyed: learning and chips from before are dropped. */
    @Volatile private var generation = 0
    /** Bumped for every new editor (not a restart of the same one): a chip and a watch stay with their editor. */
    private var editorInstance = 0
    private var typing = false                               // the box has a word being composed
    private var shown = true                                 // the keys are up (false between hide and show)
    private var chip: Chip? = null
    private var late: Lesson? = null                         // learned while the keys were hidden: shown when they return
    private val check = Runnable { readBox() }
    private val fade = Runnable { hideChip(animated = true) }
    private var lateTries = 0
    private val showLate = object : Runnable {
        override fun run() {
            val l = late ?: return
            val c = keysIme()
            val now = SystemClock.uptimeMillis()
            if (MynaLateChip.expired(l, now, LATE_CHIP_MS) || l.privacy != privacy) { late = null; return }
            // only in the box it was learned in, and never over a password or incognito field
            if (c == null || !MynaLateChip.showableIn(l, field(c), privateField())) return
            if (keysShown()) { late = null; showChip(l) }
            else if (++lateTries < 10) main.postDelayed(this, 200)   // the keys are still coming up
        }
    }

    /** What some fixes taught: the words for the chip, and how to take exactly that back (application context only). */
    private class Lesson(
        words: List<String>, val undo: () -> Unit, field: String?, val privacy: Int, val generation: Int,
        at: Long = SystemClock.uptimeMillis()
    ) : MynaLateChip.Pending(words, field, at)

    /**
     * The voice panel's "type": types [text] at the cursor, then watches it for fixes unless [keep] is false. The text
     * goes in first and nothing is read from the box on the main thread: the watch is built from a snapshot taken on
     * the worker after the insertion ([startWatch]), and only if that snapshot shows the dictation right before the cursor.
     */
    fun type(ime: LatinIME, text: String, keep: Boolean) {
        val watchIt = keep && !privateField() && text.isNotBlank()
        ime.onDictatedText(text)
        watch?.let { w -> if (valid(ime, w) && !w.reading && w.edits == w.verified) learnHistory(w) }
        forget()
        session++
        shown = true
        keys = WeakReference(ime)
        if (!watchIt) return
        val ic = ime.currentInputConnection ?: return
        this.ime = ime
        val s = session; val p = privacy; val f = field(ime)
        val n = CONTEXT + text.length + 1                    // one char more than the anchor: tells whether the box start was reached
        worker.execute {
            val around = runCatching { readAround(ic, n, CONTEXT) }.getOrNull()
            main.post { startWatch(text, around, s, p, f) }
        }
    }

    /** Main thread: the post-insert snapshot is back. The watch starts only in the same session, box and privacy. */
    private fun startWatch(text: String, around: Pair<String, String>?, s: Int, p: Int, f: String?) {
        if (s != session || p != privacy || watch != null) return
        val c = ime ?: return
        if (field(c) != f || privateField() || around == null) return
        val (before, after) = around
        if (!before.endsWith(text)) return                   // the dictation is not where it went in: nothing to verify against
        watch = Watch(text, edged(before.dropLast(text.length), CONTEXT, start = true), edged(after, CONTEXT, start = false),
            f, SystemClock.uptimeMillis() + WATCH_MS, s, p)
    }

    /**
     * Text before and after the cursor, at most [before] and [after] chars (worker thread). One snapshot where Android
     * has it (both sides seen at the same moment), else two reads. Null if the app does not answer.
     */
    private fun readAround(ic: InputConnection, before: Int, after: Int): Pair<String, String>? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val t = ic.getSurroundingText(before, after, 0)
            if (t != null && t.selectionStart in 0..t.text.length && t.selectionEnd in t.selectionStart..t.text.length)
                return t.text.subSequence(0, t.selectionStart).toString() to t.text.subSequence(t.selectionEnd, t.text.length).toString()
        }
        val b = ic.getTextBeforeCursor(before, 0)?.toString() ?: return null
        val a = ic.getTextAfterCursor(after, 0)?.toString() ?: return null
        return b to a
    }

    /** From LatinIME.onUpdateSelection: the cursor moved or the text changed. Cheap: no reading here. */
    fun onSelectionChanged(ime: LatinIME, composingStart: Int, composingEnd: Int) {
        val w = watch ?: return
        // the watch ran out with the box as last read: that is the text the user kept
        if (SystemClock.uptimeMillis() > w.until && !w.reading && w.edits == w.verified) learnHistory(w)
        w.edits++                                            // a read running now no longer shows the box as it is
        if (privateField()) { onPrivateSession(); return }   // incognito switched on in this very box
        if (!valid(ime, w)) { forget(); return }
        typing = composingStart in 0 until composingEnd
        main.removeCallbacks(check)
        main.postDelayed(check, if (typing) QUIET_TYPING_MS else QUIET_MS)
    }

    /**
     * From LatinIME.onFinishInputView: the keys went away, and with them this input session. Nothing is read here (an
     * app that answers slowly must not hold the keyboard up): if the box did not change since the last read that
     * counted, what it saw mid-word settles now. What it taught shows when the keys come back to the same box.
     */
    fun onKeyboardHidden() {
        main.removeCallbacks(check)
        main.removeCallbacks(showLate)
        hideChip()
        shown = false
        val w = watch
        val c = ime
        if (w != null && c != null && valid(c, w) && !w.reading && w.edits == w.verified) {
            settleLastSeen(w)
            learnHistory(w)
        }
        endSession()
    }

    /** From LatinIME.onFinishInput: the editor is done. A watch or a read still running for it is dropped. */
    fun onInputFinished() = endSession()

    /** From LatinIME.onStartInput: [restarting] false is a new editor, even one with the same app, id and type. */
    fun onInputStarted(restarting: Boolean) { if (!restarting) editorInstance++ }

    /** From LatinIME.onDestroy: nothing of this keyboard instance is kept. */
    fun onDestroy() {
        generation++
        endSession()
        main.removeCallbacks(showLate)
        hideChip()
        late = null
        keys = null
    }

    /**
     * Incognito began (or a private field is in use): the watch ends, waiting chips go, and learning still queued on
     * the worker is not saved. From [onSelectionChanged], LatinIME.onStartInputView and the incognito setting.
     */
    fun onPrivateSession() {
        privacy++
        endSession()
        main.removeCallbacks(showLate)
        hideChip()
        late = null
    }

    private fun endSession() {
        forget()
        session++
        ime = null
    }

    /** From InputLogic: backspace (or delete of a selection) into text, not inside a word being typed. Main thread. */
    fun onBackspaceInText() {
        watch?.let { it.deletes++ }
    }

    /**
     * The dictation's text, as the last read that counted saw it (or as typed, if the box never changed), goes to the
     * suggestions as a word sequence ([MynaHistoryFeed]), once. Not in a private field or after a private session began.
     */
    private fun learnHistory(w: Watch) {
        if (w.historyDone) return
        w.historyDone = true
        if (w.privacy != privacy || privateField()) return
        val c = ime ?: keysIme() ?: return
        val tokens = w.seen ?: if (w.verified == 0 && w.edits == 0) MynaTextRuns.tokens(w.dictated) else return
        runCatching { MynaHistoryFeed.learnDictation(c, tokens) }
            .onFailure { android.util.Log.w("MynaLearn", "could not teach a dictation to the suggestions", it) }
        log { "dictation taught to suggestions: ${tokens.size} tokens" }
    }

    /** What the last read that counted saw mid-word settles (the keys are gone, so it was the last look). */
    private fun settleLastSeen(w: Watch) {
        settle(w, w.pending)
        w.pending = emptyList()
    }

    /** From LatinIME.onStartInputView: the keys are back. A chip learned while they were hidden shows now. */
    fun onKeyboardShown(ime: LatinIME) {
        shown = true
        keys = WeakReference(ime)
        MynaHistoryFeed.onKeyboardShown(ime) // dictations and chat lines waiting for the keyboard go to the suggestions
        if (privateField()) { if (late != null || watch != null) onPrivateSession(); return }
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

    /** The watch still applies: its own session, within its time, in the box it was made for, not private. */
    private fun valid(c: LatinIME, w: Watch): Boolean =
        w.session == session && w.privacy == privacy && SystemClock.uptimeMillis() <= w.until && field(c) == w.field &&
            !privateField()

    /** A password field, or one the app or the user keeps private (incognito): nothing learned, no chip there. */
    private fun privateField(): Boolean = runCatching { Settings.getValues().mIncognitoModeEnabled }.getOrDefault(true)

    /**
     * Starts a read of the box on [worker]; [onRead] applies it on the main thread if it is still the same session and
     * the box did not change meanwhile. Read the app's box directly, and never skip a read because the connection was
     * once slow: HeliBoard marks it "slow" for 10 minutes after any read of 200 ms (ours are long), longer than a
     * dictation is watched, so fixes went unnoticed. Being off the main thread, a slow read costs nothing but its time.
     */
    private fun readBox(): Boolean {
        val w = watch ?: return false
        val c = ime ?: return false
        if (!valid(c, w)) { forget(); return false }
        if (w.reading) { w.again = true; return true }       // one read at a time; this one follows it
        if (c.mInputLogic.mConnection.hasSelection()) return false // selecting to replace: the next change brings the result
        val ic = c.currentInputConnection ?: return false
        val n = minOf(6000, 1000 + 2 * w.dictated.length)
        val edits = w.edits
        w.reading = true
        worker.execute {
            var tokens: List<String>? = null
            val r = runCatching {
                val (before, after) = readAround(ic, n, n) ?: return@runCatching null
                val now = edged(before, n, start = true) + edged(after, n, start = false)
                tokens = Corrections.finalTokens(w.dictated, now, w.before, w.after)
                Corrections.check(w.dictated, now, w.before, w.after)
            }.getOrNull()
            main.post { onRead(w, edits, r, tokens) }
        }
        return true
    }

    /** A read of the box finished ([r] null: the app did not answer). Main thread. */
    private fun onRead(w: Watch, edits: Int, r: Corrections.Result?, tokens: List<String>? = null) {
        w.reading = false
        val again = w.again
        w.again = false
        if (watch !== w) return                              // the session ended meanwhile, or a new dictation
        val c = ime ?: return
        if (!valid(c, w)) { forget(); return }
        if (w.edits != edits) {                              // the box changed during the read: it shows nothing current
            if (again) readBox()                             // (else the timer of that change reads it again)
            return
        }
        if (r == null) return                                // no answer: the next change brings another read
        val firstRead = w.verified == 0
        w.verified = edits
        if (r.there && tokens != null) { w.seen = tokens; w.deletesAtRead = w.deletes }
        log { "read there=${r.there} typing=$typing fixes=${r.fixes.map { it.heard + ">" + it.typed }} pending=${w.pending.map { it.heard + ">" + it.typed }}" }
        if (!r.there) {                                      // sent, cleared or rewritten: what was last seen mid-word counts
            // gone without a backspace of the keyboard since the last read: sent (the app cleared the box), so the text
            // as last read was kept; deleted by hand, it teaches nothing
            if (w.seen == null && firstRead) w.seen = MynaTextRuns.tokens(w.dictated) // sent before any read: as typed
            if (w.deletes == w.deletesAtRead) learnHistory(w)
            settle(w, w.pending)
            forget()
            return
        }
        if (typing) {                                        // don't learn "Not" on the way to "Notion"
            if (r.fixes.isNotEmpty() && same(r.fixes, w.pending)) { w.pending = emptyList(); settle(w, r.fixes) }
            else { w.pending = r.fixes; if (r.fixes.isNotEmpty()) main.postDelayed(check, SETTLE_MS) }
            return
        }
        w.pending = emptyList()
        settle(w, r.fixes)
    }

    /**
     * Learns from [fixes] not handled yet, on [worker] (it may open the keyboard's dictionaries). Whatever they
     * taught (a new word, or a correction Myna will now make) gets one chip: now if the keys are up in the same box,
     * else when they come back to it. Saved only if no private session began in between.
     */
    private fun settle(w: Watch, fixes: List<Corrections.Fix>) {
        val app = (ime ?: return).applicationContext
        val fresh = fixes.filter { f -> w.done.add(f.heard.lowercase() + ">" + f.typed.lowercase()) }
        if (fresh.isEmpty()) return
        val field = w.field
        val p = w.privacy
        val g = generation
        worker.execute {
            val lesson = runCatching { learn(app, fresh, field, p, g) }
                .onFailure { android.util.Log.w("MynaLearn", "could not learn from a fix", it) }.getOrNull()
                ?: return@execute
            main.post { deliver(lesson) }
        }
    }

    /** Learning from [p]'s time may still be saved: no private session began since. Any thread. */
    private fun maySave(p: Int, g: Int) = p == privacy && g == generation && !privateField()

    /** Learns from [fixes] (worker thread). Null when they taught nothing Myna will do differently, or may not be saved. */
    private fun learn(app: Context, fixes: List<Corrections.Fix>, field: String?, p: Int, g: Int): Lesson? {
        val mayWrite = { maySave(p, g) }                        // checked again inside Words, right before each write
        val words = ArrayList<String>()
        val undo = ArrayList<() -> Unit>()
        for (f in fixes) {
            if (!mayWrite()) break                              // incognito began: nothing more is saved
            val oneForOne = ' ' !in f.heard && ' ' !in f.typed
            val isNew = ' ' !in f.typed && worthSaving(app, f)   // a new word of yours is one word
            val yours = isNew || Words.list(app).any { it.equals(f.typed, ignoreCase = true) }
            if (!mayWrite()) break
            // Words made into one only count as a fix when that made one of your words ("every one" to "everyone" does not).
            if (oneForOne || yours) Words.noteFix(app, f.heard, f.typed)
            if (isNew) Words.add(app, f.typed, mayWrite)
            val taught = Words.learn(app, f.heard, f.typed, mayWrite)     // what Myna wrote for your word, or a change of its own you took back
            log { "settle ${f.heard}>${f.typed} new=$isNew correction=${taught.correction}" }
            if (!isNew && !taught.correction) continue          // nothing Myna will do differently: no chip
            words += f.typed
            undo += { Words.unlearn(app, taught); if (isNew) Words.drop(app, f.typed) }
        }
        if (words.isEmpty()) return null
        // the undo runs on the worker too, after any learning still queued there
        return Lesson(words, { worker.execute { runCatching { undo.asReversed().forEach { it() } } } }, field, p, g)
    }

    /** Shows [lesson]'s chip now, or keeps it for when the keys come back to its box. Main thread. */
    private fun deliver(lesson: Lesson) {
        if (lesson.privacy != privacy || lesson.generation != generation) return // private since, or the keyboard was destroyed
        val c = keysIme()
        if (c != null && shown && keysShown() && MynaLateChip.showableIn(lesson, field(c), privateField())) {
            showChip(lesson)
            return
        }
        keepForLater(lesson)
    }

    private fun keepForLater(lesson: Lesson) {
        val before = late?.takeUnless { MynaLateChip.expired(it, SystemClock.uptimeMillis(), LATE_CHIP_MS) || it.privacy != privacy }
        late = if (before == null || !MynaLateChip.canMerge(before, lesson)) lesson
            else Lesson(before.words + lesson.words, { lesson.undo(); before.undo() }, lesson.field, lesson.privacy, lesson.generation, at = before.at)
    }

    // words are logged only with Debug mode switched on by hand, never in a private box (DebugFlags), in any build
    private inline fun log(s: () -> String) { if (helium314.keyboard.latin.define.DebugFlags.DEBUG_ENABLED) android.util.Log.i("MynaLearn", s()) }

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

    /** The box: one editor instance (not a restart of it) in one app, field and type. Also used by [MynaVoice]. */
    fun field(ime: LatinIME): String? =
        ime.currentInputEditorInfo?.let { "$editorInstance/${it.packageName}/${it.fieldId}/${it.inputType}" }

    // ---- the chip ------------------------------------------------------------------------

    /**
     * "Learned <word>" over the suggestions, clear of the menu button (left) and the bird key (right).
     * If the keys cannot show it right now, it waits for them like one learned while they were hidden.
     */
    private fun showChip(lesson: Lesson) {
        hideChip()
        val c = keysIme() ?: return
        val switcher = KeyboardSwitcher.getInstance()
        val root = switcher.inputRoot as? FrameLayout
        if (root == null || !keysShown()) { keepForLater(lesson); return }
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

/**
 * The rules for a "Learned" chip that waits for the keys to come back (kept free of Android so they can be tested on
 * the JVM): it belongs to the box it was learned in, shows only there and never in a private field, lasts a minute,
 * and only joins another waiting chip from the same box that has not run out (keeping the older one's clock).
 */
internal object MynaLateChip {
    open class Pending(val words: List<String>, val field: String?, val at: Long)

    fun expired(p: Pending, now: Long, maxAgeMs: Long): Boolean = now > p.at + maxAgeMs

    fun showableIn(p: Pending, fieldNow: String?, privateField: Boolean): Boolean = !privateField && p.field == fieldNow

    fun canMerge(waiting: Pending, new: Pending): Boolean = waiting.field == new.field
}
