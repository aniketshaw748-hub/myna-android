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
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

/**
 * The bird key. Tapping it covers the keys with Myna's [VoicePanel] (talk, then the words are typed).
 * Long-pressing it opens the clipboard panel on its Dictations page ([MynaClipboard]).
 */
object MynaVoice {
    private var panel: VoicePanel? = null

    val isShowing get() = panel != null

    fun show(ime: LatinIME) {
        val settings = Settings.getValues()
        if (!settings.mShowsVoiceInputKey) return      // password and other no-microphone fields: never, whatever sent the key
        val switcher = KeyboardSwitcher.getInstance()
        val root = switcher.inputRoot as? FrameLayout ?: return
        val keys = switcher.mainFrame ?: return
        hide()
        Updater.maybeCheck(ime)                        // people who only use the keyboard still get app and model updates
        val keep = !settings.mIncognitoModeEnabled
        lateinit var p: VoicePanel
        p = VoicePanel(
            ime,
            fill = settings.mColors.get(ColorType.MAIN_BACKGROUND),
            ink = settings.mColors.get(ColorType.KEY_TEXT),
            keep = keep,
            type = { text -> MynaLearn.type(ime, text, keep) },   // types it, then watches for your fixes (not in incognito)
            close = { if (panel === p) hide() },       // a late finish of an older panel must not close a newer one
        )
        panel = p                                      // before addView: the panel may close itself while being attached
        root.addView(p, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, keys.height, Gravity.BOTTOM))
    }

    /** The voice key's picture: the bird in a melon bubble, like the floating one. */
    fun birdKey(context: Context): Drawable =
        BirdBubbleDrawable((32 * context.resources.displayMetrics.density).toInt(), Brand.MELON, Brand.INK)

    /** Takes the panel away (and drops a dictation in progress). Safe to call when it isn't showing. */
    @JvmStatic
    fun hide() {
        val p = panel ?: return
        panel = null
        (p.parent as? ViewGroup)?.removeView(p)
    }
}
