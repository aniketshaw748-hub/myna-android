// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.clipboard.ClipboardHistoryView
import helium314.keyboard.latin.settings.Settings

/**
 * Recent dictations live in the clipboard panel, as its Dictations page. The bird key's long-press and the menu's
 * "Recent" tile open the panel right on that page, or move it there when it is already open.
 */
object MynaClipboard {
    @JvmStatic
    fun showDictations() {
        if (!Settings.getValues().mShowsVoiceInputKey) return // password and other no-microphone fields: no Dictations page
        MynaVoice.hide()                                       // both cover the keys, and so the panel
        MynaMenu.hide()
        val switcher = KeyboardSwitcher.getInstance()
        val open = if (switcher.isShowingClipboardHistory) switcher.visibleKeyboardView as? ClipboardHistoryView else null
        if (open != null) {
            open.showPage(ClipboardHistoryView.Page.DICTATIONS)
        } else {
            ClipboardHistoryView.requestedPage = ClipboardHistoryView.Page.DICTATIONS
            switcher.setClipboardKeyboard()
        }
    }
}
