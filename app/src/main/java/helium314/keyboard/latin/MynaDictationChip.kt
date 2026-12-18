// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.databinding.ClipboardSuggestionBinding
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.ToolbarKey
import java.io.File

/**
 * A dictation that finished after its box was gone (the keyboard hid, another box or app took over) waits here and is
 * offered as a chip in the suggestion strip the next time the keys are up in a normal text box: "Insert dictation:
 * <first words>…". Tap types it, the x drops it. Built like the clipboard chip ([ClipboardHistoryManager]), which asks
 * the vault's short-lived "Paste <name>" chip first, then [suggestionView]. Never in password or number boxes. For its
 * first two minutes a dictation is offered only in the app it was made in; later, in another app, the chip says only
 * "Insert dictation", never the words.
 */
object MynaDictationChip {
    private const val TAG = "Myna"
    private const val FILE = "myna_pending_dictation.txt"
    private var store: MynaPendingStore? = null

    private fun store(c: Context): MynaPendingStore =
        store ?: MynaPendingStore(File(c.applicationContext.noBackupFilesDir, FILE)).also { store = it }

    /** The keyboard started: expired dictations are deleted now, not only when a box next asks for one. */
    @JvmStatic
    fun onKeyboardCreated(ime: LatinIME) {
        runCatching { store(ime).prune() }
    }

    /** Keeps [text], dictated in app [pkg], for later (on disk at once, unless [keep] is false: incognito stays in memory). */
    fun add(ime: LatinIME, text: String, keep: Boolean, pkg: String?) {
        store(ime).add(text, keep, pkg)
        Log.i(TAG, "voice: dictation kept for later (${text.length} chars, ${if (keep) "saved" else "memory only"})")
        // the keys are up in some box right now: offer it there at once, unless a word is being typed
        if (ime.isInputViewShown && ime.mInputLogic.composingLength == 0) ime.setNeutralSuggestionStrip()
    }

    private fun offeredIn(editorInfo: EditorInfo?): Boolean {
        val inputType = editorInfo?.inputType ?: InputType.TYPE_NULL
        return !(inputType == InputType.TYPE_NULL || InputTypeUtils.isAnyPasswordInputType(inputType)
            || InputTypeUtils.isNumberInputType(inputType))
    }

    /** A kept dictation is waiting and this box may get its chip (LatinIME then shows the neutral strip, not the word's suggestions). */
    fun isOffered(ime: LatinIME, editorInfo: EditorInfo?): Boolean =
        offeredIn(editorInfo) && store(ime).firstFor(editorInfo?.packageName) != null

    fun suggestionView(ime: LatinIME, editorInfo: EditorInfo?, parent: ViewGroup): View? {
        if (!offeredIn(editorInfo)) return null
        val pkg = editorInfo?.packageName
        val item = store(ime).firstFor(pkg) ?: return null

        val binding = ClipboardSuggestionBinding.inflate(LayoutInflater.from(ime), parent, false)
        val colors = Settings.getValues().mColors
        val textView = binding.clipboardSuggestionText
        val bird = MynaVoice.birdKey(ime)
        bird.setBounds(0, 0, textView.lineHeight, textView.lineHeight)
        textView.setCompoundDrawablesRelative(bird, null, null, null)
        KeyboardTypeface.applyToTextView(textView)
        // the words only in the app they were dictated in (or one not known): elsewhere just the offer
        textView.text = if (store(ime).showsWords(item, pkg)) "Insert dictation: ${MynaVoiceRoute.preview(item.text)}"
            else "Insert dictation"
        textView.setTextColor(colors.get(ColorType.KEY_TEXT))
        textView.setOnClickListener {
            if (!store(ime).remove(item)) return@setOnClickListener   // already typed or dropped (a second tap)
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            MynaLearn.type(ime, item.text, item.keep)
            Log.i(TAG, "voice: kept dictation inserted")
            refresh(ime)
        }

        val closeButton = binding.clipboardSuggestionClose
        closeButton.setImageDrawable(KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
        closeButton.scaleX = 0.8f // same as the clipboard chip
        closeButton.scaleY = 0.8f
        closeButton.contentDescription = "Drop this dictation"
        closeButton.setOnClickListener {
            store(ime).remove(item)
            Log.i(TAG, "voice: kept dictation dropped")
            refresh(ime)
        }
        colors.setColor(closeButton, ColorType.REMOVE_SUGGESTION_ICON)
        colors.setBackground(binding.root, ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)
        return binding.root
    }

    /** The chip goes (or the next kept dictation takes its place). */
    private fun refresh(ime: LatinIME) {
        ime.setNeutralSuggestionStrip()
        ime.mHandler.postResumeSuggestions(false)
    }
}
