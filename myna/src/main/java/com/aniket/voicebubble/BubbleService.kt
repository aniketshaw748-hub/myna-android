// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Watches for a focused text box, shows the bird bubble beside it, records on tap and types
 * the transcript into that box. Long-press pastes the last dictation; dragging the bird onto
 * the ✕ at the bottom hides it for this box.
 */
class BubbleService : AccessibilityService() {
    private val tag = "VoiceBubble"
    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var dp = 1f

    private var bubble: BubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var hideTarget: View? = null                   // the ✕ shown while you drag

    private var target: AccessibilityNodeInfo? = null     // the text box we will type into
    private var session: Session? = null
    private var dismissedFor: Int = 0                      // dropping the bird on the ✕ hides it for this box
    private val hideLater = Runnable { if (session == null) hideBubble() }

    override fun onServiceConnected() {
        wm = getSystemService(WindowManager::class.java)
        dp = resources.displayMetrics.density
        Updater.maybeCheck(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (session != null) return              // keep the bubble put while you talk
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            PaymentApps.isPaymentApp(event.packageName?.toString()) && Prefs(this).pauseForPayments) {
            val back = if (PaymentApps.shortcutReady(this)) "Hold both volume keys to turn it back on."
                else "Turn it back on in Accessibility settings."
            Toast.makeText(this, "Myna is off so this app can work. $back", Toast.LENGTH_LONG).show()
            hideBubble()
            disableSelf()
            return
        }
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val editable = node != null && node.isEditable && !node.isPassword
        if (editable && imeVisible() != false && !ownKeyboardInUse()) {
            main.removeCallbacks(hideLater)
            if (node!!.hashCode() == dismissedFor) return
            target = node
            showBubble()
        } else {
            if (node == null || !node.isEditable) dismissedFor = 0
            main.removeCallbacks(hideLater)
            main.postDelayed(hideLater, 250)
        }
        Updater.maybeCheck(this)
    }

    /** With the Myna keyboard in use the bird is already on the keys, so the floating one stays away. */
    private fun ownKeyboardInUse(): Boolean {
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: return false
        return ComponentName.unflattenFromString(current)?.packageName == packageName
    }

    /** true/false if the keyboard window is (not) on screen; null if this phone doesn't report it. */
    private fun imeVisible(): Boolean? = try {
        windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
    } catch (_: Exception) { null }

    override fun onInterrupt() {}

    override fun onDestroy() {
        session?.cancel(); hideBubble(); super.onDestroy()
    }

    // ---- bubble window -------------------------------------------------------------------

    private val small get() = (76 * dp).toInt()            // the window while waiting
    private val large get() = (112 * dp).toInt()           // while listening: room for the waves

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        if (bubble != null) return
        val size = small
        val prefs = getSharedPreferences("bubble", Context.MODE_PRIVATE)
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val p = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (prefs.getBoolean("left", false)) 0 else screenW - size
            y = prefs.getInt("y", (screenH * 0.30f).toInt())
        }
        val v = BubbleView(this).apply { faceRight = prefs.getBoolean("left", false) }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragged = false; var longPressed = false
        val longPress = Runnable {
            if (!dragged && session == null) { longPressed = true; v.pressed(false); pasteLast() }
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; dragged = false; longPressed = false
                    v.pressed(true)
                    main.postDelayed(longPress, 550)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragged && !longPressed && (abs(e.rawX - downX) > 12 * dp || abs(e.rawY - downY) > 12 * dp)) {
                        dragged = true; main.removeCallbacks(longPress)
                        if (session == null) showHideTarget()
                    }
                    if (dragged) {
                        p.x = startX + (e.rawX - downX).toInt(); p.y = startY + (e.rawY - downY).toInt(); wm.updateViewLayout(v, p)
                        hideTarget?.isActivated = overHideTarget(e.rawX, e.rawY)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPress); v.pressed(false)
                    when {
                        dragged && session == null && overHideTarget(e.rawX, e.rawY) -> {
                            removeHideTarget()
                            dismissedFor = target?.hashCode() ?: 0
                            hideBubble()
                        }
                        dragged -> {
                            removeHideTarget()
                            val left = p.x + p.width / 2 < screenW / 2
                            p.x = if (left) 0 - (p.width - small) / 2 else screenW - p.width + (p.width - small) / 2
                            v.faceRight = left
                            wm.updateViewLayout(v, p)
                            prefs.edit().putBoolean("left", left).putInt("y", p.y + (p.width - small) / 2).apply()
                        }
                        !longPressed -> onBubbleTap()
                    }
                }
                MotionEvent.ACTION_CANCEL -> { main.removeCallbacks(longPress); v.pressed(false); removeHideTarget() }
            }
            true
        }
        wm.addView(v, p)
        bubble = v; bubbleParams = p
    }

    /** Grows the window round the bubble's centre while listening, and back when done. */
    private fun setBubbleWindow(listening: Boolean) {
        val v = bubble ?: return; val p = bubbleParams ?: return
        val want = if (listening) large else small
        if (p.width == want) return
        val d = (want - p.width) / 2
        p.width = want; p.height = want; p.x -= d; p.y -= d
        runCatching { wm.updateViewLayout(v, p) }
    }

    private fun hideBubble() {
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null; bubbleParams = null
        removeHideTarget()
    }

    // ---- the ✕ you drop the bird on to hide it -------------------------------------------

    private fun showHideTarget() {
        if (hideTarget != null) return
        val size = (64 * dp).toInt()
        val v = object : View(this) {
            private val disc = Paint(Paint.ANTI_ALIAS_FLAG)
            private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 3 * dp; strokeCap = Paint.Cap.ROUND }
            override fun onDraw(c: Canvas) {
                val r = width / 2f * (if (isActivated) 1f else 0.85f)
                disc.color = if (isActivated) Brand.INK else Color.argb(200, 41, 35, 31)
                c.drawCircle(width / 2f, height / 2f, r, disc)
                val k = 9 * dp; val cx = width / 2f; val cy = height / 2f
                c.drawLine(cx - k, cy - k, cx + k, cy + k, cross); c.drawLine(cx + k, cy - k, cx - k, cy + k, cross)
            }
            override fun setActivated(activated: Boolean) { if (activated != isActivated) { super.setActivated(activated); invalidate() } }
        }
        val p = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (90 * dp).toInt()
        }
        runCatching { wm.addView(v, p) }
        hideTarget = v
    }

    private fun overHideTarget(x: Float, y: Float): Boolean {
        val m = resources.displayMetrics
        val cx = m.widthPixels / 2f; val cy = m.heightPixels - (90 + 32) * dp
        return hypot(x - cx, y - cy) < 56 * dp
    }

    private fun removeHideTarget() {
        hideTarget?.let { runCatching { wm.removeView(it) } }
        hideTarget = null
    }

    // ---- dictation -----------------------------------------------------------------------

    private fun onBubbleTap() {
        session?.let {                         // second tap: stop and finish
            bubble?.mode = BubbleView.Mode.FINISHING
            setBubbleWindow(false)
            it.stop()
            return
        }
        Session.problem(this)?.let { toast(it.message); return }
        try { startForeground(Notify.LISTENING_ID, Notify.listening(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
        catch (e: Exception) { Log.w(tag, "foreground start failed: ${e.message}") }

        setBubbleWindow(true)
        bubble?.mode = BubbleView.Mode.LISTENING
        val s = Session(this,
            onLevel = { bubble?.setLevel(it) },
            onResult = { finish(it) },
            onError = { toast(it) },
        )
        session = s
        if (!s.start()) finish("")
    }

    private fun finish(text: String) {
        session = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        setBubbleWindow(false)
        bubble?.mode = BubbleView.Mode.IDLE
        if (text.isNotBlank()) insert(text)
    }

    /** Long-press: type the last dictation again (if the setting is on). */
    private fun pasteLast() {
        if (!Prefs(this).pasteLast) return
        Thread({
            val last = History.last(applicationContext)?.text
            main.post {
                if (last.isNullOrBlank()) toast("Nothing dictated yet")
                else { insert(last); toast("Pasted your last dictation") }
            }
        }, "myna-last").start()
    }

    /** Type [spoken] into the target box at the cursor; falls back to paste. */
    private fun insert(spoken: String) {
        val node = target ?: findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: run { copyFallback(spoken); return }
        node.refresh()
        val current = if (node.isShowingHintText) "" else (node.text?.toString() ?: "")
        var s = node.textSelectionStart; var e = node.textSelectionEnd
        if (s < 0 || e < 0 || s > current.length || e > current.length) { s = current.length; e = current.length }
        val before = current.substring(0, minOf(s, e)); val after = current.substring(maxOf(s, e))
        val lead = if (before.isNotEmpty() && !before.last().isWhitespace()) " " else ""
        val trail = if (after.isNotEmpty() && !after.first().isWhitespace()) " " else ""
        val insertText = lead + spoken + trail
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, before + insertText + after)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            val caret = before.length + insertText.length
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
            })
        } else {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("dictation", spoken))
            if (!node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) copyFallback(spoken)
        }
    }

    private fun copyFallback(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("dictation", text))
        toast("Couldn't type here, so it's copied. Long-press the box and Paste.")
    }

    private fun toast(msg: String) = main.post { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
}
