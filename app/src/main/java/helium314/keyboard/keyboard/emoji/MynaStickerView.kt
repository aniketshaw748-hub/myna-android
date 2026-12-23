// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.Icons
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.MynaVault
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.keyboard.emoji.MynaStickers.Source
import java.util.concurrent.Future
import com.aniket.voicebubble.R as MynaR

/**
 * Myna: the Stickers page of the emoji panel. A slim row of sources (Recent, Mine, Memes, Make) over a grid of four
 * stickers across, drawn straight on the keyboard's ground: a sticker has its own shape and needs no card.
 *
 * Tap a sticker: it is sent at once. Hold it: a bigger one, moving, with Send, Favourite and Remove. What each source is
 * and where it comes from: [MynaStickers]. Only the Memes page can ask the internet, and only as the Meme Finder does:
 * lanes on screen or about to be ([MynaMemeLaneLoader]), answers kept in memory, results in the service's order.
 */
@SuppressLint("ViewConstructor")
class MynaStickerView(context: Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()

    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val bar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val content = FrameLayout(context)
    private val overlay = FrameLayout(context).apply { visibility = GONE }
    private val pinned = TextView(context).apply { visibility = GONE }

    private var started = false
    private var generation = 0
    private var source = Source.RECENT
    /** A KLIPY search shown as a grid (Memes), "" for the lanes. */
    private var query = ""
    /** The words Make draws; null until they are read from the box. */
    private var words: String? = null
    private var sending = false

    private val futures = ArrayList<Future<*>>()
    private var loader = newLoader()

    init {
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(pinned, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        column.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(BAR_H)))
        column.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        overlay.setOnClickListener { closeOverlay() }
    }

    // ---------------------------------------------------------------- look

    private val look get() = MynaMemeLook.current()
    private val ink get() = look.ink
    private val muted get() = look.muted
    private fun icon(res: Int): Drawable = Icons.get(context, res, Icons.forGround(look.ground))
    private fun round(color: Int, radius: Float) = GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(color) }

    private fun label(t: CharSequence, weight: Int, size: Float, color: Int) = TextView(context).apply {
        text = t; Brand.type(this, weight, size); setTextColor(color)
    }

    private fun button(t: String, iconRes: Int, primary: Boolean, action: () -> Unit) = label(t, 650, 15f, if (primary) Brand.INK else ink).apply {
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        setPadding(dp(16f), 0, dp(18f), 0)
        compoundDrawablePadding = dp(8f)
        // on melon the icon set drawn for a melon ground
        val d = if (primary) Icons.get(context, iconRes, Icons.Look.MELON) else icon(iconRes)
        setCompoundDrawablesRelative(d.apply { setBounds(0, 0, dp(20f), dp(20f)) }, null, null, null)
        // the melon look has a melon ground: its main button is ink on oat instead
        val melonGround = Icons.forGround(look.ground) == Icons.Look.MELON
        background = round(if (primary && !melonGround) Brand.MELON else if (primary) Brand.OAT else look.key, 22f)
        press(this, action)
    }

    // ---------------------------------------------------------------- lifecycle

    /** The page shows. [r]: what to show (a source just used, a search, words for Make), or null: the best place to start. */
    fun start(r: MynaStickers.Request?) {
        started = true
        query = r?.query.orEmpty()
        words = r?.text
        val s = r?.source
        if (s != null) { source = s; render(); return }
        // Recent once there is something in it, else the user's own ones; nothing flashes: the list is read first
        val app = context.applicationContext
        val gen = ++generation
        bar.removeAllViews()
        clearContent()
        MynaStickers.sender.execute {
            val any = MynaStickers.store(app).let { it.recents().isNotEmpty() || it.favourites().isNotEmpty() }
            MynaGif.main.post { if (started && gen == generation) { source = if (any) Source.RECENT else Source.MINE; render() } }
        }
    }

    /** The page hides: requests and animations stop, pictures go. */
    fun stop() {
        started = false
        generation++
        sending = false
        clearContent()
        closeOverlay()
        MynaStickers.trimMemory()
    }

    private fun render() {
        generation++
        clearContent()
        closeOverlay()
        buildBar()
        when (source) {
            Source.RECENT -> showRecent()
            Source.MINE -> showMine()
            Source.MEMES -> showMemes()
            Source.MAKE -> showMake()
        }
    }

    private fun clearContent() {
        loader.cancelAll()
        synchronized(futures) { futures.forEach { it.cancel(true) }; futures.clear() }
        removeCallbacks(dwellCheck)
        playing.keys.forEach { runCatching { it.stop() } }
        playing.clear()
        lanes.forEach { it.drop() }
        lanes.clear()
        laneScroll = null
        grid?.let { it.adapter = null }
        grid = null
        makeCells.clear()
        content.removeAllViews()
        pinned.visibility = GONE
    }

    fun trimMemory() {
        val off = playing.entries.filter { !onScreen(it.value) }
        off.forEach { (d, _) -> d.stop(); playing.remove(d) }
        MynaStickers.trimMemory()
    }

    /** Back: the hold card, then a search or the full results of a lane, before the panel itself. */
    fun backPressed(): Boolean {
        if (overlay.visibility == VISIBLE) { closeOverlay(); return true }
        if (started && source == Source.MEMES && query.isNotEmpty()) { query = ""; render(); return true }
        return false
    }

    private fun go(s: Source) { if (s != source || query.isNotEmpty()) { source = s; query = ""; render() } }

    // ---------------------------------------------------------------- the row of sources

    private fun buildBar() {
        bar.removeAllViews()
        bar.setPadding(dp(8f), 0, dp(4f), 0)
        for (s in Source.entries) {
            val on = s == source
            val (text, pill) = MynaEmojiPanel.tabColors(on, ink, look.ground, ink)
            val t = label(context.getString(when (s) {
                Source.RECENT -> R.string.myna_sticker_recent
                Source.MINE -> R.string.myna_sticker_mine
                Source.MEMES -> R.string.myna_sticker_memes
                Source.MAKE -> R.string.myna_sticker_make
            }), if (on) 700 else 600, 14.5f, text).apply {
                gravity = Gravity.CENTER
                minWidth = dp(48f)
                isSelected = on
                // the pill is 32dp high, what the finger can hit is the whole 40dp; padding after it: an inset sets its own
                background = android.graphics.drawable.InsetDrawable(round(pill, 16f), 0, dp(4f), 0, dp(4f))
                setPadding(dp(13f), 0, dp(13f), 0)
            }
            press(t) { go(s) }
            bar.addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)))
        }
        bar.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        if (source == Source.MINE) bar.addView(iconButton(MynaR.drawable.ic_myna_add, R.string.myna_sticker_add) { showAdd() }, LinearLayout.LayoutParams(dp(44f), dp(40f)))
    }

    private fun iconButton(res: Int, what: Int, action: () -> Unit) = ImageView(context).apply {
        setImageDrawable(icon(res))
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(11f), dp(9f), dp(11f), dp(9f))
        contentDescription = context.getString(what)
        press(this, action)
    }

    // ---------------------------------------------------------------- the grid (Recent, Mine, a search)

    private sealed class Row {
        class Head(val text: String, val back: Boolean = false) : Row()
        class One(val s: MynaSticker) : Row()
    }

    private var grid: RecyclerView? = null
    private var rows: List<Row> = emptyList()

    private fun across() = maxOf(COLUMNS, ((width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) / dp(112f)))
    private fun cellPx() = ((width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - 2 * dp(6f)) / across()

    private fun showGrid(new: List<Row>) {
        rows = new
        grid?.let { it.adapter?.notifyDataSetChanged(); it.post { refreshPlaying() }; return }
        content.removeAllViews()
        val n = across()
        val list = RecyclerView(context).apply {
            layoutManager = GridLayoutManager(context, n).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int) = if (rows.getOrNull(position) is Row.Head) n else 1
                }
            }
            adapter = Adapter(cellPx())
            itemAnimator = null
            overScrollMode = OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(dp(6f), 0, dp(6f), dp(8f))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = refreshPlaying()
            })
        }
        grid = list
        content.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private class Holder(v: View) : RecyclerView.ViewHolder(v)

    private inner class Adapter(private val cell: Int) : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Head) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            if (viewType == 0) Holder(label("", 700, 13f, muted).apply {
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8f), 0, dp(8f), 0)
                compoundDrawablePadding = dp(6f)
                layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, dp(30f))
            }) else Holder(Cell().apply { layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, cell) })

        override fun onBindViewHolder(holder: Holder, position: Int) {
            when (val r = rows[position]) {
                is Row.One -> (holder.itemView as Cell).bind(r.s, cell)
                is Row.Head -> (holder.itemView as TextView).apply {
                    text = r.text
                    layoutParams = layoutParams.apply { height = dp(if (r.back) 40f else 30f) }
                    setTextColor(if (r.back) ink else muted)
                    val d = if (r.back) icon(MynaR.drawable.ic_myna_back).apply { setBounds(0, 0, dp(18f), dp(18f)) } else null
                    setCompoundDrawablesRelative(d, null, null, null)
                    if (r.back) press(this) { query = ""; render() } else { setOnClickListener(null); setOnTouchListener(null); isClickable = false }
                }
            }
        }

        override fun onViewRecycled(holder: Holder) { (holder.itemView as? Cell)?.empty() }
    }

    /** One sticker: nothing but the sticker. It sinks under the finger, and fades while it is on its way. */
    private inner class Cell : FrameLayout(context) {
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        var sticker: MynaSticker? = null

        init {
            val p = dp(5f)
            addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(p, p, p, p) })
            press(this, sink = true) { sticker?.let { send(this, it) } }
            setOnLongClickListener { sticker?.let { hold(it, image.drawable) }; true }
        }

        fun bind(s: MynaSticker, px: Int) {
            empty()
            sticker = s
            contentDescription = s.title.ifBlank { context.getString(R.string.myna_sticker) }
            val gen = generation
            val item = s.klipy
            if (item != null) {
                MynaMemePreview.into(image, item, MynaGifGate.Cause.SHOWING_RESULTS, px) { d ->
                    if (gen == generation && d is AnimatedImageDrawable) play(d, this)
                }
            } else MynaStickers.thumbs(context).into(image, s, px, { gen == generation && started && !MynaGif.dataSaver(context) }) { t, moving ->
                if (t.broken) skip(s) else if (moving != null) play(moving, this)
            }
        }

        fun empty() {
            (image.drawable as? AnimatedImageDrawable)?.let { it.stop(); playing.remove(it) }
            image.setImageDrawable(null)
            image.tag = null
            alpha = 1f
            sticker = null
        }
    }

    /** A file no decoder reads: it leaves the page without a word, and is skipped from now on. */
    private fun skip(s: MynaSticker) {
        val app = context.applicationContext
        MynaStickers.sender.execute {
            MynaStickers.store(app).let { if (s.kind == MynaSticker.Kind.FOLDER) it.broken(MynaStickerFolder.mark(s.ref, s.time)) else it.forget(s) }
        }
        takeOut(s)
    }

    private fun takeOut(s: MynaSticker) {
        val i = rows.indexOfFirst { it is Row.One && it.s.key == s.key }
        if (i < 0) return
        rows = rows.filterIndexed { n, _ -> n != i }
        grid?.adapter?.notifyItemRemoved(i)
        if (rows.none { it is Row.One }) post { if (started) render() }
    }

    // ---------------------------------------------------------------- Recent

    private fun showRecent() {
        val app = context.applicationContext
        val gen = generation
        MynaStickers.sender.execute {
            val store = MynaStickers.store(app)
            // KLIPY's pictures are not kept on the phone: while the internet feature is off here, those can't be shown
            val net = env.mayRequest(app, MynaGifGate.Cause.SHOWING_RESULTS)
            fun shown(l: List<MynaSticker>) = l.filter { it.klipy == null || net }
            val fav = shown(store.favourites())
            val keys = fav.map { it.key }.toSet()
            val recent = shown(store.recents()).filter { it.key !in keys }
            MynaGif.main.post {
                if (gen != generation || !started) return@post
                if (fav.isEmpty() && recent.isEmpty()) {
                    message(context.getString(R.string.myna_sticker_recent_empty), null)
                    return@post
                }
                val list = ArrayList<Row>()
                // the last ones sent are the likeliest next: one row of them, the favourites, then the older ones
                val first = if (fav.isEmpty()) recent else recent.take(across())
                first.mapTo(list) { Row.One(it) }
                if (fav.isNotEmpty()) { list += Row.Head(context.getString(R.string.myna_sticker_favourites)); fav.mapTo(list) { Row.One(it) } }
                val older = recent.drop(first.size)
                if (older.isNotEmpty()) { list += Row.Head(context.getString(R.string.myna_sticker_earlier)); older.mapTo(list) { Row.One(it) } }
                showGrid(list)
                if ((fav + recent).any { it.klipy != null }) pinAttribution()
            }
        }
    }

    // ---------------------------------------------------------------- Mine

    private fun showMine() {
        val app = context.applicationContext
        val gen = generation
        val folder = MynaStickers.folder(app)
        val store = MynaStickers.store(app)
        fun list(i: MynaStickerFolder.Index): List<Row> {
            val made = store.made()
            val own = folder.stickers(i, store.hidden())
            val out = ArrayList<Row>()
            if (made.isNotEmpty()) { out += Row.Head(context.getString(R.string.myna_sticker_made)); made.mapTo(out) { Row.One(it) } }
            if (own.isNotEmpty()) {
                if (made.isNotEmpty()) out += Row.Head(context.getString(R.string.myna_sticker_from_folder, own.size))
                own.mapTo(out) { Row.One(it) }
            }
            return out
        }
        MynaGif.worker.execute { // not behind a sticker being sent: a first scan of thousands can take a second or two
            val given = folder.trees().isNotEmpty()
            val before = if (given) folder.known() else MynaStickerFolder.Index(emptyList(), emptyList())
            val now = list(before)
            MynaGif.main.post {
                if (gen != generation || !started) return@post
                if (now.isNotEmpty()) showGrid(if (given) now else now + Row.Head("")) else if (given) message(context.getString(R.string.myna_sticker_scanning), null) else intro()
                if (now.isNotEmpty() && !given) addFoot()
            }
            if (!given) return@execute
            val new = runCatching { folder.rescan() }.getOrNull()
            if (new == null && now.isNotEmpty()) return@execute
            val after = list(new ?: before)
            MynaGif.main.post {
                if (gen != generation || !started) return@post
                if (after.isNotEmpty()) { showGrid(after); return@post }
                message(context.getString(R.string.myna_sticker_folder_empty),
                    button(context.getString(R.string.myna_sticker_pick_folder), MynaR.drawable.ic_myna_folder, true) { showAdd() })
            }
        }
    }

    private fun mainWhatsApp(): String? = listOf(MynaStickerFolder.WHATSAPP, MynaStickerFolder.BUSINESS).firstOrNull { env.installed(context, it) }

    private fun folderButton(): View {
        val pkg = mainWhatsApp()
        return button(context.getString(if (pkg != null) R.string.myna_sticker_add_whatsapp else R.string.myna_sticker_pick_folder),
            if (pkg != null) MynaR.drawable.ic_myna_add else MynaR.drawable.ic_myna_folder, true) { screen(MynaStickerActivity.FOLDER, pkg) }
    }

    /** Before any folder was given: what this page is for, the one button, and what the next screen will ask. */
    private fun intro() {
        val pkg = mainWhatsApp()
        message(context.getString(if (pkg != null) R.string.myna_sticker_intro else R.string.myna_sticker_intro_no_whatsapp), folderButton(),
            title = context.getString(if (pkg != null) R.string.myna_sticker_intro_title else R.string.myna_sticker_intro_title_no_whatsapp))
    }

    /** Stickers made here, no folder yet: the button stays at the page's foot. */
    private fun addFoot() {
        val b = folderButton()
        b.elevation = dp(3f).toFloat()
        content.addView(b, LayoutParams(LayoutParams.WRAP_CONTENT, dp(44f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10f) })
    }

    private fun screen(mode: String, pkg: String? = null) {
        if (!MynaStickers.openScreen(context, mode, pkg)) toast(R.string.myna_sticker_no_picker)
    }

    /** "+": more folders, a photo, and the folders in use with a way to stop using them. */
    private fun showAdd() {
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6f), dp(6f), dp(6f), dp(6f)) }
        fun row(t: String, iconRes: Int, side: String? = null, action: () -> Unit) {
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12f), 0, dp(12f), 0) }
            r.addView(ImageView(context).apply { setImageDrawable(icon(iconRes)) }, LinearLayout.LayoutParams(dp(20f), dp(20f)))
            r.addView(label(t, 600, 15f, ink).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12f) })
            if (side != null) r.addView(label(side, 600, 13f, muted))
            r.contentDescription = if (side != null) "$side: $t" else t
            press(r) { closeOverlay(); action() }
            list.addView(r, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46f)))
        }
        if (env.installed(context, MynaStickerFolder.WHATSAPP)) row(context.getString(R.string.myna_sticker_whatsapp), MynaR.drawable.ic_myna_add) { screen(MynaStickerActivity.FOLDER, MynaStickerFolder.WHATSAPP) }
        if (env.installed(context, MynaStickerFolder.BUSINESS)) row(context.getString(R.string.myna_sticker_business), MynaR.drawable.ic_myna_add) { screen(MynaStickerActivity.FOLDER, MynaStickerFolder.BUSINESS) }
        row(context.getString(R.string.myna_sticker_other_folder), MynaR.drawable.ic_myna_folder) { screen(MynaStickerActivity.FOLDER) }
        row(context.getString(R.string.myna_sticker_photo), MynaR.drawable.ic_myna_picture) { screen(MynaStickerActivity.PHOTO) }
        val folder = MynaStickers.folder(context)
        for (tree in folder.trees()) row(folder.label(tree), MynaR.drawable.ic_myna_close, context.getString(R.string.myna_sticker_stop)) { forgetFolder(tree) }
        card(ScrollView(context).apply { overScrollMode = OVER_SCROLL_NEVER; addView(list) })
    }

    private fun forgetFolder(tree: Uri) { MynaStickers.folder(context).stop(tree); render() }

    // ---------------------------------------------------------------- Memes

    private inner class Lane(val words: String) {
        val angle = MynaStickers.angle(words)
        val key = MynaMemeLaneLoader.keyOf(angle)
        var state = 0 // 0 waiting, 1 asked, 2 shown, 3 says something
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(6f), 0, dp(6f), 0) }
        val sideways = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(row)
            setOnScrollChangeListener { _, _, _, _, _ -> refreshPlaying() }
        }
        val status = label("", 500, 13f, muted).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14f), 0, dp(14f), 0); visibility = GONE }
        val all = label(context.getString(R.string.myna_sticker_all), 650, 13f, ink).apply { gravity = Gravity.CENTER; setPadding(dp(14f), 0, dp(14f), 0); visibility = INVISIBLE }
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        init {
            val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(label(words.replaceFirstChar { it.uppercase() }, 700, 14.5f, ink).apply { maxLines = 1; setPadding(dp(14f), 0, 0, 0) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            all.contentDescription = context.getString(R.string.myna_sticker_all_of, words)
            press(all) { query = words; render() }
            head.addView(all, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)))
            root.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(LANE_HEAD_H)))
            val frame = FrameLayout(context)
            frame.addView(sideways, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            frame.addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            root.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(LANE_TILE)))
            waiting()
        }

        fun say(t: String?) {
            status.text = t; status.visibility = if (t == null) GONE else VISIBLE
            sideways.visibility = if (t == null) VISIBLE else INVISIBLE
        }
        fun drop() { for (i in 0 until row.childCount) (row.getChildAt(i) as? Cell)?.empty(); row.removeAllViews() }
        /** Soft round shapes while the lane waits: stickers have no cards, so neither has their place. */
        fun waiting() {
            drop()
            state = 0
            repeat(5) { i ->
                row.addView(View(context).apply {
                    background = android.graphics.drawable.InsetDrawable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ink) }, dp(14f))
                    alpha = 0.07f - i * 0.01f
                }, LinearLayout.LayoutParams(dp(LANE_TILE), dp(LANE_TILE)))
            }
        }
    }

    private val lanes = ArrayList<Lane>()
    private var laneScroll: ScrollView? = null

    private fun newLoader() = MynaMemeLaneLoader(
        fetch = { angle, cancelled -> fetchNow(angle, cancelled) },
        run = { task -> MynaGif.worker.submit { task() }.also { f -> synchronized(futures) { futures.removeAll { it.isDone }; futures.add(f) } } },
        post = { task -> MynaGif.main.post(task) },
        coolingDown = { env.coolingDown() },
    )

    private fun fetchNow(angle: MynaMemeAngles.Angle, cancelled: () -> Boolean): Result<MynaGifResults> {
        val words = MynaStickers.wordsOf(angle)
        env.fetch(words)?.let { return it }
        val app = context.applicationContext
        val key = MynaGif.services().firstOrNull { it.first === MynaKlipyProvider }?.second ?: return Result.failure(MynaGifServiceError())
        val url = MynaKlipyProvider.stickersUrl(key, words, MynaStickers.PER_PAGE, 0, MynaGif.rating(app))
        val cause = if (query.isEmpty()) MynaGifGate.Cause.OPENED_GIF_TAB else MynaGifGate.Cause.SUBMITTED_SEARCH
        return runCatching { MynaKlipyProvider.parseStickers(String(MynaGifClient.get(app, url, cause, MAX_JSON) { cancelled() })) }
    }

    private fun showMemes() {
        loader = newLoader()
        when {
            !env.fieldAllowed() -> return message(context.getString(R.string.myna_sticker_memes_not_here), null)
            !env.enabled(context) -> return message(context.getString(R.string.myna_sticker_memes_off),
                button(context.getString(R.string.myna_sticker_memes_on), MynaR.drawable.ic_myna_globe, true) {
                    context.prefs().edit().putBoolean(MynaGif.PREF_GIFS, true).apply()
                    render()
                }, title = context.getString(R.string.myna_sticker_memes_off_title))
            !env.hasKey() -> return message(context.getString(R.string.myna_sticker_needs_key), null)
        }
        if (query.isNotEmpty()) return showSearch()
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(24f)) }
        // KLIPY's rules: the search box says "Search KLIPY", and "Powered by KLIPY" is in sight with its results
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8f), 0, dp(12f), 0) }
        val pill = label(env.searchHint(), 500, 15f, muted).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), 0, dp(12f), 0)
            compoundDrawablePadding = dp(8f)
            setCompoundDrawablesRelative(icon(MynaR.drawable.ic_myna_search).apply { setBounds(0, 0, dp(18f), dp(18f)) }, null, null, null)
            background = round(look.key, 20f)
        }
        press(pill) { askSearch() }
        top.addView(pill, LinearLayout.LayoutParams(0, dp(40f), 1f))
        top.addView(label(env.attribution(), 600, 12f, muted), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12f) })
        body.addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)))
        for (w in MynaStickers.LANES) Lane(w).let { lanes += it; body.addView(it.root) }
        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(body) }
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            refreshPlaying()
            if (y > top.height) pinAttribution() else pinned.visibility = GONE
            removeCallbacks(dwellCheck)
            postDelayed(dwellCheck, MynaMemeLaneLoader.DWELL_MS)
        }
        laneScroll = scroll
        content.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val gen = generation
        post { if (started && gen == generation) loadLanes(MynaMemeLaneLoader.OPEN_MAX) }
    }

    private val dwellCheck = Runnable { if (started) loadLanes(MynaMemeLaneLoader.SCROLL_MAX) }

    /** The lanes on screen and just below: from memory at once, else at most [max] new requests. */
    private fun loadLanes(max: Int) {
        val scroll = laneScroll ?: return
        val viewTop = scroll.scrollY
        val viewBottom = viewTop + scroll.height
        for (l in lanes) if (MynaMemeLaneLoader.farAway(l.root.top, l.root.bottom, viewTop, viewBottom, scroll.height * 3)) {
            if (l.state == 1) loader.cancel(l.key)
            if (l.state == 1 || l.state == 2) l.waiting()
        }
        val near = MynaMemeLaneLoader.toLoad(IntArray(lanes.size) { lanes[it].root.top }, IntArray(lanes.size) { lanes[it].root.bottom },
            BooleanArray(lanes.size) { lanes[it].state == 0 }, viewTop, viewBottom, dp(LANE_TILE / 2), lanes.size)
        var asked = 0
        for (i in near) {
            val l = lanes[i]
            if (MynaMemeLaneCache.get(l.key) == null && asked >= max) continue
            val gen = generation
            l.state = 1
            when (loader.load(l.angle) { r -> if (gen == generation && started) fill(l, r) }) {
                MynaMemeLaneLoader.Outcome.STARTED -> asked++
                MynaMemeLaneLoader.Outcome.BUSY -> trouble(l, MynaGifClient.HttpError(429))
                else -> {}
            }
        }
    }

    private fun fill(l: Lane, r: Result<MynaGifResults>) {
        r.onSuccess { res ->
            l.drop()
            l.state = 2
            l.say(if (res.items.isEmpty()) context.getString(R.string.myna_sticker_nothing, l.words) else null)
            // KLIPY's rule: as they come, never re-ordered or left out
            for (item in res.items.take(LANE_MAX)) l.row.addView(Cell().apply { bind(of(item), dp(LANE_TILE)) }, LinearLayout.LayoutParams(dp(LANE_TILE), dp(LANE_TILE)))
            l.all.visibility = if (res.items.size > LANE_MAX) VISIBLE else INVISIBLE
        }.onFailure { e ->
            trouble(l, e)
            // busy: the lanes in sight say so too and ask nothing (the key's budget is shared)
            if (MynaGifBusy.isBusy(e)) for (o in lanes) if (o.state == 0 && onScreen(o.root)) trouble(o, e)
        }
        refreshPlaying()
    }

    private fun trouble(l: Lane, e: Throwable) {
        l.drop()
        l.state = 3
        l.say(why(e))
        l.status.setOnClickListener { loader.retry(); l.say(null); l.waiting(); loadLanes(1) }
    }

    private fun why(e: Throwable) = context.getString(when (MynaGifBusy.kindOf(e)) {
        MynaGifBusy.Kind.OFFLINE -> R.string.myna_sticker_offline
        MynaGifBusy.Kind.BUSY -> R.string.myna_sticker_busy
        MynaGifBusy.Kind.ERROR -> R.string.myna_sticker_error
    })

    private fun of(i: MynaGifItem) = MynaSticker(MynaSticker.Kind.KLIPY, i.id, i.title, i)

    private fun askSearch() = MynaEmojiSearch.openPrompt(MynaEmojiSearch.Prompt(env.searchHint(), context.getString(R.string.myna_sticker_search_enter)) { typed ->
        MynaStickers.requestOpen(MynaStickers.Request(Source.MEMES, query = typed.orEmpty()))
    })

    /** One search as a full page: his own words, or all of a lane (from memory then: nothing is asked again). */
    private fun showSearch() {
        val gen = generation
        val head = Row.Head(query, back = true)
        message(context.getString(R.string.myna_sticker_searching), null)
        val out = loader.load(MynaStickers.angle(query)) { r ->
            if (gen != generation || !started) return@load
            r.onSuccess { res ->
                if (res.items.isEmpty()) message(context.getString(R.string.myna_sticker_nothing, query),
                    button(context.getString(R.string.myna_sticker_search_again), MynaR.drawable.ic_myna_search, true) { askSearch() })
                else { showGrid(listOf(head) + res.items.map { Row.One(of(it)) }); pinAttribution() }
            }.onFailure { searchTrouble(it) }
        }
        if (out == MynaMemeLaneLoader.Outcome.BUSY) searchTrouble(MynaGifClient.HttpError(429))
    }

    private fun searchTrouble(e: Throwable) = message(why(e),
        button(context.getString(R.string.myna_sticker_back_to_memes), MynaR.drawable.ic_myna_back, false) { query = ""; render() })

    private fun pinAttribution() {
        pinned.text = env.attribution()
        Brand.type(pinned, 600, 11f)
        pinned.setTextColor(muted)
        pinned.setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
        pinned.background = round(ColorUtils.setAlphaComponent(look.ground, 0xE6), 8f)
        pinned.visibility = VISIBLE
    }

    // ---------------------------------------------------------------- Make

    private val makeCells = ArrayList<Pair<MynaStickerMake.Style, ImageView>>()

    private fun showMake() {
        val t = words ?: env.boxText(MynaVault.imeOf(context)).also { words = it }
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6f), 0, dp(6f), dp(10f)) }
        val field = label(t.ifEmpty { context.getString(R.string.myna_sticker_type) }.replace('\n', ' '), 500, 15f, if (t.isEmpty()) muted else ink).apply {
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14f), 0, dp(14f), 0)
            compoundDrawablePadding = dp(8f)
            setCompoundDrawablesRelative(icon(MynaR.drawable.ic_myna_text).apply { setBounds(0, 0, dp(18f), dp(18f)) }, null, null, null)
            background = round(look.key, 20f)
            contentDescription = context.getString(R.string.myna_sticker_type)
        }
        press(field) { askWords() }
        body.addView(field, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40f)).apply { setMargins(dp(2f), dp(2f), dp(2f), dp(6f)) })
        val n = across()
        val px = cellPx()
        var line: LinearLayout? = null
        var at = 0
        fun add(v: View, name: String) {
            if (at++ % n == 0) line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }.also { body.addView(it) }
            val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            box.addView(v, LinearLayout.LayoutParams(px, px))
            box.addView(label(name, 600, 12f, muted).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(px, dp(18f)))
            line!!.addView(box)
        }
        for (s in MynaStickerMake.Style.entries) {
            val name = context.getString(when (s) {
                MynaStickerMake.Style.MEME -> R.string.myna_sticker_style_meme
                MynaStickerMake.Style.BUBBLE -> R.string.myna_sticker_style_bubble
                MynaStickerMake.Style.NEON -> R.string.myna_sticker_style_neon
                MynaStickerMake.Style.NOTE -> R.string.myna_sticker_style_note
                MynaStickerMake.Style.NEWS -> R.string.myna_sticker_style_news
                MynaStickerMake.Style.FRIED -> R.string.myna_sticker_style_fried
            })
            val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            val cell = FrameLayout(context).apply {
                val p = dp(5f)
                addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(p, p, p, p) })
                contentDescription = name
                if (t.isEmpty()) image.alpha = 0.45f // only an example of the style
            }
            // no words yet: a tap asks for them
            press(cell, sink = true) { if (t.isEmpty()) askWords() else make(s, t, false) { st -> send(cell, st) } }
            cell.setOnLongClickListener { if (t.isNotEmpty()) holdMade(s, t, image.drawable); true }
            makeCells += s to image
            add(cell, name)
        }
        val photo = FrameLayout(context).apply {
            val p = dp(9f)
            background = android.graphics.drawable.InsetDrawable(round(look.key, 18f), p)
            addView(ImageView(context).apply { setImageDrawable(icon(MynaR.drawable.ic_myna_picture)) }, LayoutParams(dp(30f), dp(30f), Gravity.CENTER))
            contentDescription = context.getString(R.string.myna_sticker_photo)
        }
        press(photo, sink = true) { screen(MynaStickerActivity.PHOTO) }
        add(photo, context.getString(R.string.myna_sticker_photo))
        content.addView(ScrollView(context).apply { isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(body) },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val app = context.applicationContext
        val gen = generation
        val show = t.ifEmpty { context.getString(R.string.myna_sticker_example) }
        for ((s, image) in makeCells.toList().asReversed()) MynaStickers.worker.execute { // newest first there: this order shows them left to right
            if (gen != generation) return@execute
            val b = runCatching { MynaStickerMake.text(app, s, show, (px - dp(10f)).coerceIn(96, 512)) }.getOrNull() ?: return@execute
            MynaGif.main.post { if (gen == generation) image.setImageBitmap(b) }
        }
    }

    private fun askWords() = MynaEmojiSearch.openPrompt(MynaEmojiSearch.Prompt(context.getString(R.string.myna_sticker_type),
        context.getString(R.string.myna_sticker_type_enter), words.orEmpty().replace('\n', ' '), MynaStickerMake.MAX_CHARS, emptyIsFine = true) { typed ->
        MynaStickers.requestOpen(MynaStickers.Request(Source.MAKE, text = typed ?: words))
    })

    /** Draws and keeps the sticker: [saved] in Mine, else only as a recent one. */
    private fun make(style: MynaStickerMake.Style, text: String, saved: Boolean, done: (MynaSticker) -> Unit) {
        val app = context.applicationContext
        MynaStickers.sender.execute {
            val s = runCatching { MynaStickerFit.still(MynaStickerMake.text(app, style, text), crisp = true) }.getOrNull()
                ?.let { MynaStickers.store(app).addMade(it, saved) }
            MynaGif.main.post { if (s == null) toast(R.string.myna_sticker_failed) else done(s) }
        }
    }

    // ---------------------------------------------------------------- sending

    private fun send(cell: View?, s: MynaSticker) {
        if (sending) return
        val ime = MynaVault.imeOf(context) ?: return
        val app = context.applicationContext
        val learn = MynaMemeFinder.mayLearn() // the box now, not the one after sending
        sending = true
        val gen = generation
        cell?.animate()?.alpha(0.4f)?.setDuration(90)?.start()
        val began = MynaStickerInsert.send(ime, s) { o ->
            sending = false
            if (gen == generation) cell?.animate()?.alpha(1f)?.setDuration(160)?.start()
            if (o == MynaStickerInsert.Outcome.FAILED) { if (started) toast(R.string.myna_sticker_failed) }
            else if (learn) MynaStickers.sender.execute { MynaStickers.store(app).sent(s) }
        }
        if (!began) { sending = false; cell?.animate()?.alpha(1f)?.start() }
    }

    private fun toast(res: Int) = KeyboardSwitcher.getInstance().showToast(context.getString(res), true)

    // ---------------------------------------------------------------- the hold card

    private class Action(val text: String, val icon: Int, val primary: Boolean = false, val run: () -> Unit)

    /** Hold a sticker: a bigger one with what can be done with it. */
    internal fun hold(s: MynaSticker, preview: Drawable?) {
        val app = context.applicationContext
        val store = MynaStickers.store(app)
        val fav = store.isFavourite(s)
        val list = arrayListOf(
            Action(context.getString(R.string.myna_sticker_send), MynaR.drawable.ic_myna_send, true) { send(null, s) },
            Action(context.getString(if (fav) R.string.myna_sticker_unfavourite else R.string.myna_sticker_favourite), MynaR.drawable.ic_myna_heart) {
                MynaStickers.sender.execute { store.setFavourite(s, !fav); refreshRecent() }
            })
        // a result of the search can't be taken out of the search (KLIPY's rule), only out of the recents
        val mine = source == Source.MINE
        if (mine || source == Source.RECENT) list += Action(context.getString(when {
            !mine -> R.string.myna_sticker_remove_recent
            s.kind == MynaSticker.Kind.FOLDER -> R.string.myna_sticker_hide
            else -> R.string.myna_sticker_delete
        }), if (mine && s.kind == MynaSticker.Kind.MADE) MynaR.drawable.ic_myna_delete else MynaR.drawable.ic_myna_eye_off) {
            MynaStickers.sender.execute { if (mine) store.remove(s) else store.forget(s) }
            takeOut(s)
        }
        showHold(preview, list) { big ->
            if (s.klipy != null) { if (preview == null) MynaMemePreview.into(big, s.klipy, MynaGifGate.Cause.SHOWING_RESULTS, dp(HOLD)) }
            else MynaStickers.worker.execute {
                val d = MynaStickers.thumbs(app).file(s)?.let { MynaMemePreview.decode(it, dp(HOLD)) } ?: return@execute
                MynaGif.main.post { if (held === big) { big.setImageDrawable(d); (d as? AnimatedImageDrawable)?.start() } }
            }
        }
    }

    private fun refreshRecent() { MynaGif.main.post { if (started && source == Source.RECENT) render() } }

    private fun holdMade(style: MynaStickerMake.Style, text: String, preview: Drawable?) = showHold(preview, listOf(
        Action(context.getString(R.string.myna_sticker_send), MynaR.drawable.ic_myna_send, true) { make(style, text, false) { send(null, it) } },
        Action(context.getString(R.string.myna_sticker_save), MynaR.drawable.ic_myna_add) { make(style, text, true) { toast(R.string.myna_sticker_saved) } },
    )) { big ->
        val app = context.applicationContext
        MynaStickers.worker.execute {
            val b: Bitmap = runCatching { MynaStickerMake.text(app, style, text) }.getOrNull() ?: return@execute
            MynaGif.main.post { if (held === big) big.setImageDrawable(BitmapDrawable(resources, b)) }
        }
    }

    private var held: ImageView? = null

    private fun showHold(preview: Drawable?, actions: List<Action>, sharpen: (ImageView) -> Unit) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12f), dp(12f), dp(12f), dp(12f)) }
        val big = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(preview?.constantState?.newDrawable()?.mutate() ?: preview)
            contentDescription = context.getString(R.string.myna_sticker)
        }
        (big.drawable as? AnimatedImageDrawable)?.let { if (!MynaGif.dataSaver(context)) it.start() }
        val buttons = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        actions.forEachIndexed { i, a ->
            buttons.addView(button(a.text, a.icon, a.primary) { closeOverlay(); a.run() },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)).apply { if (i > 0) topMargin = dp(8f) })
        }
        row.addView(big, LinearLayout.LayoutParams(dp(HOLD), dp(HOLD)))
        row.addView(buttons, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14f) })
        card(row)
        held = big
        sharpen(big)
    }

    /** [v] on a card at the page's foot, over a dimmed page; a tap beside it closes it. */
    private fun card(v: View) {
        closeOverlay()
        overlay.setBackgroundColor(ColorUtils.setAlphaComponent(Color.rgb(10, 8, 7), 0x9E))
        val box = FrameLayout(context).apply {
            background = round(ColorUtils.blendARGB(look.ground, ink, 0.06f), 18f)
            isClickable = true
            addView(v)
        }
        overlay.addView(box, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(dp(8f), dp(8f), dp(8f), dp(8f)) })
        overlay.visibility = VISIBLE
    }

    private fun closeOverlay() {
        (held?.drawable as? AnimatedImageDrawable)?.stop()
        held = null
        overlay.removeAllViews()
        overlay.visibility = GONE
    }

    // ---------------------------------------------------------------- shared pieces

    /** A page that has nothing to show: a [title], a line, and one button. */
    private fun message(text: String, button: View?, title: String? = null) {
        grid?.let { it.adapter = null }
        grid = null
        content.removeAllViews()
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(28f), dp(8f), dp(28f), dp(8f)) }
        if (title != null) box.addView(label(title, 700, 18f, ink).apply { gravity = Gravity.CENTER })
        box.addView(label(text, 450, 14.5f, if (title == null) muted else ink).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.16f) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(if (title != null) 8f else 0f) })
        if (button != null) box.addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44f)).apply { topMargin = dp(16f) })
        content.addView(ScrollView(context).apply { isFillViewport = true; overScrollMode = OVER_SCROLL_NEVER; addView(box) },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** The moving pictures shown now and their cells; only those on screen play, at most [MAX_PLAYING]. */
    private val playing = LinkedHashMap<AnimatedImageDrawable, View>()

    private fun play(d: AnimatedImageDrawable, cell: View) {
        if (MynaGif.dataSaver(context)) { d.stop(); return }
        playing[d] = cell
        refreshPlaying()
        cell.post { refreshPlaying() } // laid out by then: its place is known
    }

    private val rect = android.graphics.Rect()
    private fun onScreen(v: View) = v.isAttachedToWindow && v.isShown && v.getGlobalVisibleRect(rect)

    private fun refreshPlaying() {
        if (playing.isEmpty()) return
        val all = playing.entries.toList()
        val on = MynaMemeFinderView.playingSet(all.map { onScreen(it.value) }, MAX_PLAYING)
        all.forEachIndexed { i, (d, _) -> if (on[i]) { if (!d.isRunning) d.start() } else if (d.isRunning) d.stop() }
    }

    /** A thing to tap: a haptic tick and a visible answer the moment the finger lands. [sink]: a sticker gets smaller. */
    @SuppressLint("ClickableViewAccessibility")
    private fun press(v: View, sink: Boolean = false, action: () -> Unit) {
        v.isClickable = true
        v.setOnClickListener { action() }
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (sink) view.animate().scaleX(0.9f).scaleY(0.9f).setDuration(70).start() else view.alpha = 0.6f
                    AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, HapticEvent.KEY_PRESS)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    if (sink) view.animate().scaleX(1f).scaleY(1f).setDuration(140).start() else view.alpha = 1f
            }
            false
        }
    }

    private fun press(v: View, action: () -> Unit) = press(v, false, action)

    // ---------------------------------------------------------------- tests

    /** What the page asks of the switches, the service and the phone; the off-device tests give their own. */
    open class Env {
        open fun enabled(c: Context) = MynaGif.enabled(c)
        open fun fieldAllowed() = MynaGif.fieldAllowed()
        /** Stickers come from KLIPY only (GIPHY's stickers are another service with its own rules). */
        open fun hasKey() = MynaGif.services().any { it.first === MynaKlipyProvider && it.second.isNotEmpty() }
        open fun mayRequest(c: Context, cause: MynaGifGate.Cause) = MynaGif.mayRequest(c, cause)
        open fun fetch(words: String): Result<MynaGifResults>? = null
        open fun coolingDown() = MynaGifBusy.coolingDown()
        open fun searchHint() = MynaKlipyProvider.searchHint
        open fun attribution() = MynaKlipyProvider.attribution
        open fun installed(c: Context, pkg: String) = MynaStickers.installed(c, pkg)
        open fun boxText(ime: helium314.keyboard.latin.LatinIME?) = MynaStickers.boxText(ime)
    }

    internal fun requestsForTest() = loader.requests
    internal fun rowsForTest() = rows.size
    internal fun holdFirstForTest() { (rows.first { it is Row.One } as Row.One).let { hold(it.s, null) } }
    internal fun addForTest() = showAdd()

    companion object {
        @JvmField var env: Env = Env()
        const val COLUMNS = 4
        private const val BAR_H = 44f
        private const val LANE_HEAD_H = 32f
        private const val LANE_TILE = 88f
        private const val LANE_MAX = 16
        private const val HOLD = 156f
        private const val MAX_PLAYING = 12
        private const val MAX_JSON = 2 * 1024 * 1024
    }
}
