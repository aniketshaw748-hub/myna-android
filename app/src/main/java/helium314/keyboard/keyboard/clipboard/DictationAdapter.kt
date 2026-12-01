// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * Myna: the clipboard's Dictations page, your last dictations newest first, in two columns, two lines each. Tapping one hands its
 * text to [onPick] (which types it; the panel stays open). Cards look like the text clips beside them.
 */
class DictationAdapter(
    private val onPick: (view: View, text: String) -> Unit
) : RecyclerView.Adapter<DictationAdapter.ViewHolder>() {

    var itemCardColor = 0
    var itemTypeFace: Typeface? = null
    var itemTextColor = 0
    var itemTextSize = 0f
    /** Sets a card's margins, so the gaps match the clip cards' (ClipboardLayoutParams.setItemProperties). */
    var layoutItem: ((View) -> Unit)? = null

    var items: List<String> = emptyList()
        @SuppressLint("NotifyDataSetChanged") // a whole new list each time, read from the history file
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val dp = parent.resources.displayMetrics.density
        val view = TextView(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            layoutItem?.invoke(this)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            // the text clip card's insets (clipboard_entry_key.xml), so both pages' cards are the same size
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            background = ClipboardLook.card(context, itemCardColor)
            setTextColor(itemTextColor)
            itemTypeFace?.let { typeface = it }
            if (itemTextSize > 0f) setTextSize(TypedValue.COMPLEX_UNIT_PX, itemTextSize * 0.8f) // same size as the text clips
            isHapticFeedbackEnabled = false // the keyboard's own feedback is played on a tap
            isSoundEffectsEnabled = false
        }
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.textView.text = items[position].take(400) // two lines show; the whole text is typed
    }

    @SuppressLint("ClickableViewAccessibility") // the touch listener only adds the press look; the click listener does the work
    inner class ViewHolder(val textView: TextView) : RecyclerView.ViewHolder(textView) {
        init {
            textView.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) onPick(textView, items[position])
            }
            textView.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> ClipboardLook.press(v, true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> ClipboardLook.press(v, false)
                }
                false
            }
        }
    }
}
