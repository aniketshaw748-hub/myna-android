// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.content.Context
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.Icons

/**
 * Myna: the Vault panel's slim header on the keyboard's top row (design `meme-finder/toprow.png`, third phone): the
 * Vault icon (a safe with a melon dial) and the word "Vault", left of centre. The menu key left of it is ABC (back to
 * the letters) and the bird stays at the right, as while the clipboard is open (SuggestionStripView.showClipboardTabs).
 */
class MynaVaultHeader(context: Context) : LinearLayout(context) {
    private val dp = resources.displayMetrics.density
    private val icon = ImageView(context)
    private val title = TextView(context)
    private var ground = 0

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)
        addView(icon, LayoutParams((22 * dp).toInt(), (22 * dp).toInt()))
        title.text = "Vault"
        Brand.type(title, 650, 15f)
        title.maxLines = 1
        addView(title, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = (8 * dp).toInt() })
        contentDescription = "Vault"
        isClickable = true // a tap on the header must not reach the empty suggestions underneath
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /** The top row's ground and ink (the keyboard theme): the icon set for that ground, the title in ink. */
    fun setColors(ground: Int, ink: Int) {
        title.setTextColor(ink)
        if (ground == this.ground && icon.drawable != null) return
        this.ground = ground
        icon.setImageDrawable(Icons.get(context, com.aniket.voicebubble.R.drawable.ic_myna_vault, Icons.forGround(ground)))
    }
}
