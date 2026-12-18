// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Outline
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.Icons
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

/**
 * Myna: the strip's meme tray (the owner: "when I hold on a suggested GIF, it would show me four more and I can slide
 * through between them, like a pill ... the held GIF increases in size, like the dock in MacBooks ... slide till the
 * More button, then it would show us the full Meme Finder").
 *
 * A pill-shaped tray in the strip's row: × (close), the held meme + up to 4 alternatives, More. It is an overlay in the
 * keyboard window's content view (as the key previews are, MainKeyboardView.installPreviewPlacerView), taller than the
 * strip: the magnified items grow upwards from the pill and are never clipped by the strip's bounds.
 *
 * - **Slide** ([onFinger], the finger that held the strip's meme, never lifted): each item scales with its distance
 *   from the finger ([MynaMemeDock.scaleAt]: 1.6 under it, about 1.25 next to it), smoothed every frame
 *   ([MynaMemeDock.follow]); a light haptic tick when the item under the finger changes; lift on a meme sends it, lift
 *   on More (or rest on it [MynaMemeDock.MORE_DWELL_MS]) opens the Meme Finder with the same angles, sliding off the
 *   pill upward or downward beyond [MynaMemeDock.CANCEL_MARGIN_DP] closes it with nothing sent.
 * - **Tap mode**: after a hold and release without moving (and always with TalkBack's touch exploration on), the tray
 *   stays open and its items are plain buttons with the meme's title as content description.
 * - Animated previews keep playing in the magnified item (the item is the same ImageView, only scaled).
 */
@SuppressLint("ViewConstructor")
class MynaMemeTray(context: Context, private val items: List<MynaGifItem>, private val listener: Listener) : FrameLayout(context) {
    interface Listener {
        fun onSend(item: MynaGifItem)
        fun onMore()
        fun onClosed()
    }

    private val dp = resources.displayMetrics.density
    private val pill = View(context)
    private val close = ImageView(context)
    private val cells = ArrayList<FrameLayout>()
    private val more = TextView(context)
    private var pillTop = 0f
    private var pillBottom = 0f
    private var cellsLeft = 0f
    private var pitch = 0f
    private val scales = FloatArray(items.size + 1) { 1f }
    private val targets = FloatArray(items.size + 1) { 1f }
    private var fingerX = Float.NaN
    private var hovered = -2
    private var lastFrame = 0L
    private var moreSince = 0L
    private var downX = 0f
    private var moved = false
    /** True after a hold-and-release without moving, or with TalkBack: the items are tapped. */
    var tapMode = false
        private set
    var closed = false
        private set

    init {
        clipChildren = false
        clipToPadding = false
        val look = MynaMemeLook.current()
        val ink = look.ink
        val ground = look.row
        pill.background = GradientDrawable().apply {
            setColor(ColorUtils.blendARGB(ground, ink, 0.10f))
            cornerRadius = 100 * dp
        }
        addView(pill)
        close.setImageDrawable(Icons.get(context, com.aniket.voicebubble.R.drawable.ic_myna_close, Icons.forGround(ground)))
        close.scaleType = ImageView.ScaleType.CENTER
        close.contentDescription = "Close"
        close.setOnClickListener { dismiss() }
        addView(close)
        items.forEachIndexed { i, item ->
            val cell = FrameLayout(context)
            val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            cell.addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            cell.background = GradientDrawable().apply { setColor(ColorUtils.setAlphaComponent(ink, 0x22)); cornerRadius = 9 * dp }
            cell.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, 9 * dp)
            }
            cell.clipToOutline = true
            cell.contentDescription = item.title.ifBlank { "Meme" }
            cell.isClickable = true
            cell.setOnClickListener { if (tapMode) send(i) }
            cells.add(cell)
            addView(cell)
            MynaMemePreview.into(image, item, if (MynaMemeFinder.live(context)) MynaGifGate.Cause.LIVE_SUGGESTION else null, (56 * dp).toInt())
        }
        more.text = "More"
        Brand.type(more, 650, 11f)
        more.setTextColor(ink)
        more.gravity = Gravity.CENTER
        more.contentDescription = "More memes in Meme Finder"
        more.includeFontPadding = false
        more.compoundDrawablePadding = (2 * dp).toInt()
        more.setCompoundDrawables(null,
            Icons.get(context, com.aniket.voicebubble.R.drawable.ic_myna_memefinder, Icons.forGround(ground)).apply { setBounds(0, 0, (20 * dp).toInt(), (20 * dp).toInt()) }, null, null)
        more.isClickable = true
        more.setOnClickListener { if (tapMode) openMore() }
        addView(more)
    }

    /** Lays the tray out for a strip row of [rowHeight] at the bottom of [width] x [height] (the rest is headroom). */
    fun place(width: Int, height: Int, rowHeight: Int) {
        val side = 8 * dp
        val closeW = 40 * dp
        val n = items.size + 1
        pitch = ((width - 2 * side - closeW) / n).coerceAtMost(60 * dp)
        val pillW = closeW + pitch * n
        val left = (width - pillW) / 2
        pillBottom = height - (rowHeight - 40 * dp).coerceAtLeast(0f) / 2
        pillTop = pillBottom - 48 * dp
        cellsLeft = left + closeW
        fun lay(v: View, l: Float, t: Float, w: Float, h: Float) {
            v.measure(MeasureSpec.makeMeasureSpec(w.toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h.toInt(), MeasureSpec.EXACTLY))
            v.layout(l.toInt(), t.toInt(), (l + w).toInt(), (t + h).toInt())
        }
        lay(pill, left, pillTop, pillW, pillBottom - pillTop)
        lay(close, left, pillTop, closeW, pillBottom - pillTop)
        // square thumbnails as in the design (T-tray.png), centred in their pitch; More gets the pitch's width
        val cellSize = (pitch - 6 * dp).coerceAtMost(MAX_CELL_DP * dp)
        for (i in 0 until n) {
            val v: View = if (i < items.size) cells[i] else more
            val w = if (i < items.size) cellSize else pitch - 2 * dp
            val l = cellsLeft + i * pitch + (pitch - w) / 2
            lay(v, l, pillBottom - 2 * dp - cellSize, w, cellSize)
            v.pivotX = w / 2
            v.pivotY = cellSize // grows upwards from the pill's floor
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {} // placed by place()

    /** The children keep the sizes [place] gave them (a parent's measure pass must not re-measure them to wrap). */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.width > 0 && c.height > 0)
                c.measure(MeasureSpec.makeMeasureSpec(c.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(c.height, MeasureSpec.EXACTLY))
        }
    }

    // ---------------------------------------------------------------- the sliding finger

    /** The finger that held the strip's meme, in this view's coordinates. Returns false once the tray is done. */
    fun onFinger(x: Float, y: Float, action: Int): Boolean {
        if (closed) return false
        when (action) {
            MotionEvent.ACTION_DOWN -> { downX = x; moved = false; track(x, y) }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(x - downX) > 8 * dp) moved = true
                track(x, y)
            }
            MotionEvent.ACTION_UP -> {
                val hit = MynaMemeDock.hit(x, y, cellsLeft, pitch, items.size, pillTop, pillBottom, MynaMemeDock.CANCEL_MARGIN_DP * dp)
                // a hold lifted without sliding stays open for taps, unless the finger left the pill up or down
                val margin = MynaMemeDock.CANCEL_MARGIN_DP * dp
                if (!moved && y >= pillTop - margin && y <= pillBottom + margin) { enterTapMode(); return true }
                when (hit) {
                    is MynaMemeDock.Hit.Item -> send(hit.index)
                    MynaMemeDock.Hit.More -> openMore()
                    MynaMemeDock.Hit.Cancel -> dismiss()
                }
            }
            MotionEvent.ACTION_CANCEL -> dismiss()
        }
        return !closed
    }

    private fun track(x: Float, y: Float) {
        val hit = MynaMemeDock.hit(x, y, cellsLeft, pitch, items.size, pillTop, pillBottom, MynaMemeDock.CANCEL_MARGIN_DP * dp)
        if (hit is MynaMemeDock.Hit.Cancel) {
            fingerX = Float.NaN
            for (i in targets.indices) targets[i] = 1f
            ring(hovered, false)
            hovered = -2
        } else {
            fingerX = x
            for (i in targets.indices) targets[i] = MynaMemeDock.scaleAt(MynaMemeDock.distance(i, x, cellsLeft, pitch))
            val index = if (hit is MynaMemeDock.Hit.Item) hit.index else items.size
            if (index != hovered) {
                if (hovered != -2) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                ring(hovered, false); ring(index, true)
                hovered = index
                moreSince = if (index == items.size) android.os.SystemClock.uptimeMillis() else 0L
            }
            if (index == items.size && moreSince > 0 && android.os.SystemClock.uptimeMillis() - moreSince >= MynaMemeDock.MORE_DWELL_MS) {
                openMore(); return
            }
        }
        if (lastFrame == 0L) { lastFrame = android.os.SystemClock.uptimeMillis(); postOnAnimation(frame) }
    }

    private val frame = object : Runnable {
        override fun run() {
            if (closed) return
            val now = android.os.SystemClock.uptimeMillis()
            val dt = (now - lastFrame).toFloat()
            lastFrame = now
            var settling = false
            for (i in scales.indices) {
                scales[i] = MynaMemeDock.follow(scales[i], targets[i], dt)
                if (kotlin.math.abs(scales[i] - targets[i]) > 0.002f) settling = true
                val v: View = if (i < items.size) cells[i] else more
                v.scaleX = scales[i]; v.scaleY = scales[i]
                v.translationZ = (scales[i] - 1f) * 10 * dp // the bigger one draws above its neighbours
            }
            // resting on More opens it after the dwell even without a move
            if (hovered == items.size && moreSince > 0 && now - moreSince >= MynaMemeDock.MORE_DWELL_MS) { openMore(); return }
            if (settling || hovered == items.size) postOnAnimation(this) else lastFrame = 0L
        }
    }

    /** The meme under the finger wears a ring in the ink colour (the design's held item). */
    private fun ring(i: Int, on: Boolean) {
        val cell = cells.getOrNull(i) ?: return
        cell.foreground = if (!on) null else GradientDrawable().apply {
            cornerRadius = 9 * dp
            setStroke((2.5f * dp).toInt(), MynaMemeLook.current().ink)
        }
    }

    private fun enterTapMode() {
        ring(hovered, false)
        tapMode = true
        for (i in targets.indices) targets[i] = 1f
        hovered = -2
        moreSince = 0L
        if (lastFrame == 0L) { lastFrame = android.os.SystemClock.uptimeMillis(); postOnAnimation(frame) }
    }

    /** Opened for TalkBack (touch exploration): plain tappable items, no slide. */
    fun openForAccessibility() { enterTapMode() }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // in tap mode a touch outside the pill closes the tray (the items take their own taps)
        if (tapMode && event.actionMasked == MotionEvent.ACTION_DOWN && (event.y < pillTop - 4 * dp || event.y > pillBottom + 4 * dp)) {
            dismiss(); return false
        }
        return tapMode
    }

    private fun send(i: Int) {
        val item = items.getOrNull(i) ?: return
        finish()
        listener.onSend(item)
    }

    private fun openMore() {
        if (closed) return
        finish()
        listener.onMore()
    }

    /** Back (the keyboard hides) or another app's window: the tray goes, nothing is sent. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) dismiss()
    }

    /** Closes with nothing sent (× , back, a key, sliding off). */
    fun dismiss() {
        if (closed) return
        finish()
    }

    companion object {
        /** A thumbnail in the tray is square, at most this big at rest (1.6x under the finger). */
        const val MAX_CELL_DP = 44f
    }

    private fun finish() {
        closed = true
        cells.forEach { c -> ((c.getChildAt(0) as? ImageView)?.drawable as? AnimatedImageDrawable)?.stop() }
        (parent as? ViewGroup)?.removeView(this)
        listener.onClosed()
    }
}
