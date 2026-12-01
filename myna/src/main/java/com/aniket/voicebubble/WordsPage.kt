// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout

/** Your words: add names and jargon Myna should spell your way, and see what it fixed this week. */
class WordsPage(private val ui: Ui) {
    private val a = ui.a
    private lateinit var fixes: LinearLayout

    fun view(): View {
        val col = ui.column(20).apply { setPadding(ui.px(20), 0, ui.px(20), ui.px(20)) }
        col.addView(ui.pageTitle("Your words"))
        ChipEditor(ui, "Add a word or name", { Words.list(a) }, { Words.add(a, it) }, { Words.remove(a, it) }) { refresh(); Vocabulary.syncAsync(a) }.addTo(col)
        fixes = ui.column()
        col.addView(fixes, ui.lp(top = 14))
        refresh()
        return col
    }

    private fun refresh() {
        fixes.removeAllViews()
        val recent = Words.recentFixes(a).take(5)
        when {
            Words.list(a).isEmpty() -> fixes.addView(ui.text("Add the names and words Myna gets wrong, like your friends, brands or the tools you use. " +
                "From then on, anything that sounds close is typed your way.", 500, 15f, Color.argb(205, 41, 35, 31)))
            recent.isNotEmpty() -> fixes.addView(ui.column().apply {
                setPadding(ui.px(16), ui.px(14), ui.px(16), ui.px(14)); background = ui.rounded(Brand.OAT, 18f)
                addView(ui.text("Fixed this week", 700, 15f))
                for ((from, to, n) in recent) addView(ui.text("$from → $to · ${if (n == 1) "once" else "$n times"}", 500, 15f), ui.lp(top = 4))
            })
        }
    }
}

/**
 * An "add" box and, under it, the items as chips with a small cross to remove each. Used for Your
 * words and for the words shown while Myna works. [changed] runs after every add or remove.
 */
class ChipEditor(private val ui: Ui, private val hint: String, private val items: () -> List<String>,
                 private val add: (String) -> Unit, private val remove: (String) -> Unit, private val changed: () -> Unit = {}) {
    private val a = ui.a
    private val chips = FlowLayout(a, ui.px(8))

    fun addTo(col: LinearLayout) {
        val input = EditText(a).apply {
            hint = this@ChipEditor.hint; setHintTextColor(Brand.MUTED); setTextColor(Brand.INK)
            Brand.type(this, 500, 16.5f); isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            background = ui.rounded(Brand.OAT, 26f); setPadding(ui.px(18), 0, ui.px(18), 0)
        }
        val submit = {
            val w = input.text.toString()
            if (w.isNotBlank()) { add(w); input.setText(""); refresh(); changed() }
        }
        input.setOnEditorActionListener { _, id, ev -> if (id == EditorInfo.IME_ACTION_DONE || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { submit(); true } else false }
        col.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(input, LinearLayout.LayoutParams(0, ui.px(52), 1f).apply { marginEnd = ui.px(8) })
            addView(View(a).apply {
                background = android.graphics.drawable.LayerDrawable(arrayOf(ui.rounded(Brand.INK, 26f), Mark(Mark.Kind.PLUS, ui.dp, Brand.OAT)))
                    .apply { setLayerInset(1, ui.px(15), ui.px(15), ui.px(15), ui.px(15)) }
                contentDescription = "Add"
                Brand.pressable(this); setOnClickListener { submit() }
            }, LinearLayout.LayoutParams(ui.px(52), ui.px(52)))
        }, ui.lp(bottom = 14))
        col.addView(chips, ui.lp())
        refresh()
    }

    fun refresh() {
        chips.removeAllViews()
        for (w in items()) {
            chips.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.px(16), 0, ui.px(8), 0); minimumHeight = ui.px(40)
                background = ui.rounded(Brand.OAT, 20f)
                addView(ui.text(w, 650, 16f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = ui.px(10) })
                addView(View(a).apply {
                    background = android.graphics.drawable.LayerDrawable(arrayOf(ui.rounded(Color.argb(26, 41, 35, 31), 12f), Mark(Mark.Kind.CROSS, ui.dp)))
                        .apply { setLayerInset(1, ui.px(5), ui.px(5), ui.px(5), ui.px(5)) }
                    contentDescription = "Remove $w"
                    setOnClickListener { remove(w); refresh(); changed() }
                }, LinearLayout.LayoutParams(ui.px(24), ui.px(24)))
            })
        }
    }
}

/** Lays children out in rows, wrapping to the next row when one is full (for the word chips). */
class FlowLayout(c: android.content.Context, private val gap: Int) : android.view.ViewGroup(c) {
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val maxW = MeasureSpec.getSize(wSpec)
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val ch = getChildAt(i)
            ch.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + ch.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            x += ch.measuredWidth + gap; rowH = maxOf(rowH, ch.measuredHeight)
        }
        setMeasuredDimension(maxW, y + rowH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val ch = getChildAt(i)
            if (x > 0 && x + ch.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            ch.layout(x, y, x + ch.measuredWidth, y + ch.measuredHeight)
            x += ch.measuredWidth + gap; rowH = maxOf(rowH, ch.measuredHeight)
        }
    }
}
