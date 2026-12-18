// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.Activity
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView

/** The app's shared building blocks (rows, buttons, switches, sheets), all in Myna's look. */
class Ui(val a: Activity) {
    val dp = a.resources.displayMetrics.density
    fun px(v: Int) = (v * dp).toInt()
    fun px(v: Float) = (v * dp).toInt()

    fun lp(w: Int = MATCH_PARENT, h: Int = WRAP_CONTENT, top: Int = 0, bottom: Int = 0, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = px(top); bottomMargin = px(bottom) }

    fun text(s: String, weight: Int, sp: Float, color: Int = Brand.text) = TextView(a).apply {
        text = s; setTextColor(color); Brand.type(this, weight, sp); setLineSpacing(0f, 1.25f)
    }

    fun column(padH: Int = 0) = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(px(padH), 0, px(padH), 0) }

    fun rounded(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius * dp }

    /** The bird above a one-line title: how Setup and Home start. */
    fun header(parent: LinearLayout, title: String, birdTop: Int = 44) {
        parent.addView(View(a).apply { background = BirdDrawable(Brand.text) },
            LinearLayout.LayoutParams(px(150), px(99)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(birdTop) })
        parent.addView(text(title, 800, 36f).apply { letterSpacing = -0.025f; gravity = Gravity.CENTER; setLineSpacing(0f, 1f) },
            lp(top = 22, bottom = 26))
    }

    /** A page title on the left, with an optional round button on the right. */
    fun pageTitle(title: String, side: View? = null) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(text(title, 800, 34f).apply { letterSpacing = -0.025f; setLineSpacing(0f, 1f) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        side?.let { addView(it, LinearLayout.LayoutParams(px(40), px(40))) }
        layoutParams = lp(top = 18, bottom = 18)
    }

    fun roundButton(icon: Drawable, onClick: () -> Unit) = View(a).apply {
        background = android.graphics.drawable.LayerDrawable(arrayOf(rounded(Brand.card, 20f), icon)).apply {
            setLayerInset(1, px(9), px(9), px(9), px(9))
        }
        Brand.pressable(this); setOnClickListener { onClick() }
    }

    fun mainButton(label: String, onClick: () -> Unit) = text(label, 700, 18f, Brand.onButton).apply {
        gravity = Gravity.CENTER; minHeight = px(58); background = rounded(Brand.button, 29f)
        Brand.pressable(this); setOnClickListener { onClick() }
        layoutParams = lp()
    }

    fun outlineButton(label: String, onClick: () -> Unit) = text(label, 700, 15f).apply {
        gravity = Gravity.CENTER; setPadding(px(18), 0, px(18), 0); minHeight = px(40)
        background = GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = 20 * dp; setStroke(px(2), Brand.text) }
        Brand.pressable(this); setOnClickListener { onClick() }
    }

    fun smallText(s: String) = text(s, 500, 13.5f, Brand.text(210)).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }

    /** One of Myna's icons (Icons: two-tone, tiles for the vault kinds) in the app's look. Never tinted. */
    fun icon(res: Int): Drawable = Icons.get(a, res)

    fun iconView(res: Int, size: Int = 24) = View(a).apply {
        background = icon(res); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
    }

    /** An underlined text action, at least 44dp tall. */
    fun link(s: String, onClick: () -> Unit) = text(s, 700, 15f).apply {
        paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
        gravity = Gravity.CENTER; minHeight = px(44); setPadding(px(8), 0, px(8), 0)
        setOnClickListener { onClick() }
    }

    /** A small label over a field or a group ("Passphrase", "Category"). */
    fun label(s: String) = text(s, 650, 13f, Brand.muted).apply { setPadding(px(4), 0, 0, 0) }

    /** A filter or choice chip, 44dp tall: picked ones in text colour on the card colour's opposite. */
    fun chip(label: String, count: Int? = null, on: Boolean, onClick: () -> Unit) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(px(16), 0, px(16), 0); minimumHeight = px(44)
        background = rounded(if (on) Brand.text else Brand.card, 22f)
        val fg = if (on) Brand.ground else Brand.text
        addView(text(label, 650, 15f, fg))
        count?.let { addView(text(it.toString(), 500, 15f, if (on) fg else Brand.muted).apply { fontFeatureSettings = "tnum" },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(6) }) }
        isSelected = on
        contentDescription = if (count != null) "$label, $count" else label
        Brand.pressable(this); setOnClickListener { onClick() }
    }

    /** A text field in the app's look (no autofill: the vault's forms keep their contents to themselves). */
    fun field(hint: String) = android.widget.EditText(a).apply {
        this.hint = hint
        setHintTextColor(Brand.muted); setTextColor(Brand.text)
        Brand.type(this, 550, 16.5f)
        background = rounded(Brand.card, 18f)
        setPadding(px(16), px(14), px(16), px(14)); minHeight = px(56)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        maxLines = 1; isSingleLine = true
        layoutParams = lp(bottom = 12)
    }

    /**
     * For what the vault holds (names, notes, details): no suggestions, and nothing learned by any keyboard
     * (IME_FLAG_NO_PERSONALIZED_LEARNING), Myna's own included (REVIEW-4 minor 16). Call after the input type is set.
     */
    fun <T : android.widget.EditText> quiet(f: T): T = f.apply {
        inputType = inputType or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    /**
     * A Vault name or label field (a document's name, a password's name, a detail's label): one line that starts with a
     * capital like a sentence ("Driving licence", "DL number"), [quiet] like every Vault field. Every such field asks
     * the same, so the keyboard behaves the same in all of them. Details' values and passwords stay plain.
     */
    fun <T : android.widget.EditText> quietName(f: T): T = quiet(f.apply {
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    })

    /**
     * A bottom sheet (rounded top, the handle, [build] fills it). [secure]: FLAG_SECURE on its window (a dialog is a
     * window of its own: the Vault's sheets need it too).
     */
    fun sheet(secure: Boolean = false, build: (LinearLayout, Dialog) -> Unit): Dialog {
        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body = column(20).apply {
            setPadding(px(20), px(14), px(20), px(24))
            background = GradientDrawable().apply {
                setColor(Brand.ground.let { if (Brand.dark) Brand.card else Brand.OAT })
                cornerRadii = floatArrayOf(28 * dp, 28 * dp, 28 * dp, 28 * dp, 0f, 0f, 0f, 0f)
            }
            addView(View(a).apply { background = rounded(Brand.text(64), 3f) },
                LinearLayout.LayoutParams(px(40), px(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(16) })
        }
        build(body, d)
        d.setContentView(android.widget.ScrollView(a).apply { addView(body); isVerticalScrollBarEnabled = false })
        d.window?.apply {
            if (secure) addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(MATCH_PARENT, WRAP_CONTENT); setGravity(Gravity.BOTTOM)
            setDimAmount(0.45f)
        }
        d.show()
        return d
    }

    /** A card of settings rows with hairlines between them. */
    fun group(vararg rows: View) = column().apply {
        background = rounded(Brand.card, 18f)
        rows.forEachIndexed { i, r ->
            if (i > 0) addView(View(a).apply { setBackgroundColor(Brand.text(23)) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))
            addView(r)
        }
        layoutParams = lp(bottom = 12)
    }

    /** One settings row: a label (and a small line under it), and something on the right. */
    fun setting(label: String, sub: String? = null, right: View? = null, onClick: (() -> Unit)? = null) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(58)
        setPadding(px(16), px(8), px(16), px(8))
        addView(column().apply {
            addView(text(label, 650, 16.5f).apply { setLineSpacing(0f, 1.15f) })
            sub?.let { addView(text(it, 500, 13f, Brand.muted), lp(top = 3)) }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(10) })
        right?.let { addView(it) }
        onClick?.let { c -> Brand.pressable(this, 0.985f); setOnClickListener { c() } }
    }

    /** An on/off switch in the app's colours. */
    fun switch(on: Boolean, onChange: (Boolean) -> Unit): View = object : View(a) {
        var value = on
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        init {
            isClickable = true; contentDescription = "switch"
            setOnClickListener { value = !value; invalidate(); onChange(value) }
            // 28dp drawn, 44dp to touch (the 40dp target rule; the track sits in the middle)
            layoutParams = LinearLayout.LayoutParams(px(48), px(44))
        }
        override fun onDraw(c: Canvas) {
            val h = 28 * dp
            val top = (height - h) / 2f
            val r = h / 2f
            paint.color = if (value) Brand.solid else Brand.text(52)
            c.drawRoundRect(0f, top, width.toFloat(), top + h, r, r, paint)
            // on: a melon knob; off: a card-coloured knob by day, a quiet oat one by night (a dark knob would vanish)
            paint.color = if (value) Brand.MELON else if (Brand.dark) Brand.text(150) else Brand.card
            c.drawCircle(if (value) width - r else r, top + r, r - 3 * dp, paint)
        }
    }

    /** A row of choices with one picked, like 7 days / 30 days / Always. */
    fun segments(options: List<String>, picked: Int, onPick: (Int) -> Unit): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(px(3), px(3), px(3), px(3))
        background = rounded(Brand.text(20), 14f)
        fun draw(sel: Int) {
            removeAllViews()
            options.forEachIndexed { i, o ->
                addView(text(o, 650, 13f, if (i == sel) Brand.onSolid else Brand.text).apply {
                    setPadding(px(8), px(7), px(8), px(7))
                    background = if (i == sel) rounded(Brand.solid, 11f) else null
                    setOnClickListener { draw(i); onPick(i) }
                })
            }
        }
        draw(picked)
    }

    /** The "help make Myna better" choice: a checkbox, what it means, and a link to what's shared. */
    fun donateBox(): View {
        val prefs = Prefs(a)
        val box = View(a)
        fun paintBox(on: Boolean) {
            box.background = if (on) android.graphics.drawable.LayerDrawable(arrayOf(rounded(Brand.solid, 8f), Mark(Mark.Kind.CHECK, dp)))
            else GradientDrawable().apply { cornerRadius = 8 * dp; setStroke(px(2.5f), Brand.text) }
        }
        paintBox(prefs.donate)
        return LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(px(16), px(16), px(16), px(16))
            background = rounded(Brand.card, 18f)
            addView(box, LinearLayout.LayoutParams(px(26), px(26)).apply { marginEnd = px(14); topMargin = px(1) })
            addView(column().apply {
                addView(text("Help make Myna better", 700, 17f))
                addView(text("Share your recordings and your fixes to train the next model. Optional, off by default.", 500, 14f,
                    Brand.text(200)), lp(top = 5))
                addView(text("What's shared", 700, 14f).apply {
                    paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
                    setPadding(0, px(8), 0, px(2)); setOnClickListener { whatsShared() }
                })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            setOnClickListener { prefs.donate = !prefs.donate; paintBox(prefs.donate) }
            layoutParams = lp(top = 2, bottom = 12)
        }
    }

    /** The sheet that lists exactly what is and isn't shared. */
    fun whatsShared() {
        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body = column(22).apply {
            setPadding(px(22), px(14), px(22), px(26))
            background = GradientDrawable().apply {
                setColor(Brand.card); cornerRadii = floatArrayOf(28 * dp, 28 * dp, 28 * dp, 28 * dp, 0f, 0f, 0f, 0f)
            }
            addView(View(a).apply { background = rounded(Brand.text(64), 3f) },
                LinearLayout.LayoutParams(px(40), px(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(18) })
            addView(text("What gets shared", 800, 26f).apply { setLineSpacing(0f, 1.05f) }, lp(bottom = 12))
            fun line(yes: Boolean, s: String) = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(11), 0, px(11))
                addView(View(a).apply {
                    background = android.graphics.drawable.LayerDrawable(arrayOf(
                        rounded(if (yes) Brand.MELON else Brand.text(26), 14f),
                        Mark(if (yes) Mark.Kind.CHECK_INK else Mark.Kind.CROSS, dp)))
                }, LinearLayout.LayoutParams(px(28), px(28)).apply { marginEnd = px(12) })
                addView(text(s, 500, 15.5f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            addView(line(true, "The audio of each dictation"))
            addView(line(true, "The text Myna wrote, and your fixes to it"))
            addView(line(true, "Your custom words list"))
            addView(line(false, "Your name, number, contacts or which app you typed in"))
            addView(line(false, "Anything you dictate while sharing is off"))
            addView(text("Shared only on Wi-Fi, to a private store used just to train Myna. Turn it off any time in Settings, " +
                "and delete everything you shared from there.", 500, 15.5f), lp(top = 8, bottom = 8))
            // GIF search (keyboard: MynaGif, off by default) is the one thing that goes online for typing
            addView(text("GIFs and memes in the keyboard are off unless you turn them on. Then only short search words go " +
                "to the GIF service (KLIPY): what you type in the Meme Finder's own search box, or mood and topic words Myna " +
                "picks from its own fixed list. What you type in your messages never does. The Vault, its backup file and " +
                "the mood reading stay on your phone; Myna never sends them anywhere.", 500, 15.5f), lp(bottom = 8))
            addView(text("Read the privacy page", 700, 15.5f).apply {
                paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG; setPadding(0, px(4), 0, px(14))
                setOnClickListener { a.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://getmyna.pages.dev/privacy"))) }
            })
            addView(mainButton("Got it") { d.dismiss() })
        }
        d.setContentView(body)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(MATCH_PARENT, WRAP_CONTENT); setGravity(Gravity.BOTTOM)
            setDimAmount(0.45f)
        }
        d.show()
    }
}

/** Small marks drawn in code: tick in a disc, chevron, check, cross, play, pause, gear, plus, tab icons. */
class Mark(private val kind: Kind, private val dp: Float, private val color: Int = Brand.text) : Drawable() {
    enum class Kind { TICK, CHEVRON, CHECK, CHECK_INK, CROSS, PLAY, PAUSE, GEAR, PLUS, HOME, CLOCK, WORDS, BACK, VAULT }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun draw(c: Canvas) {
        val cx = bounds.exactCenterX(); val cy = bounds.exactCenterY()
        val u = minOf(bounds.width(), bounds.height()) / 24f        // icons are drawn on a 24-unit grid
        paint.style = Paint.Style.STROKE; paint.strokeCap = Paint.Cap.ROUND; paint.strokeJoin = Paint.Join.ROUND
        paint.color = color; paint.strokeWidth = 2 * u
        path.reset()
        fun p(x: Float, y: Float, move: Boolean = false) { val px = cx + (x - 12) * u; val py = cy + (y - 12) * u; if (move) path.moveTo(px, py) else path.lineTo(px, py) }
        when (kind) {
            Kind.TICK -> {
                paint.style = Paint.Style.FILL; c.drawCircle(cx, cy, 13 * dp, paint)
                paint.style = Paint.Style.STROKE; paint.color = Brand.onSolid; paint.strokeWidth = 2.4f * dp
                path.moveTo(cx - 5 * dp, cy + 0.5f * dp); path.lineTo(cx - 1.5f * dp, cy + 4 * dp); path.lineTo(cx + 5.5f * dp, cy - 4 * dp)
            }
            Kind.CHEVRON -> { paint.strokeWidth = 2.6f * dp
                path.moveTo(cx - 1 * dp, cy - 6 * dp); path.lineTo(cx + 5 * dp, cy); path.lineTo(cx - 1 * dp, cy + 6 * dp) }
            Kind.BACK -> { p(15f, 5f, true); p(8f, 12f); p(15f, 19f) }
            Kind.CHECK, Kind.CHECK_INK -> { paint.color = if (kind == Kind.CHECK) Brand.onSolid else Brand.INK; paint.strokeWidth = 2.4f * u
                p(6.5f, 12.5f, true); p(10.5f, 16.5f); p(17.5f, 8f) }
            Kind.CROSS -> { paint.strokeWidth = 2.4f * u; p(8f, 8f, true); p(16f, 16f); p(16f, 8f, true); p(8f, 16f) }
            Kind.PLUS -> { paint.strokeWidth = 2.4f * u; p(12f, 5f, true); p(12f, 19f); p(5f, 12f, true); p(19f, 12f) }
            Kind.PLAY -> { paint.style = Paint.Style.FILL; p(8.5f, 6f, true); p(18.5f, 12f); p(8.5f, 18f); path.close() }
            Kind.PAUSE -> { paint.style = Paint.Style.FILL
                c.drawRoundRect(cx - 5 * u, cy - 6 * u, cx - 1.5f * u, cy + 6 * u, u, u, paint)
                c.drawRoundRect(cx + 1.5f * u, cy - 6 * u, cx + 5 * u, cy + 6 * u, u, u, paint) }
            Kind.GEAR -> {                               // settings, drawn as three sliders
                for ((y, knob) in listOf(6f to 15f, 12f to 8f, 18f to 13f)) {
                    p(4f, y, true); p(20f, y)
                    c.drawCircle(cx + (knob - 12) * u, cy + (y - 12) * u, 2.4f * u, paint.apply { style = Paint.Style.FILL })
                    paint.style = Paint.Style.STROKE
                }
            }
            Kind.HOME -> { p(4f, 11f, true); p(12f, 4f); p(20f, 11f); p(20f, 20f); p(15f, 20f); p(15f, 14f); p(9f, 14f); p(9f, 20f); p(4f, 20f); path.close() }
            Kind.CLOCK -> { c.drawCircle(cx, cy, 8.5f * u, paint); p(12f, 7.5f, true); p(12f, 12f); p(15f, 14f) }
            Kind.VAULT -> { p(6f, 3.5f, true); p(14f, 3.5f); p(19f, 8.5f); p(19f, 20.5f); p(6f, 20.5f); path.close()
                p(14f, 3.5f, true); p(14f, 8.5f); p(19f, 8.5f); p(9.5f, 13f, true); p(15.5f, 13f); p(9.5f, 16.5f, true); p(13.5f, 16.5f) }
            Kind.WORDS -> { p(5f, 18f, true); p(10f, 6f); p(15f, 18f); p(7f, 14f, true); p(13f, 14f); p(16.5f, 18f, true); p(20f, 18f) }
        }
        c.drawPath(path, paint)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
