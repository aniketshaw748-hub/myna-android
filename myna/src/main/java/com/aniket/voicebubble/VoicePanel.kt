// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * What the keyboard shows in place of its keys when you tap the bird: the bird with its waves while
 * you talk, then the words go to [type]. Long-pressing the bird key opens it as [Mode.RECENT]: your
 * last dictations, tap one to type it again.
 *
 * The keyboard adds this view over its key area and removes it when [close] fires. It knows
 * nothing about the keyboard beyond the two colours it is given.
 */
class VoicePanel(
    context: Context,
    private val mode: Mode,
    private val fill: Int,                         // the keyboard's background colour
    private val ink: Int,                          // the keyboard's text colour
    private val keep: Boolean,                     // false in incognito: the dictation is typed but not saved or shared
    private val type: (String) -> Unit,            // types the text at the cursor
    private val close: () -> Unit,                 // the panel is done: show the keys again
) : FrameLayout(context) {
    enum class Mode { TALK, RECENT }

    private val dp = resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private val main = Handler(Looper.getMainLooper())
    private val muted = Color.argb(160, Color.red(ink), Color.green(ink), Color.blue(ink))
    private val soft = mix(fill, ink, 0.09f)                                   // quiet buttons
    private val card = mix(fill, Color.WHITE, if (Color.luminance(fill) > 0.5f) 0.8f else 0.1f)   // rows, like the keys

    private var session: Session? = null
    private var failed = false                     // an error is on show; the panel stays until Close
    private var gone = false                       // taken off the keyboard: nothing may be typed any more
    private var startedAt = 0L
    private val bird = BubbleView(context)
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

    init {
        setBackgroundColor(fill)
        isClickable = true                         // swallow touches so they never reach the keys underneath
        if (mode == Mode.TALK) buildTalk() else buildRecent()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (mode == Mode.TALK && !gone) startTalking()
    }

    override fun onDetachedFromWindow() {
        gone = true
        main.removeCallbacks(tick)
        // The keyboard went away. Mid-sentence: drop it. Already being typed in: let it finish, so it is in History.
        val s = session; session = null
        if (bird.mode != BubbleView.Mode.FINISHING) s?.cancel()
        super.onDetachedFromWindow()
    }

    // ---- talking -------------------------------------------------------------------------

    private fun buildTalk() {
        // The bird is drawn at the floating bubble's size and scaled up; its waves need the room around it.
        val stage = FrameLayout(context).apply {
            addView(bird.apply { scaleX = 1.5f; scaleY = 1.5f }, LayoutParams(px(112), px(112), Gravity.CENTER))
        }
        bird.setOnClickListener { onBirdTap() }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(stage, LinearLayout.LayoutParams(px(180), px(150)))
            addView(title)
            addView(hint, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = px(3); marginStart = px(24); marginEnd = px(24) })
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        addView(leave, LayoutParams(WRAP_CONTENT, px(36), Gravity.TOP or Gravity.START)
            .apply { topMargin = px(12); marginStart = px(12) })
        addView(timer, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END)
            .apply { topMargin = px(20); marginEnd = px(18) })
    }

    private fun startTalking() {
        Session.problem(context)?.let { showProblem(it); return }
        val s = Session(context, keep,
            onLevel = { bird.setLevel(it) },
            onResult = { done(it) },
            onError = { fail(it) },
        )
        session = s
        if (!s.start()) { session = null; if (!failed) close(); return }
        bird.mode = BubbleView.Mode.LISTENING
        title.text = "Listening"
        hint.text = "Tap the bird when you're done"
        startedAt = SystemClock.uptimeMillis()
        tick.run()
    }

    private fun onBirdTap() {
        val s = session ?: return
        if (bird.mode != BubbleView.Mode.LISTENING) return
        bird.mode = BubbleView.Mode.FINISHING
        title.text = "Typing it in"
        hint.text = ""
        main.removeCallbacks(tick)
        s.stop()
    }

    /** The session ended: type what was heard (unless the panel left the keyboard or is showing an error). */
    private fun done(text: String) {
        session = null
        main.removeCallbacks(tick)
        if (gone || failed) return
        if (text.isNotBlank()) type(text)
        close()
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
        main.removeCallbacks(tick)
        bird.mode = BubbleView.Mode.IDLE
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
        }, LayoutParams(WRAP_CONTENT, px(40), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(18) })
    }

    // ---- recent dictations ---------------------------------------------------------------

    private fun buildRecent() {
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), 0, px(12), px(12)) }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(FrameLayout(context).apply {
                addView(label("Recent dictations", 700, 16f, ink), LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL or Gravity.START)
                    .apply { marginStart = px(16) })
                addView(pill("Close") { close() }, LayoutParams(WRAP_CONTENT, px(34), Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = px(12) })
            }, LinearLayout.LayoutParams(MATCH_PARENT, px(52)))
            addView(ScrollView(context).apply { addView(list) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }, LayoutParams(MATCH_PARENT, MATCH_PARENT))

        Thread({
            val recent = History.all(context.applicationContext).take(8)
            main.post {
                if (recent.isEmpty()) list.addView(label("Nothing dictated yet. Tap the bird and talk.", 500, 15f, muted)
                    .apply { setPadding(px(4), px(8), px(4), 0) })
                for (e in recent) list.addView(label(e.text, 500, 15.5f, ink).apply {
                    gravity = Gravity.START
                    maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.2f)
                    setPadding(px(14), px(11), px(14), px(11))
                    this.background = GradientDrawable().apply { setColor(card); cornerRadius = 14 * dp }
                    Brand.pressable(this, 0.985f)
                    setOnClickListener { if (!gone) type(e.text); close() }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(8) })
            }
        }, "myna-recent").start()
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
}
