// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.aniket.voicebubble.Brand
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Myna: the toggle for the clipboard's pages, Text | Shots | Dictations, on the keyboard's top row while the clipboard
 * is open. One pill-shaped track with equal segments; the chosen one is a filled pill that slides with the pages while
 * they are swiped. The whole row's height takes taps; the track is drawn up to 36dp tall inside it, with room above
 * and below. Colours are handed in from the keyboard theme, so night looks right too.
 */
class ClipboardTabs @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {

    var onTabClicked: ((index: Int) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val trackHeight = 36 * dp
    private val inset = 3 * dp                     // the pill sits this far inside the track
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackRect = RectF()
    private val pillRect = RectF()
    private var trackColor = 0
    private var pillColor = 0
    private var textColor = 0
    private var selectedTextColor = 0
    private var position = 0f

    init {
        orientation = HORIZONTAL
        setWillNotDraw(false)
        setPadding(inset.roundToInt(), 0, inset.roundToInt(), 0)   // so each label sits centred on its segment
    }

    /** The tabs' words, and the colours: [track] behind all, [pill] under the chosen one, [text] and [selectedText] for the words. */
    fun setTabs(labels: List<String>, track: Int, pill: Int, text: Int, selectedText: Int) {
        trackColor = track
        pillColor = pill
        textColor = text
        selectedTextColor = selectedText
        val same = childCount == labels.size && labels.indices.all { (getChildAt(it) as TextView).text.toString() == labels[it] }
        if (!same) {
            removeAllViews()
            labels.forEachIndexed { i, label ->
                addView(TextView(context).apply {
                    this.text = label
                    Brand.type(this, 650, 13f)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    isClickable = true
                    isFocusable = true
                    isHapticFeedbackEnabled = false  // the keyboard's own feedback is played by whoever listens
                    isSoundEffectsEnabled = false
                    setOnClickListener { onTabClicked?.invoke(i) }
                }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            }
        }
        setPosition(position)
    }

    /** Where the pill is: 0 on the first tab, 1 on the second, fractions while the pages move. */
    fun setPosition(p: Float) {
        position = p.coerceIn(0f, (childCount - 1).coerceAtLeast(0).toFloat())
        for (i in 0 until childCount) {
            val tab = getChildAt(i) as TextView
            val near = (1f - abs(position - i)).coerceIn(0f, 1f)
            tab.setTextColor(ColorUtils.blendARGB(textColor, selectedTextColor, near))
            tab.isSelected = position.roundToInt() == i   // TalkBack says "selected"
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val n = childCount
        if (n == 0) return
        val track = minOf(trackHeight, height - 8 * dp)
        val top = (height - track) / 2
        trackRect.set(0f, top, width.toFloat(), top + track)
        paint.color = trackColor
        canvas.drawRoundRect(trackRect, track / 2, track / 2, paint)
        val segment = (width - 2 * inset) / n
        val left = inset + position * segment
        pillRect.set(left, top + inset, left + segment, top + track - inset)
        val radius = (track - 2 * inset) / 2
        paint.color = pillColor
        canvas.drawRoundRect(pillRect, radius, radius, paint)
    }
}
