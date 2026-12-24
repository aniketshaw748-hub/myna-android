// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.Icons
import helium314.keyboard.accessibility.AccessibilityUtils
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.emoji.MynaGif
import helium314.keyboard.keyboard.emoji.MynaGifGate
import helium314.keyboard.keyboard.emoji.MynaGifInsert
import helium314.keyboard.keyboard.emoji.MynaGifItem
import helium314.keyboard.keyboard.emoji.MynaMemeFinder
import helium314.keyboard.keyboard.emoji.MynaMemePreview
import helium314.keyboard.keyboard.emoji.MynaMemeTray
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.MynaVault
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

/**
 * Myna: the meme cell in the suggestion strip's left slot ([MynaMemeStrip]). Three looks:
 * - a thumbnail (a meme on the phone, or a LIVE result): TAP sends it at once, then "Sent · Undo" for 3 seconds (Undo
 *   only where the app put the GIF into its text box, [MynaGifInsert.Outcome]); HOLD raises the tray ([MynaMemeTray])
 *   and the same finger slides along it;
 * - the "GIF" chip with the derived search words (LOCAL, nothing saved fits): a tap opens the Meme Finder with them
 *   (the one moment those words are sent);
 * - "Sent · Undo" / "Sent".
 * Drawn by itself (no layout inside the strip); [SuggestionStripView] places it over the slot's placeholder.
 */
@SuppressLint("ViewConstructor")
class MynaMemeSlotView(context: Context, private val stripHost: () -> View?) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * dp; typeface = android.graphics.Typeface.DEFAULT_BOLD }
    private val rect = RectF()
    private var thumb: Drawable? = null
    private var thumbFor: String? = null
    private var searchIcon: Drawable? = null
    private var tray: MynaMemeTray? = null
    private var downAt = 0L
    private var longPressed = false
    private var downX = 0f
    private var downY = 0f
    private var slipped = false // moved past the touch slop: no tap, no hold
    private val longPress = Runnable { onHold() }

    init {
        isClickable = true
        isLongClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /** The offer or the sent state changed: the thumbnail and the words again. */
    fun update() {
        val o = MynaMemeStrip.offer
        val sent = MynaMemeStrip.sent
        val item = sent?.item ?: o?.shown
        contentDescription = when {
            sent != null && sent.undo != null -> "Sent. Undo"
            sent != null -> "Sent"
            item != null -> item.title.ifBlank { "Suggested meme" } + ". Double tap to send, hold for more"
            o != null -> "GIFs for ${o.candidate.angle.words}"
            else -> null
        }
        val ground = helium314.keyboard.keyboard.emoji.MynaMemeLook.current().row
        if (searchIcon == null) searchIcon = Icons.get(context, com.aniket.voicebubble.R.drawable.ic_myna_search, Icons.forGround(ground))
        if (item != null && thumbFor != item.id) {
            thumbFor = item.id
            (thumb as? AnimatedImageDrawable)?.stop()
            thumb = null
            val probe = ImageView(context)
            // LOCAL (the switch off): the library's stored preview only, never the internet; LIVE: its result
            val cause = if (o?.local?.isEmpty() == true && MynaMemeFinder.live(context)) MynaGifGate.Cause.LIVE_SUGGESTION else null
            MynaMemePreview.into(probe, item, cause, (48 * dp).toInt()) { d ->
                if (thumbFor != item.id) return@into
                thumb = d
                d?.callback = this
                if (d is AnimatedImageDrawable && !MynaGif.dataSaver(context)) d.start()
                invalidate()
            }
        } else if (item == null) { thumbFor = null; (thumb as? AnimatedImageDrawable)?.stop(); thumb = null }
        invalidate()
    }

    override fun verifyDrawable(who: Drawable) = who === thumb || super.verifyDrawable(who)

    override fun onDraw(canvas: Canvas) {
        val look = helium314.keyboard.keyboard.emoji.MynaMemeLook.current()
        val ink = look.ink
        val ground = look.row
        val sent = MynaMemeStrip.sent
        val o = MynaMemeStrip.offer
        val h = height.toFloat()
        val side = 40 * dp
        if (sent != null) {
            // a pill in the ink colour (design T-sent.png: it stands out of the row): the thumbnail and "Undo" / "Sent"
            rect.set(2 * dp, (h - 40 * dp) / 2, width - 2 * dp, (h + 40 * dp) / 2)
            paint.color = ink
            canvas.drawRoundRect(rect, rect.height() / 2, rect.height() / 2, paint)
            thumb?.let { d ->
                val t = RectF(rect.left + 4 * dp, rect.top + 4 * dp, rect.left + 36 * dp, rect.bottom - 4 * dp)
                canvas.save()
                canvas.clipPath(android.graphics.Path().apply { addRoundRect(t, 16 * dp, 16 * dp, android.graphics.Path.Direction.CW) })
                d.setBounds(t.left.toInt(), t.top.toInt(), t.right.toInt(), t.bottom.toInt()); d.draw(canvas)
                canvas.restore()
            }
            text.color = ground
            canvas.drawText(if (sent.undo != null) "Undo" else "Sent", rect.left + 44 * dp, rect.centerY() + 4.5f * dp, text)
            return
        }
        if (o == null) return
        if (o.shown != null && thumb != null) { // without its picture yet: the chip below, never an empty tile
            // 2.7.1: as wide as the picture is, inside its third of the strip
            val shape = thumb?.let { d -> if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) d.intrinsicWidth.toFloat() / d.intrinsicHeight else 1f } ?: 1f
            val w = (side * shape).coerceIn(side, maxOf(side, minOf(width - 12 * dp, side * 2f)))
            rect.set((width - w) / 2, (h - side) / 2, (width + w) / 2, (h + side) / 2)
            paint.color = ColorUtils.setAlphaComponent(ink, 0x22)
            canvas.drawRoundRect(rect, 9 * dp, 9 * dp, paint)
            thumb?.let { d ->
                canvas.save()
                val path = android.graphics.Path().apply { addRoundRect(rect, 9 * dp, 9 * dp, android.graphics.Path.Direction.CW) }
                canvas.clipPath(path)
                // fills the tile without being squeezed: what sticks out is cut
                val scale = maxOf(rect.width() / shape, rect.height())
                val dw = scale * shape / 2; val dh = scale / 2
                d.setBounds((rect.centerX() - dw).toInt(), (rect.centerY() - dh).toInt(), (rect.centerX() + dw).toInt(), (rect.centerY() + dh).toInt())
                d.draw(canvas)
                canvas.restore()
            }
            if (isPressed) { paint.color = ColorUtils.setAlphaComponent(ink, 0x30); canvas.drawRoundRect(rect, 9 * dp, 9 * dp, paint) }
            return
        }
        // the GIF chip: a search glass and the words that a tap would search
        rect.set(2 * dp, (h - 30 * dp) / 2, width - 2 * dp, (h + 30 * dp) / 2)
        paint.color = ColorUtils.blendARGB(ground, ink, if (isPressed) 0.2f else 0.10f)
        canvas.drawRoundRect(rect, rect.height() / 2, rect.height() / 2, paint)
        searchIcon?.let { d -> d.setBounds((rect.left + 8 * dp).toInt(), (rect.centerY() - 8 * dp).toInt(), (rect.left + 24 * dp).toInt(), (rect.centerY() + 8 * dp).toInt()); d.draw(canvas) }
        text.color = ink
        // the words keep to their pill: smaller letters first, then cut
        val room = rect.width() - 38 * dp
        val normal = text.textSize
        val need = text.measureText(o.candidate.angle.words)
        if (need > room) text.textSize = normal * maxOf(0.8f, room / need)
        val words = android.text.TextUtils.ellipsize(o.candidate.angle.words, android.text.TextPaint(text), room, android.text.TextUtils.TruncateAt.END).toString()
        canvas.drawText(words, rect.left + 28 * dp, rect.centerY() + 4.5f * dp, text)
        text.textSize = normal
    }

    // ---------------------------------------------------------------- touches

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        tray?.let { t ->
            // the finger that opened the tray slides on it
            val loc = IntArray(2); val tl = IntArray(2)
            getLocationOnScreen(loc); t.getLocationOnScreen(tl)
            val going = t.onFinger(e.x + loc[0] - tl[0], e.y + loc[1] - tl[1], e.actionMasked)
            if (!going || e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                if (t.closed) tray = null
                isPressed = false
            }
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isPressed = true
                downX = e.x; downY = e.y; slipped = false
                downAt = SystemClock.uptimeMillis()
                longPressed = false
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this, HapticEvent.KEY_PRESS)
                if (MynaMemeStrip.sent == null && MynaMemeStrip.offer?.shown != null)
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                // a drag (the strip's swipe, a scroll) is not a tap and not a hold (REVIEW-5 M2: it sent the meme)
                if (!slipped && kotlin.math.hypot(e.x - downX, e.y - downY) > ViewConfiguration.get(context).scaledTouchSlop) {
                    slipped = true
                    removeCallbacks(longPress)
                    isPressed = false
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                isPressed = false
                invalidate()
                if (!longPressed && MynaMemeStrip.tapCounts(slipped, e.x, e.y, width.toFloat(), height.toFloat())) tap()
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(longPress); isPressed = false; invalidate() }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); tap(); return true }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (MynaMemeStrip.offer?.shown != null && MynaMemeStrip.sent == null)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, "Show more memes"))
    }

    override fun performLongClick(): Boolean { onHold(); return true }

    private fun tap() {
        val sent = MynaMemeStrip.sent
        if (sent != null) {
            val undo = sent.undo
            MynaMemeStrip.sent = null
            if (undo != null && undo()) MynaMemeStrip.onDeleteKey() // an undone pick counts against (research 5.E)
            MynaMemeStrip.onChanged?.invoke()
            return
        }
        val o = MynaMemeStrip.offer ?: return
        val item = o.shown
        if (item == null || thumb == null) { // the chip: the Meme Finder with the words (the tap is what sends them)
            MynaMemeFinder.open(listOf(o.candidate.angle) + o.candidate.alternatives)
            return
        }
        sendMeme(item, MynaVault.imeOf(context)?.currentInputEditorInfo)
    }

    /** [field]: the box the tap or the hold began in; the meme goes only there (REVIEW-5 minor 2). */
    private fun sendMeme(item: MynaGifItem, field: android.view.inputmethod.EditorInfo?) {
        val o = MynaMemeStrip.offer
        val ime = MynaVault.imeOf(context) ?: return
        if (!MynaMemeStrip.sameField(field, ime.currentInputEditorInfo)) return
        if (!MynaMemeStrip.beginSend(item.id)) return // one in flight: a second tap is dropped
        MynaMemeStrip.picked(MynaStripTiming.Kind.MEME)
        MynaMemePreview.send(ime, item, o?.candidate?.angle) { outcome ->
            MynaMemeStrip.endSend(item.id)
            // the sentence's offer is spent: after the Sent pill the cell does not come back offering it again (QA-device-4)
            if (outcome !== MynaGifInsert.Outcome.Failed && o != null && MynaMemeStrip.spend(o)) MynaMemeStrip.onChanged?.invoke()
            val undo = (outcome as? MynaGifInsert.Outcome.Committed)?.undo
            if (outcome is MynaGifInsert.Outcome.Committed) {
                val s = MynaMemeStrip.Sent(item, undo, SystemClock.uptimeMillis() + SENT_MS)
                MynaMemeStrip.sent = s
                MynaMemeStrip.onChanged?.invoke()
                postDelayed({ if (MynaMemeStrip.sent === s) { MynaMemeStrip.sent = null; MynaMemeStrip.onChanged?.invoke() } }, SENT_MS)
            }
        }
    }

    private fun onHold() {
        val o = MynaMemeStrip.offer ?: return
        if (o.shown == null || MynaMemeStrip.sent != null) return
        longPressed = true
        isPressed = false
        AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(this, HapticEvent.KEY_LONG_PRESS)
        val strip = stripHost() ?: return
        val content = rootView?.findViewById<ViewGroup>(android.R.id.content) ?: return
        val rowH = strip.height
        val headroom = (80 * dp).toInt()
        val field = MynaVault.imeOf(context)?.currentInputEditorInfo // the tray sends only into this box
        val t = MynaMemeTray(context, o.trayItems(), object : MynaMemeTray.Listener {
            override fun onSend(item: MynaGifItem) = sendMeme(item, field)
            override fun onMore() = MynaMemeFinder.open(listOf(o.candidate.angle) + o.candidate.alternatives)
            override fun onClosed() { tray = null }
        })
        val sl = IntArray(2); val cl = IntArray(2)
        strip.getLocationInWindow(sl); content.getLocationInWindow(cl)
        content.addView(t, FrameLayout.LayoutParams(strip.width, rowH + headroom))
        t.x = (sl[0] - cl[0]).toFloat()
        t.y = (sl[1] - cl[1] - headroom).toFloat()
        t.place(strip.width, rowH + headroom, rowH)
        tray = t
        if (AccessibilityUtils.instance.isTouchExplorationEnabled) { t.openForAccessibility(); tray = null } // tapped, no slide
        else {
            // the finger is on this cell: its centre in the tray's coordinates (the tray spans the strip plus headroom)
            val me = IntArray(2)
            getLocationInWindow(me)
            t.onFinger(me[0] - sl[0] + width / 2f, headroom + me[1] - sl[1] + height / 2f, MotionEvent.ACTION_DOWN)
        }
    }

    /** The keyboard hid, a key was typed, or the strip changed: an open tray closes, nothing is sent. */
    fun closeTray() { tray?.dismiss(); tray = null }

    /** Back: closes the tray if it is open (true), so Back does not hide the keyboard under it (QA-device-4). */
    fun closeTrayForBack(): Boolean {
        val open = tray?.closed == false
        closeTray()
        return open
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        closeTray()
        (thumb as? AnimatedImageDrawable)?.stop()
    }

    companion object { const val SENT_MS = 3000L }
}
