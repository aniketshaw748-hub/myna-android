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

    fun text(s: String, weight: Int, sp: Float, color: Int = Brand.INK) = TextView(a).apply {
        text = s; setTextColor(color); Brand.type(this, weight, sp); setLineSpacing(0f, 1.25f)
    }

    fun column(padH: Int = 0) = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(px(padH), 0, px(padH), 0) }

    fun rounded(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius * dp }

    /** The bird above a one-line title: how Setup and Home start. */
    fun header(parent: LinearLayout, title: String, birdTop: Int = 44) {
        parent.addView(View(a).apply { background = BirdDrawable(Brand.INK) },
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
        background = android.graphics.drawable.LayerDrawable(arrayOf(rounded(Brand.OAT, 20f), icon)).apply {
            setLayerInset(1, px(9), px(9), px(9), px(9))
        }
        Brand.pressable(this); setOnClickListener { onClick() }
    }

    fun mainButton(label: String, onClick: () -> Unit) = text(label, 700, 18f, Brand.OAT).apply {
        gravity = Gravity.CENTER; minHeight = px(58); background = rounded(Brand.INK, 29f)
        Brand.pressable(this); setOnClickListener { onClick() }
        layoutParams = lp()
    }

    fun outlineButton(label: String, onClick: () -> Unit) = text(label, 700, 15f).apply {
        gravity = Gravity.CENTER; setPadding(px(18), 0, px(18), 0); minHeight = px(40)
        background = GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = 20 * dp; setStroke(px(2), Brand.INK) }
        Brand.pressable(this); setOnClickListener { onClick() }
    }

    fun smallText(s: String) = text(s, 500, 13.5f, Color.argb(210, 41, 35, 31)).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }

    /** An oat group of settings rows with hairlines between them. */
    fun group(vararg rows: View) = column().apply {
        background = rounded(Brand.OAT, 18f)
        rows.forEachIndexed { i, r ->
            if (i > 0) addView(View(a).apply { setBackgroundColor(Color.argb(23, 41, 35, 31)) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))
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
            sub?.let { addView(text(it, 500, 13f, Brand.MUTED), lp(top = 3)) }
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
            layoutParams = LinearLayout.LayoutParams(px(48), px(28))
        }
        override fun onDraw(c: Canvas) {
            val r = height / 2f
            paint.color = if (value) Brand.INK else Color.argb(52, 41, 35, 31)
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            paint.color = if (value) Brand.MELON else Brand.OAT
            c.drawCircle(if (value) width - r else r, r, r - 3 * dp, paint)
        }
    }

    /** A row of choices with one picked, like 7 days / 30 days / Always. */
    fun segments(options: List<String>, picked: Int, onPick: (Int) -> Unit): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(px(3), px(3), px(3), px(3))
        background = rounded(Color.argb(20, 41, 35, 31), 14f)
        fun draw(sel: Int) {
            removeAllViews()
            options.forEachIndexed { i, o ->
                addView(text(o, 650, 13f, if (i == sel) Brand.OAT else Brand.INK).apply {
                    setPadding(px(8), px(7), px(8), px(7))
                    background = if (i == sel) rounded(Brand.INK, 11f) else null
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
            box.background = if (on) android.graphics.drawable.LayerDrawable(arrayOf(rounded(Brand.INK, 8f), Mark(Mark.Kind.CHECK, dp)))
            else GradientDrawable().apply { cornerRadius = 8 * dp; setStroke(px(2.5f), Brand.INK) }
        }
        paintBox(prefs.donate)
        return LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(px(16), px(16), px(16), px(16))
            background = rounded(Brand.OAT, 18f)
            addView(box, LinearLayout.LayoutParams(px(26), px(26)).apply { marginEnd = px(14); topMargin = px(1) })
            addView(column().apply {
                addView(text("Help make Myna better", 700, 17f))
                addView(text("Share your recordings and your fixes to train the next model. Optional, off by default.", 500, 14f,
                    Color.argb(200, 41, 35, 31)), lp(top = 5))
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
                setColor(Brand.OAT); cornerRadii = floatArrayOf(28 * dp, 28 * dp, 28 * dp, 28 * dp, 0f, 0f, 0f, 0f)
            }
            addView(View(a).apply { background = rounded(Color.argb(64, 41, 35, 31), 3f) },
                LinearLayout.LayoutParams(px(40), px(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(18) })
            addView(text("What gets shared", 800, 26f).apply { setLineSpacing(0f, 1.05f) }, lp(bottom = 12))
            fun line(yes: Boolean, s: String) = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(11), 0, px(11))
                addView(View(a).apply {
                    background = android.graphics.drawable.LayerDrawable(arrayOf(
                        rounded(if (yes) Brand.MELON else Color.argb(26, 41, 35, 31), 14f),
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
class Mark(private val kind: Kind, private val dp: Float, private val color: Int = Brand.INK) : Drawable() {
    enum class Kind { TICK, CHEVRON, CHECK, CHECK_INK, CROSS, PLAY, PAUSE, GEAR, PLUS, HOME, CLOCK, WORDS, BACK }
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
                paint.style = Paint.Style.STROKE; paint.color = Brand.OAT; paint.strokeWidth = 2.4f * dp
                path.moveTo(cx - 5 * dp, cy + 0.5f * dp); path.lineTo(cx - 1.5f * dp, cy + 4 * dp); path.lineTo(cx + 5.5f * dp, cy - 4 * dp)
            }
            Kind.CHEVRON -> { paint.strokeWidth = 2.6f * dp
                path.moveTo(cx - 1 * dp, cy - 6 * dp); path.lineTo(cx + 5 * dp, cy); path.lineTo(cx - 1 * dp, cy + 6 * dp) }
            Kind.BACK -> { p(15f, 5f, true); p(8f, 12f); p(15f, 19f) }
            Kind.CHECK, Kind.CHECK_INK -> { paint.color = if (kind == Kind.CHECK) Brand.OAT else Brand.INK; paint.strokeWidth = 2.4f * u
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
            Kind.WORDS -> { p(5f, 18f, true); p(10f, 6f); p(15f, 18f); p(7f, 14f, true); p(13f, 14f); p(16.5f, 18f, true); p(20f, 18f) }
        }
        c.drawPath(path, paint)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
