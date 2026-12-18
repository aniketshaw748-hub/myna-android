// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * What the keyboard shows in place of its keys when you tap the bird: the bird with its waves while
 * you talk ([VoiceStage]), then the words go to [type].
 *
 * The keyboard adds this view over its key area and removes it when [close] fires. It knows
 * nothing about the keyboard beyond the two colours it is given.
 */
class VoicePanel(
    context: Context,
    private val fill: Int,                         // the keyboard's background colour
    private val ink: Int,                          // the keyboard's text colour
    private val keep: Boolean,                     // false in incognito: the dictation is typed but not saved or shared
    private val type: (String) -> Unit,            // the words are ready: the keyboard types them (or keeps them), also after the panel left
    private val close: () -> Unit,                 // the panel is done: show the keys again
) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private val main = Handler(Looper.getMainLooper())
    private val muted = Color.argb(160, Color.red(ink), Color.green(ink), Color.blue(ink))
    private val soft = mix(fill, ink, 0.09f)                                   // quiet buttons

    private var session: Session? = null
    private var failed = false                     // an error is on show; the panel stays until Close
    private var gone = false                       // off the keyboard right now (it may come back while the words are worked out)
    private var started = false                    // a panel talks once; put back on the keyboard it only shows its work
    private var startedAt = 0L
    private val stage = VoiceStage(context)
    private val title = label("", 700, 18f, ink)
    private val hint = label("", 500, 14f, muted)
    private val timer = label("", 600, 14f, muted)
    private val leave = pill("Cancel") { leave() }
    private val tick = object : Runnable {
        override fun run() {
            val s = (SystemClock.uptimeMillis() - startedAt) / 1000
            timer.text = "%d:%02d".format(s / 60, s % 60)
            main.postDelayed(this, 500)
        }
    }

    // While the words are worked out the title cycles through Myna's "working words" (Unmumbling…).
    private var working = emptyList<String>()
    private var workingAt = 0
    private val nextWord = object : Runnable {
        override fun run() {
            workingAt = (workingAt + 1) % working.size
            title.animate().alpha(0f).setDuration(110).withEndAction {
                title.text = working[workingAt]
                title.animate().alpha(1f).setDuration(160).start()
            }.start()
            main.postDelayed(this, WORD_MS)
        }
    }

    init {
        setBackgroundColor(fill)
        isClickable = true                         // swallow touches so they never reach the keys underneath
        buildTalk()
    }

    /** True while this panel's dictation is listening or still being worked out. */
    val busy get() = session != null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        gone = false
        if (!started) { started = true; startTalking() }
        else if (session != null && stage.state == VoiceStage.State.WORKING) main.postDelayed(nextWord, WORD_MS)  // back while the words are worked out
    }

    override fun onDetachedFromWindow() {
        gone = true
        main.removeCallbacks(tick); main.removeCallbacks(nextWord)
        // The keyboard went away (Back, the app, another box, rotation, a reload). Only Cancel drops a dictation:
        // mid-sentence the talking stops here, and the words are worked out and handed to [type] as usual.
        if (stage.state == VoiceStage.State.LISTENING) stopTalking()
        super.onDetachedFromWindow()
    }

    // ---- talking -------------------------------------------------------------------------

    private fun buildTalk() {
        stage.onBirdTap = { onBirdTap() }
        addView(stage, LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { bottomMargin = px(54) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(title)
            addView(hint, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = px(3); marginStart = px(24); marginEnd = px(24) })
        }, LayoutParams(MATCH_PARENT, px(50), Gravity.BOTTOM).apply { bottomMargin = px(14) })
        // Cancel on the left, away from the bird key (top right), which is where the finger lands to start talking
        addView(leave, LayoutParams(WRAP_CONTENT, px(36), Gravity.TOP or Gravity.START)
            .apply { topMargin = px(12); marginStart = px(12) })
        addView(timer, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END)
            .apply { topMargin = px(20); marginEnd = px(18) })
    }

    private fun startTalking() {
        Session.problem(context)?.let { showProblem(it); return }
        val s = Session(context, keep,
            onLevel = { stage.setLevel(it) },
            onResult = { done(it) },
            onError = { fail(it) },
        )
        session = s
        if (!s.start()) { session = null; if (!failed) close(); return }
        stage.state = VoiceStage.State.LISTENING
        title.text = "Listening"
        hint.text = "Tap the bird when you're done"
        startedAt = SystemClock.uptimeMillis()
        tick.run()
    }

    private fun onBirdTap() {
        if (stage.state != VoiceStage.State.LISTENING) return
        stopTalking()
    }

    /** Stops listening; the words are worked out and arrive in [done]. */
    private fun stopTalking() {
        val s = session ?: return
        stage.state = VoiceStage.State.WORKING
        working = WorkingWords.shuffled(context); workingAt = 0
        title.text = working[0]
        hint.text = ""
        main.removeCallbacks(tick)
        if (!gone) main.postDelayed(nextWord, WORD_MS)
        s.stop()
    }

    /** The session ended: hand over what was heard, on the keyboard or not (the keyboard decides where it goes). */
    private fun done(text: String) {
        session = null
        main.removeCallbacks(tick); main.removeCallbacks(nextWord)
        if (failed) return
        type(text)
        if (!gone) close()
    }

    /** Cancel or Close: the keys come back at once; a recording still being wound up is thrown away. */
    private fun leave() {
        val s = session; session = null
        s?.cancel()
        close()
    }

    /** Something went wrong mid-way (the mic, the model): say it and stay until Close. */
    private fun fail(message: String) {
        failed = true
        main.removeCallbacks(tick); main.removeCallbacks(nextWord)
        stage.state = VoiceStage.State.IDLE
        title.animate().cancel(); title.alpha = 1f
        title.text = "That didn't work"
        hint.text = message
        timer.text = ""
        leave.text = "Close"
    }

    /** The model isn't downloaded or the mic isn't allowed: say so and offer the way to fix it. */
    private fun showProblem(p: Session.Problem) {
        title.text = if (p == Session.Problem.NO_MODEL) "Myna isn't downloaded yet" else "Myna can't hear you yet"
        hint.text = if (p == Session.Problem.NO_MODEL) "Open Myna to download it" else "Open Myna to allow the microphone"
        timer.text = ""
        leave.text = "Close"
        addView(pill("Open Myna", filled = true) {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            close()
        }, LayoutParams(WRAP_CONTENT, px(40), Gravity.TOP or Gravity.START).apply { topMargin = px(10); marginStart = px(12) })
    }

    // ---- parts ---------------------------------------------------------------------------

    /** [a] with [t] (0..1) of [b] mixed in. */
    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())

    private fun label(s: String, weight: Int, sp: Float, color: Int) = TextView(context).apply {
        text = s; setTextColor(color); Brand.type(this, weight, sp); gravity = Gravity.CENTER_HORIZONTAL
    }

    private fun pill(s: String, filled: Boolean = false, onClick: () -> Unit) = TextView(context).apply {
        text = s; Brand.type(this, 700, 14f); gravity = Gravity.CENTER
        setTextColor(if (filled) fill else ink)
        setPadding(px(16), 0, px(16), 0)
        this.background = GradientDrawable().apply {
            cornerRadius = 20 * dp
            setColor(if (filled) ink else soft)
        }
        Brand.pressable(this)
        setOnClickListener { onClick() }
    }

    private companion object {
        const val WORD_MS = 1500L                  // how long each working word stays
    }
}
