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
import android.view.MotionEvent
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
class MynaLook(val fill: Int, val ink: Int, key: Int, functional: Int) {
    val tile = visibleOn(fill, key, ink)            // a pill or tile
    val quiet = visibleOn(fill, functional, ink)    // Back
    val soft = ColorUtils.setAlphaComponent(ink, 0xB4)  // the header line
    val faint = ColorUtils.setAlphaComponent(ink, 0x4C) // page dots, the pencil's ring

    companion object {
        fun fromTheme(): MynaLook {
            val colors = Settings.getValues().mColors
            return MynaLook(colors.get(ColorType.MAIN_BACKGROUND), colors.get(ColorType.KEY_TEXT),
                colors.get(ColorType.KEY_BACKGROUND), colors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND))
        }

        /** [color], unless it is (nearly) the same as the background, as in themes without key borders: then a soft step towards [ink]. */
        private fun visibleOn(fill: Int, color: Int, ink: Int): Int =
            if (abs(Color.luminance(color) - Color.luminance(fill)) > 0.02f) color
            else ColorUtils.blendARGB(fill, ink, 0.09f)
    }
}

/** One tile of a grid page (the text editing page): where it sits, what it shows and what it does. */
class MynaMenuItem(
    val label: String?,                     // the word on the tile; null for the arrows, which are icon only
    val description: String,                // what TalkBack reads
    val col: Int,
    val row: Int,
    val span: Int = 1,                      // columns it covers
    val wide: Boolean = false,              // a pill: icon at the left, the word beside it
    val quiet: Boolean = false,             // drawn in the functional-key colour (Back)
    val repeats: Boolean = false,           // keeps firing while held (the arrows)
    val icon: (color: Int) -> Drawable?,    // the icon in the colour it is drawn in
    val action: (isRepeat: Boolean) -> Unit,
)

/** A grid page: the column widths (as weights), its rows, and the items. Rows share the height. */
class MynaMenuPage(val colWeights: FloatArray, val rows: Int, val items: List<MynaMenuItem>)

/** One pill of a pill page: icon, word, and at the right a ">" (opens a page), a short word, or nothing. */
class MynaPill(
    val label: String,
    val description: String,
    val icon: (color: Int) -> Drawable?,
    val on: Boolean = false,                // a switch that is on, or a tool that is chosen: the pill turns melon
    val chevron: Boolean = false,
    val trailing: String? = null,           // "On", "Off", the place on the top row
    val action: () -> Unit,
)

/**
 * A page of pills in two columns, swiped sideways when they don't fit (dots show where you are), with one button
 * at the bottom right: the pencil (null [cornerLabel]) or a word such as "Done".
 */
class MynaPillPage(
    val header: String?,
    val pills: List<MynaPill>,
    val cornerLabel: String?,
    val cornerDescription: String,
    val cornerAction: () -> Unit,
    val startPage: Int = 0,
    val onPageChanged: (Int) -> Unit = {},
)

/**
 * What covers the keys when the menu key is tapped, Gboard style: pages of rounded pills, or the text editing grid.
 * It knows nothing about the keyboard: [MynaMenu] builds the pages and says what everything does.
 */
@SuppressLint("ViewConstructor")
class MynaMenuView private constructor(context: Context, private val look: MynaLook) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density

    init {
        setBackgroundColor(look.fill)
        isClickable = true                          // swallow touches so they never reach the keys underneath
    }

    companion object {
        fun grid(context: Context, look: MynaLook, page: MynaMenuPage) = MynaMenuView(context, look).apply { addGrid(page) }

        /** [height] is the panel's height (the keys'), so the page knows how many rows of pills fit before it is laid out. */
        fun pills(context: Context, look: MynaLook, page: MynaPillPage, height: Int) = MynaMenuView(context, look).apply { addPills(page, height) }
    }

    // ---- the pill pages ------------------------------------------------------------------

    private fun addPills(page: MynaPillPage, height: Int) {
        val side = (12 * dp).toInt()
        val gap = (8 * dp).toInt()
        val padTop = (8 * dp).toInt()
        val headerHeight = if (page.header != null) (24 * dp).toInt() else 0
        val bottomBar = (46 * dp).toInt()
        val avail = (height - padTop - headerHeight - bottomBar).coerceAtLeast((40 * dp).toInt())

        // 56dp pills like Gboard, a little lower (down to 44dp) when that saves a page: on a phone's default
        // keyboard that is two pages of six instead of three of four
        fun rowsFor(pill: Int) = ((avail + gap) / (pill + gap)).coerceAtLeast(1)
        fun pagesFor(pill: Int) = ceil(page.pills.size / (rowsFor(pill) * 2f)).toInt().coerceAtLeast(1)
        val heights = listOf(56, 52, 48, 44).map { (it * dp).toInt() }
        val fewest = heights.minOf { pagesFor(it) }
        var pillHeight = heights.first { pagesFor(it) == fewest }
        val rows = rowsFor(pillHeight)
        pillHeight = min(pillHeight, avail)
        val perPage = rows * 2
        val pageCount = fewest

        page.header?.let {
            val header = TextView(context).apply {
                text = it
                setTextColor(look.soft)
                Brand.type(this, 600, 12.5f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
            }
            addView(header, LayoutParams(LayoutParams.MATCH_PARENT, headerHeight).apply {
                topMargin = padTop; leftMargin = side + (6 * dp).toInt(); rightMargin = side
            })
        }

        val pager = ClipboardPager(context)
        for (p in 0 until pageCount) {
            val grid = PillGrid(context, rows, pillHeight, side, gap)
            for (pill in page.pills.drop(p * perPage).take(perPage)) grid.addView(pillView(pill))
            pager.addView(grid)
        }
        pager.pageCount = pageCount
        addView(pager, LayoutParams(LayoutParams.MATCH_PARENT, avail).apply { topMargin = padTop + headerHeight })

        val dots = Dots(context, pageCount, look)
        dots.visibility = if (pageCount > 1) VISIBLE else GONE
        addView(dots, LayoutParams(LayoutParams.WRAP_CONTENT, bottomBar, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        pager.onScrolled = { dots.current = it.roundToInt() }
        pager.onPageChanged = { dots.current = it; page.onPageChanged(it) }
        pager.setCurrent(page.startPage, animate = false)

        val corner = if (page.cornerLabel == null) pencil() else wordButton(page.cornerLabel)
        corner.contentDescription = page.cornerDescription
        Brand.pressable(corner)
        corner.setOnClickListener { feedback(it, HapticEvent.KEY_PRESS); page.cornerAction() }
        addView(corner, LayoutParams(LayoutParams.WRAP_CONTENT, (48 * dp).toInt(), Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = (8 * dp).toInt(); bottomMargin = ((bottomBar - 48 * dp) / 2).toInt()
        })
    }

    private fun pillView(pill: MynaPill): View {
        val bg = if (pill.on) Brand.MELON else look.tile
        val fg = if (pill.on) Brand.INK else look.ink
        val view = PillView(context, pill.label, pill.icon(fg), bg, fg, pill.chevron, pill.trailing)
        view.contentDescription = pill.description
        Brand.pressable(view)
        view.setOnClickListener { feedback(view, HapticEvent.KEY_PRESS); pill.action() }
        return view
    }

    /** Gboard's "choose the top row" button: a pencil in a thin ring, 48dp to tap. */
    private fun pencil(): View = FrameLayout(context).apply {
        val ring = ImageView(context).apply {
            setImageDrawable(MynaTools.resIcon(context, R.drawable.ic_edit, look.ink))
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = (10 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke((1.5f * dp).toInt(), look.faint) }
        }
        addView(ring, LayoutParams((40 * dp).toInt(), (40 * dp).toInt(), Gravity.CENTER))
        minimumWidth = (48 * dp).toInt()
        isClickable = true
        isFocusable = true
    }

    private fun wordButton(word: String): View = FrameLayout(context).apply {
        val pill = TextView(context).apply {
            text = word
            setTextColor(look.ink)
            Brand.type(this, 650, 14f)
            gravity = Gravity.CENTER
            val pad = (22 * dp).toInt()
            setPadding(pad, 0, pad, 0)
            background = GradientDrawable().apply { cornerRadius = 20 * dp; setColor(look.tile) }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(pill, LayoutParams(LayoutParams.WRAP_CONTENT, (40 * dp).toInt(), Gravity.CENTER))
        isClickable = true
        isFocusable = true
    }

    // ---- the grid page (text editing) ------------------------------------------------------

    private fun addGrid(page: MynaMenuPage) {
        val grid = Grid(context, page)
        for (item in page.items) {
            val bg = if (item.quiet) look.quiet else look.tile
            val view = if (item.wide) PillView(context, item.label ?: "", item.icon(look.ink), bg, look.ink, false, null)
                else Tile(context, item, bg, look.ink)
            view.contentDescription = item.description
            if (item.repeats) repeatWhileHeld(view, item) else {
                Brand.pressable(view)
                view.setOnClickListener { feedback(view, HapticEvent.KEY_PRESS); item.action(false) }
            }
            grid.addView(view, Grid.Cell(item.col, item.row, item.span))
        }
        addView(grid, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Arrows: one step the moment the finger lands, then again and again (like a held key) until it lifts. */
    @SuppressLint("ClickableViewAccessibility")
    private fun repeatWhileHeld(view: View, item: MynaMenuItem) {
        val start = resources.getInteger(R.integer.config_key_repeat_start_timeout).toLong()
        val every = resources.getInteger(R.integer.config_key_repeat_interval).toLong()
        val again = object : Runnable {
            override fun run() {
                if (!view.isAttachedToWindow || !view.isPressed) return
                feedback(view, HapticEvent.KEY_REPEAT)
                item.action(true)
                view.postDelayed(this, every)
            }
        }
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start()
                    feedback(v, HapticEvent.KEY_PRESS)
                    item.action(false)
                    v.postDelayed(again, start)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    v.removeCallbacks(again)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                }
            }
            true
        }
        view.setOnClickListener { item.action(false) }  // TalkBack's double-tap; a finger is handled above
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

    /** A fully rounded pill: icon at the left, the word, and a ">" or a short word at the right. */
    private class PillView(context: Context, label: String, iconDrawable: Drawable?, private val bg: Int, fg: Int,
                           chevron: Boolean, trailingText: String?) : ViewGroup(context) {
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
        private val trailing: View? = when {
            chevron -> ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(MynaTools.resIcon(context, R.drawable.ic_myna_chevron, fg))
            }
            trailingText != null -> TextView(context).apply {
                text = trailingText
                setTextColor(fg)
                Brand.type(this, 700, 13f)
                maxLines = 1
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            else -> null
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
            when (val t = trailing) {
                is ImageView -> { val s = (20 * dp).toInt(); t.measure(MeasureSpec.makeMeasureSpec(s, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(s, MeasureSpec.EXACTLY)) }
                null -> {}
                else -> t.measure(unspecified, unspecified)
            }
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
        private fun padEnd() = ((if (trailing is ImageView) 10 else 16) * dp).toInt()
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

    /** Lays tiles out on a grid with 8dp gaps and 12dp sides. Rows share the height. */
    private class Grid(context: Context, private val page: MynaMenuPage) : ViewGroup(context) {
        class Cell(val col: Int, val row: Int, val span: Int) : ViewGroup.LayoutParams(0, 0)

        private val dp = resources.displayMetrics.density
        private val gap = (8 * dp).toInt()
        private val side = (12 * dp).toInt()
        private val padTop = (10 * dp).toInt()
        private var unit = 0f
        private var rowHeight = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val cols = page.colWeights.size
            unit = (w - 2 * side - gap * (cols - 1)).coerceAtLeast(0) / page.colWeights.sum()
            rowHeight = ((h - 2 * padTop - gap * (page.rows - 1)) / page.rows).coerceAtLeast(0)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val cell = child.layoutParams as Cell
                child.measure(
                    MeasureSpec.makeMeasureSpec(colX(cell.col + cell.span) - gap - colX(cell.col), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY))
            }
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val cell = child.layoutParams as Cell
                val x = colX(cell.col)
                val y = padTop + cell.row * (rowHeight + gap)
                child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            }
        }

        private fun colX(col: Int) = side + (page.colWeights.take(col).sum() * unit).toInt() + gap * col
    }

    /**
     * A rounded tile: the icon, and the word under it. Icon-only tiles (the arrows) are as round as they can be;
     * icons sit at the same height in a row even when a word takes two lines.
     */
    private class Tile(context: Context, item: MynaMenuItem, private val bg: Int, fg: Int) : ViewGroup(context) {
        private val dp = resources.displayMetrics.density
        private val round = item.label == null
        private val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(item.icon(fg))
        }
        private val label = item.label?.let {
            TextView(context).apply {
                text = it
                setTextColor(fg)
                Brand.type(this, 600, 12.5f)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }

        init {
            addView(icon)
            label?.let { addView(it) }
            isClickable = true
            isFocusable = true
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            val radius = if (round) min(w, h) / 2f else min(20 * dp, min(w, h) / 2f)
            background = GradientDrawable().apply { cornerRadius = radius; setColor(bg) }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val size = (24 * dp).toInt()
            icon.measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY))
            label?.measure(MeasureSpec.makeMeasureSpec((w - (8 * dp).toInt()).coerceAtLeast(0), MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val h = b - t
            val size = icon.measuredHeight
            val text = label
            if (text == null) {
                icon.layout((w - size) / 2, (h - size) / 2, (w + size) / 2, (h + size) / 2)
                return
            }
            val space = (5 * dp).toInt()
            // centred as if the word were one line; a second line hangs below (lifted only if it would not fit)
            val y = minOf((h - size - space - text.lineHeight) / 2, h - size - space - text.measuredHeight - (3 * dp).toInt())
                .coerceAtLeast(0)
            icon.layout((w - size) / 2, y, (w + size) / 2, y + size)
            val tw = text.measuredWidth
            val ty = y + size + space
            text.layout((w - tw) / 2, ty, (w + tw) / 2, ty + text.measuredHeight)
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
