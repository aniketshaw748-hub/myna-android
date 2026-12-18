// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import com.aniket.voicebubble.BirdBubbleDrawable
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.Updater
import com.aniket.voicebubble.VoicePanel
import android.view.inputmethod.InputConnection
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

/**
 * The bird key. Tapping it covers the keys with Myna's [VoicePanel] (talk, then the words are typed).
 * Long-pressing it opens the clipboard panel on its Dictations page ([MynaClipboard]).
 */
object MynaVoice {
    private var panel: VoicePanel? = null
    /** The panel whose dictation is still listening or being worked out, on the keys or taken off them. */
    private var running: VoicePanel? = null
    /** No onFinishInput since the current box started: the box can still take text, also with the keys hidden. */
    private var inputOpen = false
    /** Every onStartInput, restarts included: a WebView restarts input (same app, view and type) for another field. */
    private var inputStarts = 0

    /** The box for [deliver]: [MynaLearn.field], and no input start since (so never a different field in the same view). */
    private fun box(ime: LatinIME): String? = MynaLearn.field(ime)?.let { "$inputStarts/$it" }

    val isShowing get() = panel != null

    /** The keyboard service ends: no static reference keeps its panels (and the service) alive. */
    @JvmStatic
    fun release() {
        panel = null
        running = null
    }

    fun show(ime: LatinIME) {
        val settings = Settings.getValues()
        if (!settings.mShowsVoiceInputKey) return      // password and other no-microphone fields: never, whatever sent the key
        val switcher = KeyboardSwitcher.getInstance()
        val root = switcher.inputRoot as? FrameLayout ?: return
        val keys = switcher.mainFrame ?: return
        hide()
        // The last dictation is still being worked out (the keys went away mid-way and came back): show that one
        // working instead of starting a second, so two dictations never overlap and the bird never looks stuck.
        running?.let { r ->
            if (r.busy && r.parent == null) {
                panel = r
                root.addView(r, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, keys.height, Gravity.BOTTOM))
                return
            }
        }
        Updater.maybeCheck(ime)                        // people who only use the keyboard still get app and model updates
        val keep = !settings.mIncognitoModeEnabled
        val editor = box(ime)                          // the box this dictation belongs to
        val app = ime.currentInputEditorInfo?.packageName // the app it is dictated in (a kept one is offered there first)
        lateinit var p: VoicePanel
        p = VoicePanel(
            ime,
            fill = settings.mColors.get(ColorType.MAIN_BACKGROUND),
            ink = settings.mColors.get(ColorType.KEY_TEXT),
            keep = keep,
            type = { text -> deliver(ime, text, keep, editor, app, p) },   // typed into its box, or kept for later
            close = {
                if (panel === p) hide()                // a late finish of an older panel must not close a newer one
                if (running === p && !p.busy) running = null // failed or cancelled: nothing keeps the closed panel alive
            },
        )
        panel = p; running = p                         // before addView: the panel may close itself while being attached
        root.addView(p, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, keys.height, Gravity.BOTTOM))
    }

    /** The voice key's picture: the bird in a melon bubble, like the floating one. */
    fun birdKey(context: Context): Drawable =
        BirdBubbleDrawable((32 * context.resources.displayMetrics.density).toInt(), Brand.MELON, Brand.INK)

    /**
     * The words are ready ([VoicePanel] hands them over also after it left the keys). Into the box the dictation was
     * started in if it is still there (the usual way with the keys up, straight through the connection with them
     * hidden); anywhere else they are kept and offered as a chip ([MynaDictationChip]).
     */
    private fun deliver(ime: LatinIME, text: String, keep: Boolean, editor: String?, app: String?, p: VoicePanel) {
        if (running === p) running = null
        val ic = ime.currentInputConnection
        val way = MynaVoiceRoute.decide(text, editor, box(ime), ic != null, inputOpen, ime.isInputViewShown)
        if (way != MynaVoiceRoute.Way.NOTHING) Log.i(TAG, "voice: result ${way.name.lowercase()} (${text.length} chars)")
        when (way) {
            MynaVoiceRoute.Way.NOTHING -> {}
            MynaVoiceRoute.Way.TYPE -> MynaLearn.type(ime, text, keep)   // types it, then watches for your fixes (not in incognito)
            MynaVoiceRoute.Way.TYPE_HIDDEN -> if (!typeHidden(ime, ic!!, text)) MynaDictationChip.add(ime, text, keep, app)
            MynaVoiceRoute.Way.PEND -> MynaDictationChip.add(ime, text, keep, app)
        }
    }

    /**
     * Types [text] with the keys hidden: straight through the connection, with onDictatedText's spacing. Nothing of
     * the keyboard's own state is touched (it re-reads the box when the keys come back). False if the box refused.
     */
    private fun typeHidden(ime: LatinIME, ic: InputConnection, text: String): Boolean = runCatching {
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()                   // a word left composing stays as it is, the dictation goes after it
            val spaced = MynaVoiceRoute.spaced(ic.getTextBeforeCursor(1, 0), text)
            ic.commitText(spaced, 1).also { if (it) { hiddenText = spaced; hiddenBox = MynaLearn.field(ime) } }
        } finally { ic.endBatchEdit() }
    }.getOrDefault(false)

    /** The last dictation typed with the keys hidden, and its box: when the keys come back right after it, it ends in a phantom space. */
    private var hiddenText: String? = null
    private var hiddenBox: String? = null

    /**
     * From LatinIME.onStartInputView, after the input logic restarted: the keys are back in the box a dictation was just
     * typed into while they were hidden, the cursor right after it. Give it the phantom space onDictatedText leaves, so
     * the next word gets its space ("the. There", not "the.there") and a full stop or comma still goes right after.
     */
    fun onKeysShown(ime: LatinIME) {
        val text = hiddenText ?: return
        hiddenText = null
        if (text.isEmpty() || Character.isWhitespace(text[text.length - 1]) || hiddenBox != MynaLearn.field(ime)) return
        val before = ime.mInputLogic.mConnection.getTextBeforeCursor(text.length, 0) ?: return
        if (before.toString() == text) ime.mInputLogic.setPhantomSpace()
    }

    /** From LatinIME.onStartInput (every one, restarts too): a box can take text, but not one started before. */
    fun onInputStarted() { inputOpen = true; inputStarts++ }

    /** From LatinIME.onFinishInput: the box is done; a dictation finishing later is kept for later instead. */
    fun onInputFinished() { inputOpen = false }

    private const val TAG = "Myna"

    /** Takes the panel away; a dictation in progress stops and is still delivered (only Cancel drops it). Safe to call when it isn't showing. */
    @JvmStatic
    fun hide() {
        val p = panel ?: return
        panel = null
        (p.parent as? ViewGroup)?.removeView(p)
    }
}
