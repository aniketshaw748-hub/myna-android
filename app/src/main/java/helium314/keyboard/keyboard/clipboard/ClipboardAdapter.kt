// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.keyboard.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import helium314.keyboard.latin.ClipboardHistoryEntry
import helium314.keyboard.latin.ClipboardHistoryManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

class ClipboardAdapter(
       val clipboardLayoutParams: ClipboardLayoutParams,
       val keyEventListener: OnKeyEventListener,
       // Myna: the panel has a page for text clips and one for pictures (screenshots, copied images); each has its own adapter
       private val images: Boolean = false
) : RecyclerView.Adapter<ClipboardAdapter.ViewHolder>() {

    var clipboardHistoryManager: ClipboardHistoryManager? = null
    /** Myna vault: a long-press shows the panel's menu (pin here / pin to the vault) instead of toggling the pin. */
    var onLongPress: ((id: Long) -> Boolean)? = null

    var pinnedIconResId = 0
    var itemCardColor = 0 // Myna: cards are rounded tiles in the key colour (was the key background drawable)
    var itemTypeFace: Typeface? = null
    var itemTextColor = 0
    var itemTextSize = 0f

    // Myna: this page's clips, in the history's order (pinned first or last, as set); refreshed whenever the history changes
    private var items: List<ClipboardHistoryEntry> = emptyList()
    val entries: List<ClipboardHistoryEntry> get() = items

    @SuppressLint("NotifyDataSetChanged") // the history's positions count both pages, so this page is simply re-read
    fun refresh() {
        val manager = clipboardHistoryManager
        items = if (manager == null) emptyList()
            else (0 until manager.getHistorySize()).mapNotNull { manager.getHistoryEntry(it) }
                .filter { (it.filename != null) == images }
        notifyDataSetChanged()
    }

    fun positionOf(id: Long) = items.indexOfFirst { it.id == id }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = if (images) thumbCell(parent.context)
            else LayoutInflater.from(parent.context).inflate(R.layout.clipboard_entry_key, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.setContent(getItem(position))
    }

    private fun getItem(position: Int) = items.getOrNull(position)

    override fun getItemCount() = items.size

    /** Myna: a square picture cell for the Screenshots grid, with the pin in a small disc at its corner. */
    private fun thumbCell(context: Context): View {
        val dp = context.resources.displayMetrics.density
        return SquareFrame(context).apply {
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(ImageView(context).apply {
                id = R.id.clipboard_entry_image_content
                scaleType = ImageView.ScaleType.CENTER_CROP
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(TextView(context).apply {   // only for a file that is not a picture: its type and label
                id = R.id.clipboard_entry_text_content
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                val pad = (6 * dp).toInt()
                setPadding(pad, pad, pad, pad)
                visibility = View.GONE
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(ImageView(context).apply {
                id = R.id.clipboard_entry_pinned_icon
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(itemCardColor) }
                val pad = (3 * dp).toInt()
                setPadding(pad, pad, pad, pad)
            }, FrameLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt(), Gravity.TOP or Gravity.END).apply {
                val margin = (5 * dp).toInt()
                setMargins(margin, margin, margin, margin)
            })
            clipToOutline = true // the rounded card corners cut the picture too
        }
    }

    private class SquareFrame(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }

    inner class ViewHolder(
            view: View
    ) : RecyclerView.ViewHolder(view), View.OnClickListener, View.OnTouchListener, View.OnLongClickListener {

        private val pinnedIconView: ImageView
        private val contentTextView: TextView
        private val contentImageView: ImageView

        init {
            view.apply {
                setOnClickListener(this@ViewHolder)
                setOnTouchListener(this@ViewHolder)
                setOnLongClickListener(this@ViewHolder)
                background = ClipboardLook.card(context, itemCardColor) // Myna: rounded 14dp, like the menu's tiles
                isHapticFeedbackEnabled = false
            }
            pinnedIconView = view.findViewById<ImageView>(R.id.clipboard_entry_pinned_icon).apply {
                visibility = View.GONE
                setImageResource(pinnedIconResId)
            }
            contentTextView = view.findViewById<TextView>(R.id.clipboard_entry_text_content).apply {
                typeface = itemTypeFace
                setTextColor(itemTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, itemTextSize * 0.8f) // Myna: smaller text, more of each clip shows
                if (!images) maxLines = 2 // Myna: two lines a card (was 4), so more clips fit in the two columns
            }
            contentImageView = view.findViewById(R.id.clipboard_entry_image_content)
            clipboardLayoutParams.setItemProperties(view)
            val colors = Settings.getValues().mColors
            colors.setColor(pinnedIconView, ColorType.CLIPBOARD_PIN)
        }

        fun setContent(historyEntry: ClipboardHistoryEntry?) {
            if (historyEntry == null) return
            itemView.tag = historyEntry.id
            pinnedIconView.visibility = if (historyEntry.isPinned) View.VISIBLE else View.GONE
            if (images) { // Myna: a thumbnail, decoded off the main thread
                itemView.contentDescription = historyEntry.text?.takeIf { it.isNotBlank() } ?: "Picture"
                ClipboardLook.loadThumb(historyEntry, contentImageView, contentTextView)
                return
            }
            if (historyEntry.filename != null) {
                historyEntry.setImageAndDescription(contentImageView, contentTextView)
            } else {
                contentTextView.text = historyEntry.text?.take(1000) // truncate displayed text for performance reasons
            }
            contentImageView.visibility = if (historyEntry.filename != null) View.VISIBLE else View.GONE
            contentTextView.visibility = if (contentTextView.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    keyEventListener.onKeyDown(view.tag as Long)
                    ClipboardLook.press(view, true) // Myna: the card sinks under the finger
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> ClipboardLook.press(view, false)
            }
            return false
        }

        override fun onClick(view: View) {
            keyEventListener.onKeyUp(view.tag as Long)
            // Myna: pasted, and the panel stays: a melon blink says it worked (over a picture, which hides the card)
            if (images) ClipboardLook.flashOver(view) else ClipboardLook.flash(view, itemCardColor)
        }

        override fun onLongClick(view: View): Boolean {
            if (onLongPress?.invoke(view.tag as Long) == true) return true // Myna vault
            clipboardHistoryManager?.toggleClipPinned(view.tag as Long)
            return true
        }
    }
}
