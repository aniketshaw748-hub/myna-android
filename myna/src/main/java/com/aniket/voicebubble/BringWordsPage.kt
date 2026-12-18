// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.graphics.Paint
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Settings > Bring your words: the onboarding's one-tap words step, as a page. On open the phone's own dictionary
 * comes over by itself; then one big button opens the keyboard used before Myna, whose Export hands the words to Myna
 * through the share sheet ([onFile]). A quieter line offers a WhatsApp chat ([ChatWords]), and a small link any file.
 * The page keeps its own state across [MainActivity]'s rebuilds and redraws itself in place.
 */
class BringWordsPage(private val ui: Ui, private val host: Host) {
    interface Host {
        fun back()
        /** The file picker; its result comes back to [onFile]. [anyFile] false: the zip a keyboard export saves. */
        fun pickFile(anyFile: Boolean)
    }

    private sealed class State {
        object Waiting : State()                    // nothing exported yet
        object Returned : State()                   // back from the old keyboard with nothing shared: pick the file
        object Reading : State()
        class Error(val line: String) : State()
        class Moved(val heading: String) : State()
    }

    private val a = ui.a
    private val old = OldKeyboard.find(a)
    private val import = WordsImport(a)
    private var state: State = State.Waiting
    private var awaiting = false                    // the old keyboard was opened from here
    private var latest: List<String> = emptyList()  // what the last file brought, shown first in the picture

    val view = FrameLayout(a)

    init {
        build()
        // the phone's own dictionary, quietly; it shows only when there is no keyboard export to wait for
        import.fromPhone { r ->
            if (r != null && r.error == null && import.found.isNotEmpty() && old?.line == null && state == State.Waiting)
                state = State.Moved(moved(import.found.size))
            build()
        }
    }

    /** Back in Myna after another app: from the old keyboard with nothing shared, offer its file. */
    fun resumed() {
        if (awaiting && state == State.Waiting) { state = State.Returned; build() }
        awaiting = false
    }

    /** A file shared to Myna or picked here: a keyboard export, a WhatsApp chat or any word list. */
    fun onFile(uri: Uri) {
        awaiting = false
        state = State.Reading; build()
        import.fromFile(uri) { r ->
            latest = r.words + r.shortcuts.values
            val n = r.words.size + r.shortcuts.size
            state = when {
                r.error != null -> State.Error(r.error)
                r.source == VocabularyImport.CHAT ->
                    State.Moved(if (r.added == 0) "Myna already knew your words" else "${r.added} of your words moved in")
                r.added == 0 -> State.Moved("Myna already knew all $n")
                else -> State.Moved(moved(r.added))
            }
            build()
        }
    }

    private fun moved(n: Int) = "$n ${if (n == 1) "word" else "words"} moved in"

    private fun build() {
        view.removeAllViews()
        val s = state
        val column = ui.column(20).apply { setPadding(ui.px(20), 0, ui.px(20), ui.px(26)) }
        column.addView(ui.pageTitle("Bring your words", ui.roundButton(ui.icon(R.drawable.ic_myna_back)) { host.back() }))

        // the picture: hollow sample chips while waiting, the words themselves once they moved in
        val chips = if (s !is State.Moved) WordsImport.SAMPLE
            else (latest + import.found).distinct().filter { it.length <= 14 }.take(11).ifEmpty { WordsImport.SAMPLE }
        column.addView(FrameLayout(a).apply {
            addView(WordsArt(a, chips, filled = s is State.Moved), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }, ui.lp(top = 6, bottom = 26))

        if (s is State.Moved) column.addView(ui.text(s.heading, 800, 30f).apply {
            letterSpacing = -0.025f; gravity = Gravity.CENTER; setLineSpacing(0f, 1.04f)
        }, ui.lp(bottom = 10))

        val line = when (s) {
            is State.Error -> s.line
            State.Returned -> "Didn't come over? Pick the file ${old?.name ?: "it"} saved."
            is State.Moved -> null
            else -> when {
                old == null -> "No other keyboard to bring words from."
                old.line == null -> "${old.name} can't hand its words over."
                else -> old.line
            }
        }
        line?.let { column.addView(centred(it, 500, 17f, Art.muted), ui.lp(bottom = 22)) }

        val main: Pair<String, () -> Unit>? = when (s) {
            State.Reading -> "Reading…" to {}
            State.Returned, is State.Error -> "Pick the file" to { host.pickFile(false) }
            is State.Moved -> "Done" to { host.back() }
            State.Waiting -> old?.takeIf { it.line != null }?.let { k -> "Open ${k.name}" to { openOld(k) } }
        }
        main?.let { (label, go) -> column.addView(ui.mainButton(label) { go() }, ui.lp(h = ui.px(60), bottom = 26)) }

        column.addView(centred("Or share a WhatsApp chat to Myna", 700, 16f, Brand.text), ui.lp(top = 4))
        column.addView(centred("In a chat: ⋮ > More > Export chat > Without media", 500, 14f, Art.muted), ui.lp(top = 4))

        column.addView(ui.text("From a file", 600, 14.5f, Brand.text(205)).apply {
            paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG; gravity = Gravity.CENTER
            setPadding(ui.px(20), 0, ui.px(20), 0); minHeight = ui.px(44)
            setOnClickListener { host.pickFile(true) }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = ui.px(22) })

        view.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun centred(s: String, weight: Int, sp: Float, color: Int) = ui.text(s, weight, sp, color).apply {
        gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f)
    }

    private fun openOld(k: OldKeyboard) {
        awaiting = true
        if (!k.open(a)) { awaiting = false; state = State.Returned; build() }
    }
}
