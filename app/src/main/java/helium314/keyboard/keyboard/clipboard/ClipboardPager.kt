// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Myna: the clipboard's pages side by side, one screen wide each (Text, Screenshots, Dictations). A drag that is
 * clearly sideways moves between them: the pages follow the finger and settle on the nearest one, or the next one
 * when thrown. Anything more upright is left to the page's own list, so scrolling a list feels as it always did.
 * Children beyond [pageCount] stay laid out but can't be reached (that is how Dictations is left out).
 */
class ClipboardPager @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {

    /** A page was chosen: a tap on the toggle, a swipe that settled, or [setCurrent]. */
    var onPageChanged: ((index: Int) -> Unit)? = null

    /** Where the pages are while they move: 0 is the first page, 1.5 halfway between the second and the third. */
    var onScrolled: ((position: Float) -> Unit)? = null

    var current = 0
        private set

    var pageCount = 1
        set(value) {
            field = value.coerceIn(1, childCount.coerceAtLeast(1))
            if (current >= field) {
                current = field - 1
                settling?.cancel()
                settling = null
                scrollTo(current * width, 0)
            }
        }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val flingSpeed = 500 * resources.displayMetrics.density   // px/s: a quick flick turns the page even when short
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var dragX = 0f
    private var dragging = false
    private var velocity: VelocityTracker? = null
    private var settling: ValueAnimator? = null

    private val maxScroll get() = (pageCount - 1) * width

    /** Moves to page [index] (clamped), sliding when [animate], and reports it through [onPageChanged]. */
    fun setCurrent(index: Int, animate: Boolean) {
        val target = index.coerceIn(0, pageCount - 1)
        current = target
        settling?.cancel()
        settling = null
        val to = target * width
        if (!animate || width == 0 || scrollX == to) {
            scrollTo(to, 0)
        } else {
            settling = ValueAnimator.ofInt(scrollX, to).apply {
                duration = 220
                interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener { scrollTo(it.animatedValue as Int, 0) }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (settling === animation) settling = null
                    }
                })
                start()
            }
        }
        onPageChanged?.invoke(target)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val childWidth = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val childHeight = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(childWidth, childHeight)
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        for (i in 0 until childCount) getChildAt(i).layout(i * w, 0, (i + 1) * w, h)
        if (!dragging && settling == null) scrollTo(current * w, 0)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (width > 0) onScrolled?.invoke(l.toFloat() / width)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            velocity?.recycle()
            velocity = VelocityTracker.obtain()
        }
        velocity?.addMovement(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                // a finger landing on pages that are still sliding catches them
                dragging = settling != null
                if (dragging) {
                    settling?.cancel()
                    settling = null
                    dragX = scrollX.toFloat()
                }
            }
            MotionEvent.ACTION_MOVE -> if (!dragging) startDragIfSideways(ev)
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility") // the pages are reached by the toggle's tabs, which are clickable
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {          // nothing under the finger took it (an empty page), or we caught moving pages
                downX = ev.x
                downY = ev.y
                lastX = ev.x
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && !startDragIfSideways(ev)) return true
                val delta = lastX - ev.x
                lastX = ev.x
                // past the first or the last page the pages resist, and spring back on release
                dragX += if (dragX + delta < 0 || dragX + delta > maxScroll) delta / 3 else delta
                dragX = dragX.coerceIn(-width / 4f, maxScroll + width / 4f)
                scrollTo(dragX.roundToInt(), 0)
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) settle(fling = true)
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) settle(fling = false)
                dragging = false
            }
        }
        return true
    }

    /** Sideways only when it is clearly sideways: past the touch slop, and half again as far across as up or down. */
    private fun startDragIfSideways(ev: MotionEvent): Boolean {
        val dx = ev.x - downX
        val dy = ev.y - downY
        if (pageCount < 2 || abs(dx) <= slop || abs(dx) <= 1.5f * abs(dy)) return false
        dragging = true
        lastX = ev.x
        dragX = scrollX.toFloat()
        parent?.requestDisallowInterceptTouchEvent(true)
        return true
    }

    private fun settle(fling: Boolean) {
        val w = width
        if (w <= 0) return
        val position = scrollX.toFloat() / w
        var vx = 0f
        if (fling) velocity?.let {
            it.computeCurrentVelocity(1000)
            vx = it.xVelocity
        }
        val target = when {
            vx < -flingSpeed -> floor(position).toInt() + 1   // thrown to the left: the next page
            vx > flingSpeed -> ceil(position).toInt() - 1     // thrown to the right: the one before
            else -> position.roundToInt()
        }
        setCurrent(target, animate = true)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        settling?.cancel()
        settling = null
        velocity?.recycle()
        velocity = null
    }
}
