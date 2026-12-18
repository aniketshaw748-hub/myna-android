// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.Icons
import com.aniket.voicebubble.R
import com.aniket.voicebubble.VaultIndex
import com.aniket.voicebubble.VaultIndex.Kind
import helium314.keyboard.keyboard.clipboard.MynaVaultSections.Entry

/**
 * Myna: the clipboard panel's Vault page (design B2, `design/gboard-parity/vault-redesign/B2-NOTES.md`).
 *
 *     | rail |  Text 3                       (sticky header)
 *     | [T3] |  kabir@okbank      UPI id
 *     |  P4  |  Pictures 4
 *     |  F2  |  [pic][pic][pic][pic]
 *     |  +   |
 *
 * A 44dp rail on the left jumps to a kind and shows which one is in view (with the counts); Add opens the app's Vault
 * tab. The rail and rows use Myna's icons (com.aniket.voicebubble.Icons: the kinds on coloured tiles), coloured by the
 * theme overlay that matches the keyboard look (Icons.forGround), never tinted; HeliBoard's own icons are untouched. The list ([MynaVaultAdapter]) is grouped by kind, in the order the box asks for ([MynaVaultSections.order]).
 * Empty, the page shows how to pin something and Add, and no rail. Long-press menus are laid over this page
 * ([MynaVaultSheet], which uses it as its host).
 */
class MynaVaultPage @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

    /** The colours, from the keyboard theme; [passwordBox]: the box the keys type into is a password field. */
    data class Palette(val bg: Int, val card: Int, val fn: Int, val ink: Int, val muted: Int, val line: Int,
                       val primary: Int, val onPrimary: Int, val stickyBg: Int, val passwordBox: Boolean) {
        companion object {
            /**
             * From the keyboard theme's colours: the ground [fill], the letter keys [key], the function keys [fn], the
             * text [ink]. Cards and the function colour step towards the ink where a theme draws them like the ground.
             */
            fun of(fill: Int, key: Int, fn: Int, ink: Int, passwordBox: Boolean): Palette {
                val card = ClipboardLook.visibleOn(fill, key, ink)
                val opaque = Color.alpha(fill) == 255
                // melon on a melon ground would vanish (myna_melon): the main button turns ink there
                val melonOnFill = opaque && Math.abs(Color.luminance(Brand.MELON) - Color.luminance(fill)) < 0.1f
                val primary = if (melonOnFill) ink else Brand.MELON
                return Palette(
                    bg = if (opaque) fill else ClipboardLook.onInk(fill, ink), card = card,
                    fn = ClipboardLook.visibleOn(fill, fn, ink), ink = ink,
                    muted = androidx.core.graphics.ColorUtils.blendARGB(card, ink, 0.72f),
                    line = androidx.core.graphics.ColorUtils.blendARGB(card, ink, 0.1f),
                    primary = primary, onPrimary = if (primary == Brand.MELON) Brand.INK else card,
                    stickyBg = if (opaque) fill else Color.TRANSPARENT, passwordBox = passwordBox)
            }

            /** Myna light, until the panel hands in the theme's own. */
            val FALLBACK = Palette(Color.rgb(238, 232, 220), Color.rgb(255, 254, 251), Color.rgb(224, 215, 198), Brand.INK,
                Color.rgb(98, 90, 83), Color.rgb(230, 223, 210), Brand.MELON, Brand.INK, Color.rgb(238, 232, 220), false)
        }
    }

    var onAdd: ((View) -> Unit)? = null
    /** The keyboard's own key feedback (sound and vibration as set), for the rail. */
    var feedback: ((View) -> Unit)? = null
    var palette = Palette.FALLBACK
        private set

    private val dp = resources.displayMetrics.density
    private val rail = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val listFrame = FrameLayout(context)
    val list = RecyclerView(context)
    private val sticky = StickyHeader()
    private val empty = ScrollView(context)
    private val content = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private var adapter: MynaVaultAdapter? = null
    private val layout = GridLayoutManager(context, 4)
    private var railKinds: List<Kind> = emptyList()
    private var highlighted: Kind? = null
    private var loaded = false

    init {
        list.layoutManager = layout
        list.clipToPadding = false
        list.setPadding(0, 0, px(8f), px(8f))
        list.isVerticalScrollBarEnabled = false
        list.overScrollMode = OVER_SCROLL_NEVER
        layout.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = MynaVaultSections.spanSize(adapter?.entries?.getOrNull(position), layout.spanCount)
        }
        list.addItemDecoration(PictureGaps())
        list.addItemDecoration(sticky)
        sticky.colors(palette)
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = onListMoved()
        })
        listFrame.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        rail.setPadding(px(4f), px(RAIL_PAD_DP), 0, px(RAIL_PAD_DP))
        content.addView(rail, LinearLayout.LayoutParams(px(RAIL_DP), LayoutParams.MATCH_PARENT))
        content.addView(listFrame, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = px(4f) })
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        empty.isVerticalScrollBarEnabled = false
        addView(empty, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        content.visibility = INVISIBLE
        empty.visibility = GONE
    }

    private fun px(v: Float) = (v * dp).toInt()

    fun attach(a: MynaVaultAdapter?) {
        adapter = a
        // the panel sets the palette before it attaches the adapter: hand it on, or a new panel's rows keep the
        // fallback colours and never ink the Password target in a password box (QA-device-3)
        a?.palette = palette
        list.adapter = a
    }

    fun setPalette(p: Palette) {
        palette = p
        adapter?.palette = p
        sticky.colors(p)
        list.invalidate()
    }

    /**
     * The page for [items] (from the index, read off the main thread) with [texts] (the words of the text items,
     * also read off it), ordered for [passwordBox]; [asking] is the password whose question is open.
     */
    fun show(items: List<VaultIndex.Item>, texts: Map<String, String>, asking: String?) {
        loaded = true
        val a = adapter ?: return
        val entries = MynaVaultSections.build(items, palette.passwordBox, asking)
        updateColumns()
        a.setEntries(entries, texts, asking)
        if (items.isEmpty()) {
            content.visibility = INVISIBLE
            if (empty.childCount == 0 || empty.tag != palette) buildEmpty()
            empty.visibility = VISIBLE
            return
        }
        empty.visibility = GONE
        content.visibility = VISIBLE
        buildRail(MynaVaultSections.kinds(items, palette.passwordBox), items)
        list.post { onListMoved() }
    }

    /** Before the first load: nothing (not a flash of the empty state). */
    fun reset() {
        loaded = false
        content.visibility = INVISIBLE
        empty.visibility = GONE
        list.scrollToPosition(0)
    }

    /** Brings [position] to the top of the list (a rail tap; the question under a password). */
    fun scrollTo(position: Int) {
        layout.scrollToPositionWithOffset(position, 0)
        list.post { onListMoved() }
    }

    /** Brings [position] into view, moving as little as possible (the question under a password). */
    fun reveal(position: Int) {
        list.post { list.smoothScrollToPosition(position); list.postDelayed({ onListMoved() }, 300) }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateColumns()
        sizeRail(h)
    }

    private fun updateColumns() {
        val width = if (width > 0) width else resources.displayMetrics.widthPixels
        val listDp = (width - px(RAIL_DP) - px(4f) - px(8f)) / dp
        val cols = MynaVaultSections.columns(listDp)
        if (layout.spanCount != cols) layout.spanCount = cols
    }

    // ---- the rail --------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun buildRail(kinds: List<Kind>, items: List<VaultIndex.Item>) {
        railKinds = kinds
        rail.removeAllViews()
        for (k in kinds) {
            val n = MynaVaultSections.count(items, k)   // Myna: the same number as the section's header
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                tag = k
                contentDescription = "${MynaVaultSections.title(k)}, $n"
                isHapticFeedbackEnabled = false; isSoundEffectsEnabled = false
                setOnClickListener { v ->
                    feedback?.invoke(v)
                    adapter?.entries?.let { e -> MynaVaultSections.starts(e)[k]?.let { scrollTo(it) } }
                }
            }
            cell.addView(ImageView(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO },
                LinearLayout.LayoutParams(px(22f), px(22f)))
            cell.addView(TextView(context).apply {
                text = n.toString()
                Brand.type(this, 650, 13f)
                fontFeatureSettings = "tnum"
                includeFontPadding = false
                gravity = Gravity.CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            rail.addView(cell, LinearLayout.LayoutParams(px(40f), px(RAIL_ITEM_DP)).apply { bottomMargin = px(RAIL_GAP_DP) })
        }
        rail.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        rail.addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageDrawable(Icons.get(context, R.drawable.ic_myna_add, Icons.forGround(palette.fn)))
            background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(palette.fn) }
            contentDescription = "Add to vault"
            isHapticFeedbackEnabled = false; isSoundEffectsEnabled = false
            setOnClickListener { v -> onAdd?.invoke(v) }
        }, LinearLayout.LayoutParams(px(40f), px(RAIL_ITEM_DP)))
        highlighted = null
        sizeRail(height)
        highlight(kinds.firstOrNull())
    }

    /** On a short keyboard the rail's cells shrink a little rather than push Add out of the page. */
    private fun sizeRail(h: Int) {
        if (h <= 0 || rail.childCount == 0) return
        val cells = railKinds.size + 1
        val room = h - 2 * px(RAIL_PAD_DP) - railKinds.size * px(RAIL_GAP_DP)
        val each = minOf(px(RAIL_ITEM_DP), room / cells).coerceAtLeast(px(32f))
        for (i in 0 until rail.childCount) {
            val v = rail.getChildAt(i)
            val lp = v.layoutParams as LinearLayout.LayoutParams
            if (lp.weight > 0f || lp.height == each) continue
            lp.height = each
            v.layoutParams = lp
        }
    }

    private fun highlight(kind: Kind?) {
        if (kind == highlighted && kind != null) return
        highlighted = kind
        val p = palette
        for (i in 0 until rail.childCount) {
            val cell = rail.getChildAt(i) as? LinearLayout ?: continue
            val k = cell.tag as? Kind ?: continue
            val on = k == kind
            // the kinds' own icons (Icons: ink with one melon detail, never tinted); the one in view on an ink pill, its
            // glyph drawn in the look that suits the pill (oat with the melon detail on a dark pill)
            val ink = if (on) p.bg.takeIf { Color.alpha(it) == 255 } ?: ClipboardLook.onInk(p.bg, p.ink) else p.ink
            cell.background = if (on) GradientDrawable().apply { cornerRadius = 12 * dp; setColor(p.ink) } else null
            (cell.getChildAt(0) as ImageView).setImageDrawable(Icons.get(context, Icons.kind(k), Icons.forGround(if (on) p.ink else p.bg)))
            (cell.getChildAt(1) as TextView).setTextColor(ink)
            cell.isSelected = on    // TalkBack says "selected"
        }
    }

    /** The list moved: the rail follows (the sticky header is drawn with the list, [StickyHeader]). */
    private fun onListMoved() {
        val entries = adapter?.entries ?: return
        val first = layout.findFirstVisibleItemPosition()
        if (entries.isEmpty() || first < 0) return
        highlight(MynaVaultSections.inView(entries, first, layout.findLastVisibleItemPosition(), atEnd = !list.canScrollVertically(1)))
    }

    /**
     * The header of the section at the top of the list, drawn over it as the list draws (so it is never out of step
     * with the rows), pushed up by the next section's header as that one arrives. Not drawn over a background image
     * (it needs a solid ground to cover the rows).
     */
    private inner class StickyHeader : RecyclerView.ItemDecoration() {
        private val ground = android.graphics.Paint()
        private val bold = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            typeface = resources.getFont(com.aniket.voicebubble.R.font.bricolage)   // as Brand.type sets it on text views
            fontVariationSettings = "'wght' 700, 'opsz' 13"
            textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
        }
        private val plain = android.graphics.Paint(bold).apply { fontVariationSettings = "'wght' 450, 'opsz' 13"; fontFeatureSettings = "tnum" }

        fun colors(p: Palette) { ground.color = p.stickyBg; bold.color = p.ink; plain.color = p.ink }

        override fun onDrawOver(c: android.graphics.Canvas, parent: RecyclerView, state: RecyclerView.State) {
            val entries = adapter?.entries ?: return
            if (entries.isEmpty() || Color.alpha(ground.color) != 255 || parent.childCount == 0) return
            val top = parent.getChildAt(0)
            val first = parent.getChildAdapterPosition(top)
            if (first < 0) return
            val head = MynaVaultSections.headerFor(entries, first) ?: return
            if (first == entries.indexOf(head) && top.top >= 0) return   // the real header is in place
            val h = px(HEADER_DP).toFloat()
            var y = 0f
            for (i in 1 until parent.childCount) {                      // the next header pushes this one up
                val v = parent.getChildAt(i)
                if (entries.getOrNull(parent.getChildAdapterPosition(v)) is Entry.Header) { if (v.top < h) y = v.top - h; break }
            }
            val right = (parent.width - parent.paddingRight).toFloat()
            c.drawRect(0f, y, right, y + h, ground)
            val title = MynaVaultSections.title(head.kind)
            val baseline = y + h / 2 - (bold.descent() + bold.ascent()) / 2
            val x = 2 * dp
            c.drawText(title, x, baseline, bold)
            c.drawText(head.count.toString(), x + bold.measureText(title) + 6 * dp, baseline, plain)
            val kind = MynaVaultSections.inView(entries, layout.findFirstVisibleItemPosition(), layout.findLastVisibleItemPosition(),
                atEnd = !parent.canScrollVertically(1))
            if (kind != highlighted) parent.post { highlight(kind) }
        }
    }

    /** 6dp between pictures; the grid fills the list's width. */
    private inner class PictureGaps : RecyclerView.ItemDecoration() {
        override fun getItemOffsets(out: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
            val position = parent.getChildAdapterPosition(view)
            val e = adapter?.entries?.getOrNull(position) as? Entry.Item ?: return
            if (e.item.kind != Kind.IMAGE) return
            val n = layout.spanCount
            val col = (view.layoutParams as GridLayoutManager.LayoutParams).spanIndex
            val gap = px(6f)
            out.left = col * gap / n
            out.right = gap - (col + 1) * gap / n
            out.bottom = gap
        }
    }

    // ---- the empty page --------------------------------------------------------------------

    /** What goes here and how, in one glance: a held clip, its menu with Pin to vault; one line; Add. */
    private fun buildEmpty() {
        val p = palette
        empty.removeAllViews()
        empty.tag = p
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16f), px(12f), px(16f), px(12f))
        }
        col.addView(TextView(context).apply {
            text = "Pin what you paste often"
            Brand.type(this, 700, 18f)
            setTextColor(p.ink)
        })
        val how = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "Hold a clip or a screenshot, then pick Pin to vault"
        }
        val clip = FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(p.card); setStroke(px(2f), p.ink) }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        clip.addView(TextView(context).apply {
            text = "kabir@okbank"
            Brand.type(this, 400, 14f)
            setTextColor(p.ink)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL).apply {
            marginStart = px(12f); marginEnd = px(40f)
        })
        clip.addView(View(context).apply {   // the finger holding it
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(p.ink, 64)) }
        }, LayoutParams(px(22f), px(22f), Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = px(11f) })
        how.addView(clip, LinearLayout.LayoutParams(0, px(44f), 1f))
        how.addView(ImageView(context).apply {
            setImageDrawable(MynaVaultGlyph(MynaVaultGlyph.ARROW, androidx.core.graphics.ColorUtils.setAlphaComponent(p.ink, 180), dp, 20f))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(20f), px(20f)).apply { marginStart = px(10f); marginEnd = px(10f) })
        val menu = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(6f), px(6f), px(6f), px(6f))
            background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(p.card) }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        for ((label, on) in listOf("Pin here" to false, "Pin to vault" to true)) menu.addView(TextView(context).apply {
            text = label
            Brand.type(this, 650, 13f)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12f), 0, px(12f), 0)
            setTextColor(if (on) p.card else p.ink)
            background = GradientDrawable().apply { cornerRadius = 14 * dp; setColor(if (on) p.ink else p.fn) }
            if (on) {
                val g = Icons.get(context, Icons.kind(Kind.SECRET), Icons.forGround(p.ink)).apply { setBounds(0, 0, px(16f), px(16f)) }
                setCompoundDrawables(g, null, null, null); compoundDrawablePadding = px(6f)
            }
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(28f)).apply { if (on) topMargin = px(4f) })
        how.addView(menu, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        col.addView(how, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(10f) })
        col.addView(TextView(context).apply {
            text = "Hold a clip or a screenshot in Text or Shots. Passwords are locked and never shown."
            Brand.type(this, 450, 14f)
            setTextColor(p.ink)
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(10f) })
        col.addView(TextView(context).apply {
            text = "Add to vault"
            Brand.type(this, 650, 14f)
            setTextColor(p.onPrimary)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16f), 0, px(18f), 0)
            val g = MynaVaultGlyph(MynaVaultGlyph.PLUS, p.onPrimary, dp, 18f).apply { setBounds(0, 0, px(18f), px(18f)) }
            setCompoundDrawables(g, null, null, null); compoundDrawablePadding = px(8f)
            background = GradientDrawable().apply { cornerRadius = 22 * dp; setColor(p.primary) }
            isHapticFeedbackEnabled = false; isSoundEffectsEnabled = false
            setOnClickListener { v -> onAdd?.invoke(v) }
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> ClipboardLook.press(v, true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> ClipboardLook.press(v, false)
                }
                false
            }
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, px(44f)).apply { topMargin = px(10f) })
        empty.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    companion object {
        const val RAIL_DP = 44f
        private const val RAIL_ITEM_DP = 44f
        private const val RAIL_GAP_DP = 2f
        private const val RAIL_PAD_DP = 2f
        const val HEADER_DP = 24f


        /** A section header: the kind in bold, its count. */
        fun header(context: Context, p: Palette): LinearLayout {
            val d = context.resources.displayMetrics.density
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (HEADER_DP * d).toInt())
                setPadding((2 * d).toInt(), 0, 0, 0)
                addView(TextView(context).apply { Brand.type(this, 700, 13f); includeFontPadding = false })
                addView(TextView(context).apply {
                    Brand.type(this, 450, 13f); includeFontPadding = false; fontFeatureSettings = "tnum"
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = (6 * d).toInt()
                })
                isFocusable = false
                styleHeader(this, p)
            }
        }

        fun styleHeader(v: View, p: Palette) {
            val row = v as LinearLayout
            (row.getChildAt(0) as TextView).setTextColor(p.ink)
            (row.getChildAt(1) as TextView).setTextColor(p.ink)
        }

        fun bindHeader(v: View, h: Entry.Header) {
            val row = v as LinearLayout
            (row.getChildAt(0) as TextView).text = MynaVaultSections.title(h.kind)
            (row.getChildAt(1) as TextView).text = h.count.toString()
            row.contentDescription = "${MynaVaultSections.title(h.kind)}, ${h.count}"
        }
    }
}
