// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Date
import kotlin.math.abs
import kotlin.math.sin

/** History: every dictation by day. Tap one to open it: play the recording, copy the text, or delete it. */
class HistoryPage(private val ui: Ui) {
    private val a = ui.a
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var playingId = 0L
    private var openId = 0L
    private lateinit var list: LinearLayout
    private var tick: Runnable? = null

    fun view(): View {
        list = ui.column(20).apply { setPadding(ui.px(20), 0, ui.px(20), ui.px(20)) }
        fill()
        return ScrollView(a).apply {
            isFillViewport = true; overScrollMode = View.OVER_SCROLL_NEVER
            addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    fun stop() { tick?.let(main::removeCallbacks); player?.release(); player = null; playingId = 0 }

    private fun fill() {
        list.removeAllViews()
        list.addView(ui.pageTitle("History"))
        val entries = History.all(a)
        if (entries.isEmpty()) {
            list.addView(ui.text("Nothing yet. Every dictation you make lands here, with its recording.", 500, 17f), ui.lp(top = 8))
            return
        }
        if (entries.none { it.id == openId }) openId = entries.first().id   // the newest one starts open
        var lastDay = ""
        for (e in entries) {
            val day = when {
                DateUtils.isToday(e.id) -> "Today"
                DateUtils.isToday(e.id + 86_400_000L) -> "Yesterday"
                else -> DateFormat.format("EEE d MMM", Date(e.id)).toString()
            }
            if (day != lastDay) { list.addView(ui.text(day, 700, 14f, Color.argb(190, 41, 35, 31)), ui.lp(top = if (lastDay.isEmpty()) 0 else 8, bottom = 10)); lastDay = day }
            list.addView(item(e))
        }
    }

    private fun item(e: History.Entry): View {
        val open = e.id == openId
        val time = DateFormat.getTimeFormat(a).format(Date(e.id))
        val dur = "%d:%02d".format(e.ms / 60000, (e.ms / 1000) % 60)
        val card = ui.column().apply {
            setPadding(ui.px(16), ui.px(14), ui.px(16), ui.px(14))
            background = ui.rounded(Brand.OAT, 18f)
            layoutParams = ui.lp(bottom = 10)
            if (!open) {
                // Tap a closed one to copy it; long-press opens it (play bar, Copy, Delete).
                Brand.pressable(this, 0.985f)
                setOnClickListener { copy(e.text) }
                setOnLongClickListener { openId = e.id; stop(); fill(); true }
            }
        }
        card.addView(ui.text(e.text, 500, 16.5f).apply {
            setLineSpacing(0f, 1.25f)
            if (!open) { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
            setTextIsSelectable(open)
        })
        if (!open) {
            card.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(ui.text("$time · $dur", 500, 13.5f, Brand.MUTED), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (e.audio != null) addView(playButton(e, null), LinearLayout.LayoutParams(ui.px(34), ui.px(34)))
            }, ui.lp(top = 10))
            return card
        }
        val status = ui.text("$time · $dur", 500, 13.5f, Brand.MUTED)
        if (e.audio != null) {
            val wave = Wave(e.id)
            card.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(playButton(e, wave to status), LinearLayout.LayoutParams(ui.px(34), ui.px(34)).apply { marginEnd = ui.px(10) })
                addView(wave, LinearLayout.LayoutParams(0, ui.px(30), 1f))
            }, ui.lp(top = 12))
            wave.onSeek = { f -> ensurePlayer(e, wave, status)?.let { it.seekTo((f * it.duration).toInt()); wave.progress = f } }
        }
        card.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(status, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(ui.text(if (e.model > 0) "Myna ${e.model}" else "", 500, 13.5f, Brand.MUTED))
        }, ui.lp(top = 10))
        card.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ui.text("Copy", 700, 15f, Brand.OAT).apply {
                gravity = Gravity.CENTER; background = ui.rounded(Brand.INK, 20f); Brand.pressable(this)
                setOnClickListener { copy(e.text) }
            }, LinearLayout.LayoutParams(0, ui.px(40), 1f).apply { marginEnd = ui.px(8) })
            addView(ui.outlineButton("Delete") { stop(); History.delete(a, e.id); openId = 0; fill() },
                LinearLayout.LayoutParams(0, ui.px(40), 1f))
        }, ui.lp(top = 12))
        return card
    }

    private fun copy(text: String) {
        a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("dictation", text))
        Toast.makeText(a, "Copied", Toast.LENGTH_SHORT).show()
    }

    private fun playButton(e: History.Entry, open: Pair<Wave, TextView>?) = View(a).apply {
        val playing = playingId == e.id && player?.isPlaying == true
        background = android.graphics.drawable.LayerDrawable(arrayOf(ui.rounded(Brand.INK, 17f),
            Mark(if (playing) Mark.Kind.PAUSE else Mark.Kind.PLAY, ui.dp, Brand.OAT))).apply { setLayerInset(1, ui.px(9), ui.px(9), ui.px(9), ui.px(9)) }
        Brand.pressable(this)
        setOnClickListener {
            if (open == null) { openId = e.id; fill(); main.post { toggle(e) }; return@setOnClickListener }
            toggle(e)
        }
    }

    /** Plays or pauses [e]'s recording, opening it first if needed. */
    private fun toggle(e: History.Entry) {
        val p = player
        if (p != null && playingId == e.id) { if (p.isPlaying) p.pause() else p.start() } else ensurePlayer(e, null, null)?.start()
        fill()
        watch()
    }

    private fun ensurePlayer(e: History.Entry, wave: Wave?, status: TextView?): MediaPlayer? {
        if (playingId == e.id && player != null) return player
        stop()
        val f = e.audio ?: return null
        return runCatching {
            MediaPlayer().apply {
                setDataSource(f.path); prepare()
                setOnCompletionListener { seekTo(0); fill() }
            }
        }.onFailure { Toast.makeText(a, "Couldn't play this recording", Toast.LENGTH_SHORT).show() }
            .getOrNull()?.also { player = it; playingId = e.id }
    }

    /** Moves the open item's wave and time along while it plays. */
    private fun watch() {
        tick?.let(main::removeCallbacks)
        tick = object : Runnable {
            override fun run() {
                val p = player ?: return
                val wave = findWave() ?: return
                if (p.duration > 0) wave.progress = p.currentPosition / p.duration.toFloat()
                if (p.isPlaying) main.postDelayed(this, 50)
            }
        }.also { main.post(it) }
    }

    private fun findWave(): Wave? {
        fun walk(v: View): Wave? = when (v) {
            is Wave -> v.takeIf { it.id == playingId }
            is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { walk(v.getChildAt(it)) }
            else -> null
        }
        return walk(list)
    }

    /** A bar waveform you can tap or drag to move through the recording. Bars are a pattern seeded by the id. */
    private inner class Wave(val id: Long) : View(a) {
        var progress = if (playingId == id && player != null && player!!.duration > 0) player!!.currentPosition / player!!.duration.toFloat() else 0f
            set(v) { field = v; invalidate() }
        var onSeek: ((Float) -> Unit)? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bars = FloatArray(46) { i -> (0.25f + 0.75f * abs(sin(i * 1.7 + id % 97) * sin(i * 0.43 + id % 13))).toFloat() }

        override fun onDraw(c: Canvas) {
            val gap = 2 * ui.dp
            val w = (width - gap * (bars.size - 1)) / bars.size
            for (i in bars.indices) {
                val h = 4 * ui.dp + (height - 4 * ui.dp) * bars[i]
                val x = i * (w + gap)
                paint.color = if (i / bars.size.toFloat() < progress) Brand.INK else Color.argb(64, 41, 35, 31)
                c.drawRoundRect(x, (height - h) / 2, x + w, (height + h) / 2, w / 2, w / 2, paint)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) {
                parent.requestDisallowInterceptTouchEvent(true)
                onSeek?.invoke((e.x / width).coerceIn(0f, 1f))
            }
            return true
        }
    }
}
