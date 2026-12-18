// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.Icons
import com.aniket.voicebubble.Vault
import com.aniket.voicebubble.VaultIndex
import com.aniket.voicebubble.VaultIndex.Kind
import com.aniket.voicebubble.VaultInsert
import helium314.keyboard.keyboard.clipboard.MynaVaultSections.Entry

/**
 * Myna: the Vault page's list (design B2, "list first"): a small header per kind, then the things themselves in the
 * shape of their kind. Text rows show the words with the name as a quiet label; files a type badge, the name and the
 * size; pictures a grid of thumbnails; passwords their name and username with two labelled targets, User and Password
 * (never the password itself, not in view text and not in content descriptions). Tap = paste; long-press = the item's
 * menu ([onLongPress]); a password asked for in a normal box opens a question right under its row ([onConfirm]).
 */
class MynaVaultAdapter(
    private val onTap: (View, VaultIndex.Item) -> Unit,
    private val onUser: (View, VaultIndex.Item) -> Unit,
    private val onPassword: (View, VaultIndex.Item) -> Unit,
    private val onLongPress: (View, VaultIndex.Item) -> Unit,
    private val onConfirm: (View, String, Boolean) -> Unit,
    /** A document's detail: (row, document, detail index, masked). */
    private val onDetail: (View, VaultIndex.Item, Int, Boolean) -> Unit = { _, _, _, _ -> },
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** The colours, from the keyboard theme (MynaVaultPage.Palette). */
    var palette = MynaVaultPage.Palette.FALLBACK

    var entries: List<Entry> = emptyList()
        private set
    private var previews: Map<String, String> = emptyMap()
    private var confirmId: String? = null

    @SuppressLint("NotifyDataSetChanged")
    fun setEntries(list: List<Entry>, texts: Map<String, String>, asking: String?) {
        entries = list
        previews = texts
        confirmId = asking
        notifyDataSetChanged()
    }

    override fun getItemCount() = entries.size

    override fun getItemViewType(position: Int) = when (val e = entries[position]) {
        is Entry.Header -> HEADER
        is Entry.Confirm -> CONFIRM
        Entry.Hint -> HINT
        is Entry.Detail -> DETAIL
        is Entry.Item -> when (e.item.kind) {
            Kind.TEXT -> TEXT; Kind.FILE -> FILE; Kind.SECRET -> SECRET; Kind.IMAGE -> IMAGE
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = when (viewType) {
        HEADER -> HeaderHolder(MynaVaultPage.header(parent.context, palette))
        HINT -> HintHolder(TextView(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            text = "Tap to paste. Hold for more."
            Brand.type(this, 450, 13f)
            setTextColor(palette.ink)
            val dp = resources.displayMetrics.density
            setPadding((2 * dp).toInt(), (8 * dp).toInt(), 0, 0)
        })
        CONFIRM -> ConfirmHolder(parent.context)
        DETAIL -> DetailHolder(parent.context)
        IMAGE -> PictureHolder(parent.context)
        else -> RowHolder(parent.context, viewType)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val e = entries[position]
        when (holder) {
            is HeaderHolder -> { MynaVaultPage.styleHeader(holder.itemView, palette); MynaVaultPage.bindHeader(holder.itemView, e as Entry.Header) }
            is HintHolder -> (holder.itemView as TextView).setTextColor(palette.ink)
            is RowHolder -> holder.bind(e as Entry.Item)
            is PictureHolder -> holder.bind((e as Entry.Item).item)
            is ConfirmHolder -> holder.bind((e as Entry.Confirm).id)
            is DetailHolder -> holder.bind(e as Entry.Detail)
        }
    }

    private class HeaderHolder(view: View) : RecyclerView.ViewHolder(view)
    private class HintHolder(view: View) : RecyclerView.ViewHolder(view)

    private fun Context.dp(v: Float) = (v * resources.displayMetrics.density)
    private fun Context.px(v: Float) = dp(v).toInt()

    /** A row's background: the kind's card, rounded only at the top of the first row and the foot of the last. */
    private fun rowBackground(c: Context, color: Int, first: Boolean, last: Boolean) = GradientDrawable().apply {
        val r = c.dp(12f)
        val top = if (first) r else 0f
        val bottom = if (last) r else 0f
        cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
        setColor(color)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun pressable(v: View) {
        v.isHapticFeedbackEnabled = false; v.isSoundEffectsEnabled = false
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> ClipboardLook.press(view, true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> ClipboardLook.press(view, false)
            }
            false
        }
    }

    /** The names of vault items are not for screen-reading services that are not accessibility tools (Android 14+). */
    private fun sensitive(v: View) {
        if (Build.VERSION.SDK_INT >= 34) v.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
    }

    // ---- rows: text, file, password ------------------------------------------------------

    private inner class RowHolder(context: Context, val type: Int) : RecyclerView.ViewHolder(FrameLayout(context)) {
        private val line = View(context)
        private val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        private val main = TextView(context)       // the words, the file name, or the password's name
        private val side = TextView(context)       // the text's name, the file's size, or the username (under the name)
        private val badge = ImageView(context)    // the file type's icon (Icons: ic_myna_file_pdf, ...)
        private val names = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        private val user = TextView(context)
        private val password = TextView(context)
        private var item: VaultIndex.Item? = null

        init {
            val card = itemView as FrameLayout
            val h = if (type == SECRET) 52f else 44f
            card.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.px(h))
            for (t in listOf(main, side)) { t.maxLines = 1; t.ellipsize = TextUtils.TruncateAt.END; t.includeFontPadding = false }
            when (type) {
                TEXT -> {
                    Brand.type(main, 400, 15f); Brand.type(side, 450, 13f)
                    side.maxWidth = context.px(96f)
                    row.setPadding(context.px(12f), 0, context.px(12f), 0)
                    row.addView(main, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.px(12f) })
                    row.addView(side, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                FILE -> {
                    badge.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    Brand.type(main, 650, 14f); Brand.type(side, 450, 13f)
                    side.fontFeatureSettings = "tnum"
                    row.setPadding(context.px(12f), 0, context.px(12f), 0)
                    row.addView(badge, LinearLayout.LayoutParams(context.px(24f), context.px(24f)).apply { marginEnd = context.px(12f) })
                    row.addView(main, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.px(12f) })
                    row.addView(side, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                else -> {   // a password: never its value, only its name and username
                    Brand.type(main, 650, 14f); Brand.type(side, 450, 13f)
                    names.addView(main); names.addView(side)
                    row.setPadding(context.px(12f), 0, context.px(6f), 0)
                    row.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.px(6f) })
                    for ((b, label) in listOf(user to "User", password to "Password")) {
                        b.text = label
                        Brand.type(b, 650, 13f)
                        b.gravity = Gravity.CENTER
                        b.includeFontPadding = false
                        b.compoundDrawablePadding = context.px(5f)
                        b.minWidth = context.px(44f)
                        b.setPadding(context.px(10f), 0, context.px(10f), 0)
                        // the icon is there from the start, so the row is measured with it (bind only tints it)
                        val glyph = MynaVaultGlyph(if (b === user) MynaVaultGlyph.USER else MynaVaultGlyph.KEY, palette.ink, context.dp(1f), 16f)
                        glyph.setBounds(0, 0, context.px(16f), context.px(16f))
                        b.setCompoundDrawables(glyph, null, null, null)
                        pressable(b)
                        sensitive(b)
                        row.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.px(40f)).apply {
                            if (b === user) marginEnd = context.px(6f)
                        })
                    }
                    user.setOnClickListener { v -> item?.let { onUser(v, it) } }
                    password.setOnClickListener { v -> item?.let { onPassword(v, it) } }
                }
            }
            card.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            card.addView(line, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.px(1f).coerceAtLeast(1), Gravity.TOP))
            pressable(card)
            sensitive(card)
            card.setOnClickListener { v -> item?.let { onTap(v, it) } }
            card.setOnLongClickListener { v -> item?.let { onLongPress(v, it) }; true }
        }

        fun bind(e: Entry.Item) {
            val it = e.item
            item = it
            val p = palette
            val c = itemView.context
            val asking = type == SECRET && it.id == confirmId
            itemView.background = rowBackground(c, if (asking) p.fn else p.card, e.first, e.last && !asking)
            (itemView.layoutParams as RecyclerView.LayoutParams).bottomMargin = if (e.last) c.px(4f) else 0
            line.visibility = if (e.first) View.GONE else View.VISIBLE
            line.setBackgroundColor(p.line)
            main.setTextColor(p.ink); side.setTextColor(p.muted)
            when (type) {
                TEXT -> {
                    main.text = previews[it.id] ?: it.label
                    side.text = it.label
                    side.visibility = if (previews[it.id] != null) View.VISIBLE else View.GONE
                    itemView.contentDescription = "Paste ${it.label}"
                }
                FILE -> {
                    badge.setImageDrawable(Icons.get(c, Icons.fileType(it.mime), Icons.forGround(p.bg)))
                    main.text = it.label
                    side.text = MynaVaultSections.size(it.size)
                    itemView.contentDescription = "Paste ${it.label}"
                }
                else -> {
                    main.text = it.label
                    side.text = it.username
                    side.visibility = if (it.username.isEmpty()) View.GONE else View.VISIBLE
                    user.visibility = side.visibility
                    // in a password box the Password target is the job: ink; elsewhere both are quiet
                    val strong = p.passwordBox && !asking
                    for (b in listOf(user, password)) {
                        val fill = when { asking -> p.card; b === password && strong -> p.ink; else -> p.fn }
                        val text = if (b === password && strong) p.card else p.ink
                        b.background = GradientDrawable().apply { cornerRadius = c.dp(10f); setColor(fill) }
                        b.setTextColor(text)
                        (b.compoundDrawables[0] as? MynaVaultGlyph)?.tint(text)
                    }
                    user.contentDescription = "Type username for ${it.label}"
                    password.contentDescription = "Type password for ${it.label}"
                    itemView.contentDescription = "${it.label}, password"
                }
            }
        }
    }

    // ---- a document's detail ----------------------------------------------------------------

    /** A pinned document's detail: the value (hidden behind "Ask before pasting" until unlocked; an Aadhaar number
     *  masked), the document and the detail's name, and for an Aadhaar number a Masked target. */
    private inner class DetailHolder(context: Context) : RecyclerView.ViewHolder(FrameLayout(context)) {
        private val line = View(context)
        private val main = TextView(context)
        private val side = TextView(context)
        private val masked = TextView(context)
        private var entry: Entry.Detail? = null

        init {
            val card = itemView as FrameLayout
            card.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.px(44f))
            for (t in listOf(main, side)) { t.maxLines = 1; t.ellipsize = TextUtils.TruncateAt.END; t.includeFontPadding = false }
            Brand.type(main, 400, 15f); main.fontFeatureSettings = "tnum"; Brand.type(side, 450, 13f)
            side.maxWidth = context.px(120f)
            masked.text = "Masked"
            Brand.type(masked, 650, 13f)
            masked.gravity = Gravity.CENTER
            masked.setPadding(context.px(10f), 0, context.px(10f), 0)
            masked.minWidth = context.px(44f)
            pressable(masked)
            masked.setOnClickListener { v -> entry?.let { onDetail(v, it.item, it.index, true) } }
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.setPadding(context.px(12f), 0, context.px(6f), 0)
            row.addView(main, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.px(10f) })
            row.addView(side, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = context.px(6f) })
            row.addView(masked, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.px(40f)))
            card.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            card.addView(line, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.px(1f).coerceAtLeast(1), Gravity.TOP))
            pressable(card)
            sensitive(card)
            card.setOnClickListener { v -> entry?.let { onDetail(v, it.item, it.index, false) } }
        }

        fun bind(e: Entry.Detail) {
            entry = e
            val p = palette
            val c = itemView.context
            val d = e.item.details[e.index]
            itemView.background = rowBackground(c, p.card, e.first, e.last)
            (itemView.layoutParams as RecyclerView.LayoutParams).bottomMargin = if (e.last) c.px(4f) else 0
            line.visibility = if (e.first) View.GONE else View.VISIBLE
            line.setBackgroundColor(p.line)
            val mask = d.masked ?: com.aniket.voicebubble.VaultCategory.maskAadhaar(d.value)
                ?.takeIf { com.aniket.voicebubble.VaultCategory.isAadhaar(d.label, d.value, e.item.label) }
            // a gated item's value is never shown here, unlocked or not (its list entry doesn't even hold it)
            val open = !e.item.askPaste
            main.text = when { open -> d.value; mask != null -> mask; else -> "Locked · tap to unlock" }
            side.text = listOf(e.item.label, d.label).filter { it.isNotEmpty() }.joinToString(" · ")
            main.setTextColor(p.ink); side.setTextColor(p.muted)
            masked.visibility = if (mask != null) View.VISIBLE else View.GONE
            masked.setTextColor(p.ink)
            masked.background = GradientDrawable().apply { cornerRadius = c.dp(10f); setColor(p.fn) }
            masked.contentDescription = "Paste ${d.label.ifEmpty { "it" }} masked"
            itemView.contentDescription = "Paste ${e.item.label} ${d.label}"
        }
    }

    // ---- the question under a password asked for in a normal box -------------------------

    private inner class ConfirmHolder(context: Context) : RecyclerView.ViewHolder(LinearLayout(context)) {
        private val text = TextView(context)
        private val cancel = TextView(context)
        private val type = TextView(context)
        private var id: String? = null

        init {
            val box = itemView as LinearLayout
            box.orientation = LinearLayout.VERTICAL
            box.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            box.setPadding(context.px(12f), context.px(8f), context.px(12f), context.px(10f))
            text.text = helium314.keyboard.latin.MynaVault.CONFIRM_VISIBLE
            Brand.type(text, 450, 14f)
            box.addView(text)
            val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
            for ((b, label) in listOf(cancel to "Cancel", type to "Type it")) {
                b.text = label
                Brand.type(b, 650, 14f)
                b.gravity = Gravity.CENTER
                b.minWidth = context.px(88f)
                b.setPadding(context.px(16f), 0, context.px(16f), 0)
                pressable(b)
                buttons.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.px(40f)).apply {
                    if (b === cancel) marginEnd = context.px(8f)
                })
            }
            box.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.px(8f)
            })
            cancel.setOnClickListener { v -> id?.let { onConfirm(v, it, false) } }
            type.setOnClickListener { v -> id?.let { onConfirm(v, it, true) } }
        }

        fun bind(itemId: String) {
            id = itemId
            val p = palette
            val c = itemView.context
            itemView.background = rowBackground(c, p.fn, first = false, last = true)
            (itemView.layoutParams as RecyclerView.LayoutParams).bottomMargin = c.px(4f)
            text.setTextColor(p.ink)
            cancel.setTextColor(p.ink)
            // Cancel is the safe answer: the one ringed, and where focus goes first
            cancel.background = GradientDrawable().apply { cornerRadius = c.dp(20f); setColor(p.card); setStroke(c.px(2f), p.ink) }
            type.setTextColor(p.card)
            type.background = GradientDrawable().apply { cornerRadius = c.dp(20f); setColor(p.ink) }
        }
    }

    // ---- pictures --------------------------------------------------------------------------

    private inner class PictureHolder(context: Context) : RecyclerView.ViewHolder(FrameLayout(context)) {
        private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val name = TextView(context)
        private var item: VaultIndex.Item? = null

        init {
            val cell = itemView as FrameLayout
            cell.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.px(CELL_HEIGHT_DP))
            cell.clipToOutline = true
            cell.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            name.maxLines = 1; name.ellipsize = TextUtils.TruncateAt.END
            Brand.type(name, 650, 13f)
            name.setTextColor(Color.rgb(255, 254, 251))
            name.setPadding(context.px(6f), context.px(10f), context.px(6f), context.px(3f))
            name.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(0, 20, 16, 14), Color.argb(184, 20, 16, 14)))
            cell.addView(name, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            pressable(cell)
            sensitive(cell)
            cell.setOnClickListener { v -> item?.let { onTap(v, it) } }
            cell.setOnLongClickListener { v -> item?.let { onLongPress(v, it) }; true }
        }

        fun bind(it: VaultIndex.Item) {
            item = it
            val c = itemView.context
            itemView.background = GradientDrawable().apply { cornerRadius = c.dp(10f); setColor(palette.card) }
            name.text = it.label
            itemView.contentDescription = "Paste ${it.label}"
            loadThumb(it, image, c.px(THUMB_WIDTH_DP), c.px(CELL_HEIGHT_DP))
        }
    }

    /**
     * The picture's stored thumbnail, decoded on [ClipboardLook.worker] at about the cell's size and kept in a small
     * cache ([trimMemory] empties it); a glyph until then, and for a picture without a thumbnail.
     */
    private fun loadThumb(it: VaultIndex.Item, view: ImageView, w: Int, h: Int) {
        view.tag = it.id
        // Myna (REVIEW-4 M4): a gated picture shows its kind's icon and name only, always; its thumbnail is never
        // decrypted for the keyboard nor kept in this cache (dropped here in case the gate was switched on since)
        if (it.askPaste) { thumbs.remove(it.id); glyph(view); return }
        thumbs.get(it.id)?.let { b -> view.scaleType = ImageView.ScaleType.CENTER_CROP; view.setImageBitmap(b); return }
        glyph(view)
        val vault = Vault.get(view.context)
        val id = it.id
        ClipboardLook.worker.execute {
            // decrypted into memory only; nothing for an item behind "Ask before pasting" (VaultStore.thumbForKeyboard)
            val b = vault.thumbForKeyboard(id, w, h)
            view.post {
                if (view.tag != id || b == null) return@post
                if (Vault.get(view.context).item(id)?.askPaste != false) return@post   // gated meanwhile, or gone
                thumbs.put(id, b)
                view.scaleType = ImageView.ScaleType.CENTER_CROP
                view.setImageBitmap(b)
            }
        }
    }

    private fun glyph(view: ImageView) {
        view.scaleType = ImageView.ScaleType.CENTER
        view.setImageDrawable(Icons.get(view.context, Icons.kind(Kind.IMAGE), Icons.forGround(palette.bg)))
    }

    companion object {
        private const val HEADER = 0
        private const val TEXT = 1
        private const val FILE = 2
        private const val SECRET = 3
        private const val IMAGE = 4
        private const val CONFIRM = 5
        private const val HINT = 6
        private const val DETAIL = 7
        const val CELL_HEIGHT_DP = 56f
        private const val THUMB_WIDTH_DP = 100f   // a 4-column cell on a wide phone is ~84dp: a little to spare

        private val thumbs = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }

        init {
            // the Vault locking empties it too (it never holds a gated picture; this is for good measure)
            com.aniket.voicebubble.VaultSession.onLock { thumbs.evictAll() }
        }

        /** Tests: whether a thumbnail of [id] is held in the keyboard's cache. */
        @JvmStatic
        fun cachedThumb(id: String): Boolean = thumbs.get(id) != null

        /** Memory is short (MynaMemory): the thumbnails go; they are decoded again when shown. */
        @JvmStatic
        fun trimMemory() = thumbs.evictAll()

    }
}
