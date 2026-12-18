// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.clipboard.ClipboardLook
import helium314.keyboard.keyboard.clipboard.MynaVaultAdapter
import helium314.keyboard.keyboard.emoji.MynaEmojiSearch
import helium314.keyboard.keyboard.emoji.MynaGif
import helium314.keyboard.latin.suggestions.MynaEmojiSuggest

/**
 * Myna: what Myna's features drop when Android says memory is short (LatinIME.onTrimMemory / onLowMemory, UI thread).
 * A smaller keyboard process is killed less often on a phone with little free memory, and every kill costs a cold
 * start. Everything dropped here is rebuilt or read back when it is needed again; nothing learned is dropped.
 * The emoji keyword index stays (small, and needed for the first word typed).
 */
object MynaMemory {
    /** [deep]: the process is in the background or memory is very low: the letter table goes too. */
    @JvmStatic
    fun trim(deep: Boolean) {
        runCatching { MynaGif.clearMemory() }                 // GIF preview bytes
        runCatching { ClipboardLook.trimMemory() }            // clipboard picture thumbnails
        runCatching { MynaVaultAdapter.trimMemory() }         // vault thumbnails
        runCatching { MynaEmojiSearch.trimMemory() }          // emoji search's glyph checks
        runCatching { MynaEmojiSuggest.trimMemory() }         // the last sentence's tone
        runCatching { KeyboardSwitcher.getInstance().mynaTrimMemory() } // the emoji grid's recycled cells
        if (deep) runCatching { MynaKeyTargets.onTrimMemory() } // the letter table: read back from its file (~20 ms)
    }
}
