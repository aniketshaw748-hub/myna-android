// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import com.aniket.voicebubble.Brand
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.createPrefKeyForBooleanSettings
import helium314.keyboard.latin.settings.findIndexOfDefaultSetting
import helium314.keyboard.latin.utils.FoldableUtils
import helium314.keyboard.latin.utils.prefs
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Gboard's Resize: the keyboard dims, a melon outline frames it, and handles sit on its edges. Drag the top handle
 * for a taller or shorter keyboard, the bottom one to lift the keys off the bottom of the screen (or set them back
 * down), the side ones to bring the keys in from the edges. Reset goes back to the defaults, Done closes.
 *
 * It changes HeliBoard's own settings, the same ones as the sliders in Keyboard settings > Appearance, for the
 * screen as it is now (portrait or landscape, folded or not, split or not), within the sliders' ranges:
 * keyboard height 30-150%, bottom padding 0-500%, side padding 0-300%. The keyboard is rebuilt as you drag
 * (a few times a second at most), so what you see is what you get.
 */
object MynaResize {
    private var view: MynaResizeView? = null

    val isShowing get() = view != null

    fun show() {
        val switcher = KeyboardSwitcher.getInstance()
        val root = switcher.inputRoot as? FrameLayout ?: return
        if (Settings.getValues().mIsFloatingKeyboard) {   // a floating keyboard has its own corner handles
            switcher.showToast("Resize works when the keyboard isn't floating", true)
            return
        }
        if (switcher.mainKeyboardView?.isShown != true) return
        MynaVoice.hide()
        MynaMenu.hide()
        hide()
        val v = MynaResizeView(root.context)
        view = v
        root.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Takes the frame away, keeping the size as it is. Safe to call when it isn't showing. */
    @JvmStatic
    fun hide() {
        val v = view ?: return
        view = null
        (v.parent as? ViewGroup)?.removeView(v)
    }

    internal fun gone(v: MynaResizeView) { if (view === v) view = null }   // the input view was replaced under it

    // ---- the three settings, for the screen as it is now ---------------------------------

    internal class Keys(val height: String, val bottom: String, val side: String)

    internal fun keys(): Keys {
        val sv = Settings.getValues()
        val landscape = sv.mDisplayOrientation == Configuration.ORIENTATION_LANDSCAPE
        val folded = FoldableUtils.isFolded
        val two = findIndexOfDefaultSetting(landscape, folded)
        val three = findIndexOfDefaultSetting(landscape, sv.mIsSplitKeyboardEnabled, folded)
        return Keys(
            createPrefKeyForBooleanSettings(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, two, 2),
            createPrefKeyForBooleanSettings(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX, two, 2),
            createPrefKeyForBooleanSettings(Settings.PREF_SIDE_PADDING_SCALE_PREFIX, three, 3))
    }

    /** The values in use: (height, bottom padding, side padding). */
    internal fun read(prefs: SharedPreferences): Triple<Float, Float, Float> {
        val sv = Settings.getValues()
        val landscape = sv.mDisplayOrientation == Configuration.ORIENTATION_LANDSCAPE
        val folded = FoldableUtils.isFolded
        return Triple(Settings.readHeightScale(prefs, landscape, folded), Settings.readBottomPaddingScale(prefs, landscape, folded),
            Settings.readSidePaddingScale(prefs, landscape, sv.mIsSplitKeyboardEnabled, folded))
    }

    // the ranges of HeliBoard's sliders (settings/screens/AppearanceScreen.kt)
    internal val HEIGHT = 0.3f..1.5f
    internal val BOTTOM = 0f..5f
    internal val SIDE = 0f..3f
}

/** The frame, the handles and the two pills, over the whole keyboard (top row included). */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class MynaResizeView(context: Context) : FrameLayout(context) {
    private enum class Handle { TOP, BOTTOM, LEFT, RIGHT }

    private val dp = resources.displayMetrics.density
    private val prefs = context.prefs()
    // the theme's padding fractions: bottom padding is this much of the keyboard's height (times the setting), side padding of its width
    private val bottomFraction = resources.getFraction(R.fraction.config_keyboard_bottom_padding_holo, 1, 1)
    private val sideFraction = resources.getFraction(R.fraction.config_keyboard_left_padding, 1, 1)

    private val dim = ColorUtils.setAlphaComponent(Settings.getValues().mColors.get(ColorType.MAIN_BACKGROUND), 0xA8)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * dp; color = Brand.MELON
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Brand.MELON }
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private lateinit var pills: LinearLayout
    private val frame = RectF()
    private val bar = RectF()

    // the drag in progress
    private var handle: Handle? = null
    private var downX = 0f
    private var downY = 0f
    private var startHeight = 1f; private var startBottom = 1f; private var startSide = 0f
    private var keyboardHeight0 = 0; private var keyboardWidth0 = 0
    private var lastApply = 0L
    private var pending: Triple<Float, Float, Float>? = null
    private val applyPending = Runnable { pending?.let { apply(it) } }

    init {
        setWillNotDraw(false)
        isClickable = true                          // nothing reaches the keys while resizing
        contentDescription = "Resize the keyboard"
        pills = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(pill("Reset", "Reset to the default size") { reset() })
            addView(pill("Done", "Done resizing") { MynaResize.hide() },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (44 * dp).toInt()).apply { leftMargin = (12 * dp).toInt() })
        }
        addView(pills, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
    }

    /** Oat with ink words, whatever the theme: they sit on the dimmed keyboard. */
    private fun pill(word: String, description: String, action: () -> Unit): View = TextView(context).apply {
        text = word
        setTextColor(Brand.INK)
        Brand.type(this, 650, 15f)
        gravity = Gravity.CENTER
        minWidth = (96 * dp).toInt()
        val pad = (24 * dp).toInt()
        setPadding(pad, 0, pad, 0)
        background = GradientDrawable().apply { cornerRadius = 22 * dp; setColor(Brand.OAT) }
        contentDescription = description
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (44 * dp).toInt())
        Brand.pressable(this)
        setOnClickListener {
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            action()
        }
    }

    // The keyboard decides how tall the root is: when the root asks how big we'd like to be, nothing; once it knows, all of it.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) { setMeasuredDimension(0, 0); return }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(applyPending)
        MynaResize.gone(this)
    }

    // ---- what it looks like ----------------------------------------------------------------

    /** The keys' frame inside this view: the keyboard's place, less its side and bottom padding as they are now. */
    private fun updateFrame() {
        val keyboardView = KeyboardSwitcher.getInstance().mainKeyboardView
        val sv = Settings.getValues()
        if (keyboardView == null || keyboardView.width == 0) { frame.set(0f, 0f, width.toFloat(), height.toFloat()); return }
        val me = IntArray(2).also { getLocationInWindow(it) }
        val kb = IntArray(2).also { keyboardView.getLocationInWindow(it) }
        // the keyboard's own top: the top row (strip) when it shows, else the keys
        val topView = KeyboardSwitcher.getInstance().mainFrame?.takeIf { it.isShown } ?: keyboardView
        val tp = IntArray(2).also { topView.getLocationInWindow(it) }
        val left = kb[0] - me[0]
        val bottom = kb[1] - me[1] + keyboardView.height
        val side = keyboardView.width * sideFraction * sv.mSidePaddingScale
        val gap = keyboardView.height * bottomFraction * sv.mBottomPaddingScale
        val inset = outline.strokeWidth / 2 + 2 * dp
        frame.set(left + side + inset, (tp[1] - me[1]).coerceAtLeast(0) + inset, left + keyboardView.width - side - inset, bottom - gap - inset)
        pills.y = frame.centerY() - pills.height / 2f      // Reset and Done sit in the middle of the keyboard
    }

    override fun onDraw(canvas: Canvas) {
        updateFrame()
        dimPaint.color = dim
        canvas.drawRoundRect(frame, 16 * dp, 16 * dp, dimPaint)
        canvas.drawRoundRect(frame, 16 * dp, 16 * dp, outline)
        val long = 44 * dp
        val thick = 5 * dp
        for (h in Handle.entries) {
            val (cx, cy) = handleCentre(h)
            if (h == Handle.TOP || h == Handle.BOTTOM) bar.set(cx - long / 2, cy - thick / 2, cx + long / 2, cy + thick / 2)
            else bar.set(cx - thick / 2, cy - long / 2, cx + thick / 2, cy + long / 2)
            canvas.drawRoundRect(bar, thick / 2, thick / 2, handlePaint)
        }
    }

    /** Each handle sits just inside the frame's edge, in the middle of it. */
    private fun handleCentre(h: Handle): Pair<Float, Float> {
        val inside = 8 * dp
        return when (h) {
            Handle.TOP -> frame.centerX() to frame.top + inside
            Handle.BOTTOM -> frame.centerX() to frame.bottom - inside
            Handle.LEFT -> frame.left + inside to frame.centerY()
            Handle.RIGHT -> frame.right - inside to frame.centerY()
        }
    }

    // ---- dragging --------------------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                updateFrame()
                handle = Handle.entries.map { it to handleCentre(it) }
                    .map { (h, c) -> h to hypot(event.x - c.first, event.y - c.second) }
                    .filter { it.second < 64 * dp }.minByOrNull { it.second }?.first
                    ?: edgeNear(event.x, event.y)
                if (handle != null) startDrag(event)
            }
            MotionEvent.ACTION_MOVE -> handle?.let { drag(it, event) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handle?.let { drag(it, event) }
                removeCallbacks(applyPending)
                pending?.let { apply(it) }
                handle = null
            }
        }
        return true
    }

    /** Away from the handles, a finger close to the top or bottom edge still takes that edge (Gboard's handles are wide). */
    private fun edgeNear(x: Float, y: Float): Handle? {
        val reach = 28 * dp
        if (x < frame.left - reach || x > frame.right + reach) return null
        return when {
            abs(y - frame.top) < reach -> Handle.TOP
            abs(y - frame.bottom) < reach -> Handle.BOTTOM
            else -> null
        }
    }

    private fun startDrag(event: MotionEvent) {
        AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(this, HapticEvent.KEY_LONG_PRESS)
        downX = event.rawX
        downY = event.rawY
        val (h, b, s) = MynaResize.read(prefs)
        startHeight = h; startBottom = b; startSide = s
        val keyboardView = KeyboardSwitcher.getInstance().mainKeyboardView
        keyboardHeight0 = keyboardView?.height ?: 0
        keyboardWidth0 = keyboardView?.width ?: 0
        pending = null
    }

    /**
     * The finger's way from where it landed, turned into the three settings. Top: the keyboard grows or shrinks and
     * the gap under it stays as it is. Bottom: the keys keep their size and the gap under them grows or shrinks.
     * Sides: both sides come in (or go out) by the same amount, as HeliBoard's side padding does.
     */
    private fun drag(h: Handle, event: MotionEvent) {
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        val h0 = keyboardHeight0.toFloat()
        val w0 = keyboardWidth0.toFloat()
        if (h0 <= 0f || w0 <= 0f || startHeight <= 0f) return
        val perScale = h0 / startHeight                     // the keyboard's height at 100%
        val gap0 = h0 * bottomFraction * startBottom
        var height = startHeight
        var bottom = startBottom
        var side = startSide
        when (h) {
            Handle.TOP -> {
                height = ((h0 - dy) / perScale).coerceIn(MynaResize.HEIGHT)
                if (bottomFraction > 0f) bottom = (gap0 / (height * perScale * bottomFraction)).coerceIn(MynaResize.BOTTOM)
            }
            Handle.BOTTOM -> {
                val lift = -min(dy, gap0)                   // up is more gap; down only until the keys sit on the bottom
                val keys = h0 - gap0
                height = ((h0 + lift) / perScale).coerceIn(MynaResize.HEIGHT)
                val newHeight = height * perScale
                if (bottomFraction > 0f) bottom = ((newHeight - keys).coerceAtLeast(0f) / (newHeight * bottomFraction)).coerceIn(MynaResize.BOTTOM)
            }
            Handle.LEFT, Handle.RIGHT -> {
                val inward = if (h == Handle.LEFT) dx else -dx
                if (sideFraction > 0f) side = ((w0 * sideFraction * startSide + inward) / (w0 * sideFraction)).coerceIn(MynaResize.SIDE)
            }
        }
        val next = Triple(height, bottom, side)
        pending = next
        // rebuilding the keyboard costs a little: at most every 40 ms while the finger moves, and once more when it lifts
        val wait = 40 - (SystemClock.uptimeMillis() - lastApply)
        removeCallbacks(applyPending)
        if (wait <= 0) apply(next) else postDelayed(applyPending, wait)
    }

    private fun apply(values: Triple<Float, Float, Float>) {
        pending = null
        lastApply = SystemClock.uptimeMillis()
        val keys = MynaResize.keys()
        val (height, bottom, side) = values
        val (oldHeight, oldBottom, oldSide) = MynaResize.read(prefs)
        if (abs(height - oldHeight) < 0.002f && abs(bottom - oldBottom) < 0.002f && abs(side - oldSide) < 0.002f) return
        prefs.edit {
            if (abs(height - oldHeight) >= 0.002f) putFloat(keys.height, height)
            if (abs(bottom - oldBottom) >= 0.002f) putFloat(keys.bottom, bottom)
            if (abs(side - oldSide) >= 0.002f) putFloat(keys.side, side)
        }
        reload()
    }

    private fun reset() {
        removeCallbacks(applyPending)
        pending = null
        val keys = MynaResize.keys()
        prefs.edit { remove(keys.height); remove(keys.bottom); remove(keys.side) }
        reload()
    }

    /** The settings are re-read as soon as a pref changes (Settings listens); the keyboard is rebuilt in its new size. */
    private fun reload() {
        KeyboardSwitcher.getInstance().reloadKeyboard()
        invalidate()
        post { invalidate() }                       // and again once the keyboard has its new size
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        invalidate()
    }
}
