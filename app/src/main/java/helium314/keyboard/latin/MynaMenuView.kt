// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.aniket.voicebubble.Brand
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.clipboard.ClipboardPager
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/** The menu's colours, taken from the keyboard theme so the menu follows day and night. Melon is only ever "on". */
class MynaLook(val fill: Int, val ink: Int, key: Int) {
    val tile = visibleOn(fill, key, ink)            // a pill
    val faint = ColorUtils.setAlphaComponent(ink, 0x4C) // page dots

    companion object {
        fun fromTheme(): MynaLook {
            val colors = Settings.getValues().mColors
            return MynaLook(colors.get(ColorType.MAIN_BACKGROUND), colors.get(ColorType.KEY_TEXT), colors.get(ColorType.KEY_BACKGROUND))
        }

        /** [color], unless it is (nearly) the same as the background, as in themes without key borders: then a soft step towards [ink]. */
        private fun visibleOn(fill: Int, color: Int, ink: Int): Int =
            if (abs(Color.luminance(color) - Color.luminance(fill)) > 0.02f) color
            else ColorUtils.blendARGB(fill, ink, 0.09f)
    }
}

/** One pill of the menu: icon, word, and at the right a short word ("On", "Off") or nothing. */
class MynaPill(
    val label: String,
    val description: String,
    val icon: (color: Int) -> Drawable?,
    val on: Boolean = false,                // a switch that is on: the pill turns melon
    val trailing: String? = null,           // "On", "Off"
    val action: () -> Unit,
)

/** The menu's pills, in two columns, swiped sideways only when they don't fit on one page (dots show where you are). */
class MynaPillPage(
    val pills: List<MynaPill>,
    val startPage: Int = 0,
    val onPageChanged: (Int) -> Unit = {},
)

/**
 * What covers the keys when the menu key is tapped, Gboard style: pages of rounded pills.
 * It knows nothing about the keyboard: [MynaMenu] builds the page and says what everything does.
 */
@SuppressLint("ViewConstructor")
class MynaMenuView private constructor(context: Context, private val look: MynaLook) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density

    init {
        setBackgroundColor(look.fill)
        isClickable = true                          // swallow touches so they never reach the keys underneath
    }

    companion object {
        /** [height] is the panel's height (the keys'), so the page knows how many rows of pills fit before it is laid out. */
        fun pills(context: Context, look: MynaLook, page: MynaPillPage, height: Int) = MynaMenuView(context, look).apply { addPills(page, height) }
    }

    private fun addPills(page: MynaPillPage, height: Int) {
        val side = (12 * dp).toInt()
        val gap = (8 * dp).toInt()
        val padTop = (8 * dp).toInt()
        val padBottom = (8 * dp).toInt()            // one page: just a margin under the pills
        val dotsBar = (28 * dp).toInt()             // more pages: the dots under them
        fun availFor(bottom: Int) = (height - padTop - bottom).coerceAtLeast((40 * dp).toInt())
        fun rowsFor(avail: Int, pill: Int) = ((avail + gap) / (pill + gap)).coerceAtLeast(1)
        fun pagesFor(avail: Int, pill: Int) = ceil(page.pills.size / (rowsFor(avail, pill) * 2f)).toInt().coerceAtLeast(1)

        // 56dp pills like Gboard, a little lower (down to 44dp) when that saves a page; all on one page (no dots)
        // whenever the keys are tall enough for that
        val heights = listOf(56, 52, 48, 44).map { (it * dp).toInt() }
        val onePage = availFor(padBottom)
        val single = heights.firstOrNull { pagesFor(onePage, it) == 1 }
        val avail = if (single != null) onePage else availFor(dotsBar)
        val pageCount = if (single != null) 1 else heights.minOf { pagesFor(avail, it) }
        var pillHeight = single ?: heights.first { pagesFor(avail, it) == pageCount }
        val rows = rowsFor(avail, pillHeight)
        pillHeight = min(pillHeight, avail)
        val perPage = rows * 2

        val pager = ClipboardPager(context)
        for (p in 0 until pageCount) {
            val grid = PillGrid(context, rows, pillHeight, side, gap)
            for (pill in page.pills.drop(p * perPage).take(perPage)) grid.addView(pillView(pill))
            pager.addView(grid)
        }
        pager.pageCount = pageCount
        addView(pager, LayoutParams(LayoutParams.MATCH_PARENT, avail).apply { topMargin = padTop })

        if (pageCount > 1) {
            val dots = Dots(context, pageCount, look)
            addView(dots, LayoutParams(LayoutParams.WRAP_CONTENT, dotsBar, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            pager.onScrolled = { dots.current = it.roundToInt() }
            pager.onPageChanged = { dots.current = it; page.onPageChanged(it) }
        }
        pager.setCurrent(page.startPage.coerceIn(0, pageCount - 1), animate = false)
    }

    private fun pillView(pill: MynaPill): View {
        val bg = if (pill.on) Brand.MELON else look.tile
        val fg = if (pill.on) Brand.INK else look.ink
        val view = PillView(context, pill.label, pill.icon(fg), bg, fg, pill.trailing)
        view.contentDescription = pill.description
        Brand.pressable(view)
        view.setOnClickListener { feedback(view, HapticEvent.KEY_PRESS); pill.action() }
        return view
    }

    private fun feedback(view: View, event: HapticEvent) =
        AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, event)

    // ---- the pieces ----------------------------------------------------------------------

    /** Two columns of pills, each [pillHeight] tall, from the top down; 8dp gaps, 12dp sides. */
    private class PillGrid(context: Context, private val rows: Int, private val pillHeight: Int,
                           private val side: Int, private val gap: Int) : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val colWidth = ((w - 2 * side - gap) / 2).coerceAtLeast(0)
            for (i in 0 until childCount) getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(colWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(pillHeight, MeasureSpec.EXACTLY))
            setMeasuredDimension(w, MeasureSpec.getSize(heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0 until min(childCount, rows * 2)) {
                val child = getChildAt(i)
                val x = side + (i % 2) * (child.measuredWidth + gap)
                val y = (i / 2) * (pillHeight + gap)
                child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            }
        }
    }

    /** A fully rounded pill: icon at the left, the word, and a short word at the right. */
    private class PillView(context: Context, label: String, iconDrawable: Drawable?, private val bg: Int, fg: Int,
                           trailingText: String?) : ViewGroup(context) {
        private val dp = resources.displayMetrics.density
        private val icon = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setImageDrawable(iconDrawable) }
        private val text = TextView(context).apply {
            text = label
            setTextColor(fg)
            Brand.type(this, 600, 14f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            // "Keyboard settings" on a narrow phone: a size smaller rather than cut off
            setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val trailing: TextView? = trailingText?.let {
            TextView(context).apply {
                text = it
                setTextColor(fg)
                Brand.type(this, 700, 13f)
                maxLines = 1
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }

        init {
            addView(icon)
            addView(text)
            trailing?.let { addView(it) }
            isClickable = true
            isFocusable = true
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            background = GradientDrawable().apply { cornerRadius = h / 2f; setColor(bg) }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val iconSize = (22 * dp).toInt()
            icon.measure(MeasureSpec.makeMeasureSpec(iconSize, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(iconSize, MeasureSpec.EXACTLY))
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            trailing?.measure(unspecified, unspecified)
            val trailingWidth = trailing?.let { it.measuredWidth + (6 * dp).toInt() } ?: 0
            val room = w - padStart() - iconSize - (10 * dp).toInt() - trailingWidth - padEnd()
            text.measure(MeasureSpec.makeMeasureSpec(room.coerceAtLeast(0), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val h = b - t
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            fun place(v: View, start: Int) {
                val x = if (rtl) w - start - v.measuredWidth else start
                val y = (h - v.measuredHeight) / 2
                v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
            }
            place(icon, padStart())
            place(text, padStart() + icon.measuredWidth + (10 * dp).toInt())
            trailing?.let { place(it, w - padEnd() - it.measuredWidth) }
        }

        private fun padStart() = (16 * dp).toInt()
        private fun padEnd() = (16 * dp).toInt()
    }

    /** The page dots under the pills: the current page in ink, the others faint. */
    private class Dots(context: Context, private val count: Int, look: MynaLook) : View(context) {
        private val dp = resources.displayMetrics.density
        private val on = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.ink }
        private val off = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.faint }
        var current = 0
            set(value) { if (field != value) { field = value; invalidate() } }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension((count * 14 * dp).toInt(), MeasureSpec.getSize(heightMeasureSpec))

        override fun onDraw(canvas: Canvas) {
            for (i in 0 until count)
                canvas.drawCircle((7 + 14 * i) * dp, height / 2f, 3.5f * dp, if (i == current) on else off)
        }
    }
}

/**
 * The menu key's picture: four rounded squares (2x2), optionally on a round [disc] (melon while incognito).
 * While the menu is open it is an X instead ([close]), as in Gboard: tap it and the menu closes.
 */
class MynaMenuKeyDrawable(context: Context, private val ink: Int, private val disc: Int, private val close: Boolean = false) : Drawable() {
    private val dp = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val square = RectF()

    override fun draw(canvas: Canvas) {
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        if (Color.alpha(disc) != 0) {
            paint.style = Paint.Style.FILL
            paint.color = disc
            canvas.drawCircle(cx, cy, 17 * dp, paint)
        }
        paint.color = ink
        if (close) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.2f * dp
            paint.strokeCap = Paint.Cap.ROUND
            val a = 6.5f * dp
            canvas.drawLine(cx - a, cy - a, cx + a, cy + a, paint)
            canvas.drawLine(cx - a, cy + a, cx + a, cy - a, paint)
            return
        }
        paint.style = Paint.Style.FILL
        val s = 6.5f * dp                           // one square
        val g = 3f * dp                             // the gap between squares
        val r = 1.8f * dp
        for (i in 0..1) for (j in 0..1) {
            val x = cx - s - g / 2 + i * (s + g)
            val y = cy - s - g / 2 + j * (s + g)
            square.set(x, y, x + s, y + s)
            canvas.drawRoundRect(square, r, r, paint)
        }
    }

    override fun getIntrinsicWidth() = (36 * dp).toInt()
    override fun getIntrinsicHeight() = (36 * dp).toInt()
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * Myna vault (design B2): the top row's left key while the clipboard is open, "ABC" on a key-coloured tile (44x36dp in
 * its 48dp slot), back to the letters. It replaced the X: the panel no longer has a bottom row on its Vault page.
 */
class MynaAbcKeyDrawable(context: Context, private val ink: Int, private val fill: Int) : Drawable() {
    private val dp = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        textAlign = Paint.Align.CENTER
        typeface = Brand.typeface(context, 700)
        letterSpacing = 0.02f
    }
    private val tile = RectF()
    private val sp13 = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 13f, context.resources.displayMetrics)

    override fun draw(canvas: Canvas) {
        // ImageButton fits the drawable into its slot: draw to the bounds it was given, at the design's proportions
        val scale = min(bounds.width() / (44 * dp), bounds.height() / (36 * dp)).coerceAtMost(1f)
        val w = 44 * dp * scale
        val h = 36 * dp * scale
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        tile.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        paint.color = fill
        canvas.drawRoundRect(tile, 10 * dp * scale, 10 * dp * scale, paint)
        text.textSize = sp13 * scale
        canvas.drawText("ABC", cx, cy - (text.descent() + text.ascent()) / 2, text)
    }

    override fun getIntrinsicWidth() = (44 * dp).toInt()
    override fun getIntrinsicHeight() = (36 * dp).toInt()
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
