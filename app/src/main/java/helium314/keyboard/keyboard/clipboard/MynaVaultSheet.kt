// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.Icons
import com.aniket.voicebubble.R

/**
 * Myna: a small menu laid over one page of the clipboard panel (a long-press on a clip or a vault tile): a title and
 * a column of pill buttons on a card, the page dimmed behind. Drawn inside the keyboard's own window (a popup window
 * from an input method is fragile). A tap outside the card closes it.
 */
internal object MynaVaultSheet {
    private const val TAG = "myna_vault_sheet"

    @SuppressLint("ClickableViewAccessibility")
    fun show(host: FrameLayout, title: String, actions: List<Pair<String, () -> Unit>>, card: Int, ink: Int,
             titleLines: Int = 1) {
        hide(host)
        val c = host.context
        val dp = c.resources.displayMetrics.density
        val scrim = FrameLayout(c).apply {
            tag = TAG
            setBackgroundColor(ColorUtils.setAlphaComponent(ink, 60))
            isClickable = true
            setOnClickListener { hide(host) }
        }
        val column = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (12 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply { cornerRadius = 18 * dp; setColor(card) }
            isClickable = true   // taps on the card don't close it
            addView(TextView(c).apply {
                text = title
                Brand.type(this, 700, 14f)
                setTextColor(ink)
                maxLines = titleLines; ellipsize = TextUtils.TruncateAt.END
                setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), (8 * dp).toInt())
            })
            for ((label, run) in actions) addView(TextView(c).apply {
                text = label
                Brand.type(this, 650, 14f)
                setTextColor(ClipboardLook.onInk(card, ink))
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = 18 * dp; setColor(ink) }
                isHapticFeedbackEnabled = false; isSoundEffectsEnabled = false
                // Myna's icon for the action, in the look that suits the pill (Icons: never tinted)
                iconFor(label)?.let { res ->
                    val d = Icons.get(c, res, Icons.forGround(ink)).apply { setBounds(0, 0, (18 * dp).toInt(), (18 * dp).toInt()) }
                    setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = (8 * dp).toInt()
                    setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                }
                setOnClickListener { hide(host); run() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (38 * dp).toInt()).apply { topMargin = (6 * dp).toInt() })
        }
        scrim.addView(ScrollView(c).apply { addView(column) },
            FrameLayout.LayoutParams((240 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        host.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** The icon of a menu action, by its words (the menus are built from a few fixed labels). */
    private fun iconFor(label: String): Int? = when {
        label == "Pin here" || label == "Unpin" -> R.drawable.ic_myna_pin
        label == "Pin to vault" -> R.drawable.ic_myna_key
        label == "Type password" -> R.drawable.ic_myna_key
        label == "Type username" -> R.drawable.ic_myna_username
        label == "Show" -> R.drawable.ic_myna_eye
        label == "Open in Myna" -> R.drawable.ic_myna_file
        label == "Share" -> R.drawable.ic_myna_share
        label == "Rename" -> R.drawable.ic_myna_rename
        label.startsWith("Unpin from") -> R.drawable.ic_myna_pin
        label.startsWith("Remove") -> R.drawable.ic_myna_delete
        else -> null
    }

    fun hide(host: FrameLayout): Boolean {
        val v: View = host.findViewWithTag(TAG) ?: return false
        host.removeView(v)
        return true
    }
}
