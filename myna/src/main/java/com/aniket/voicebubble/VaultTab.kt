// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale

/**
 * The app's Vault tab (design `design/gboard-parity/documents/`, SPEC.md): documents, pictures, files, notes and
 * passwords kept on this phone, by category (IDs, Education, Money, Health, Vehicle, Work, Other), with search, a
 * document page (pages, details that copy on tap, Pin to keyboard, Ask before pasting, Share, Rename, Move, Add a page,
 * Delete), adding from the camera, the photo picker, files, DigiLocker, a note or a password, and Back up / Restore
 * ([VaultBackupUi]).
 *
 * It opens with the fingerprint or the phone's PIN (VaultAuth) and locks when the app leaves the screen, the screen
 * goes off, after 5 idle minutes, or when its last screen is destroyed ([VaultSession], which owns the timer and the
 * screen-off receiver for the whole process; MainActivity adds "left the screen"). While it is on screen the window is
 * FLAG_SECURE (no screenshots, blank in Recents); every sheet it opens is secure too. Pictures are decrypted into
 * memory only ([thumbs], cleared on lock), never to a file.
 */
class VaultTab(val ui: Ui, private val host: Host) {
    interface Host {
        /** Starts [i] for a result that comes back through [onResult]; the app is not locked while it is away. */
        fun startForResult(i: Intent, code: Int): Boolean
        /** The tab bar shows on the list, hides on the pages above it. */
        fun showTabs(visible: Boolean)
    }

    val a = ui.a
    val vault = Vault.get(a)
    private val root = FrameLayout(a)
    private var scroll: ScrollView? = null
    val backup = VaultBackupUi(this)

    sealed class Page {
        object Home : Page()
        data class Doc(val id: String) : Page()
        data class Viewer(val id: String) : Page()
        data class Rename(val id: String) : Page()
        data class ShowSecret(val id: String) : Page()
        object AddPassword : Page()
        object AddText : Page()
        class Save(val sources: List<Vault.Incoming>, val camera: File?) : Page()
        object Backup : Page()
        object Restore : Page()
    }

    var page: Page = Page.Home
        private set
    private val stack = ArrayDeque<Page>()
    private var filter = ALL
    private var query = ""
    private var sortBy = 0                       // 0 recent, 1 name, 2 size (a category's pictures)
    private var searchFocused = false
    /** The document whose "Add a detail" form is open (pages are rebuilt on every change). */
    var addingDetailFor: String? = null
    /** From the keyboard: "add", or "show"/"rename" an item, done once the section is open. */
    private var pending: Pair<String, String?>? = null
    private val onChange: () -> Unit = { if (page == Page.Home || page is Page.Doc) render() }
    private val onLock: () -> Unit = {
        thumbs.evictAll()
        dropCaptures()                                   // Vault's own lock hook sweeps the whole camera cache too
        a.runOnUiThread { stack.clear(); page = Page.Home; render() }
    }

    /** Every camera capture this tab knows of is deleted (REVIEW-4 M2). */
    private fun dropCaptures() {
        cameraFile?.let { VaultCameraProvider.disarm(it) }
        cameraFile = null
        (page as? Page.Save)?.camera?.let { VaultCameraProvider.disarm(it) }
        stack.forEach { p -> (p as? Page.Save)?.camera?.let { VaultCameraProvider.disarm(it) } }
    }

    fun view(): View = root

    private var gateShown = ""

    /** The app came back or re-checked its state: rebuilt only when the gate changed (a screen lock set meanwhile, the
     *  section locked), never mid-form (a rebuild would empty what is being typed). */
    fun refresh() {
        if (gate() != gateShown) render()
    }

    private fun gate() = "${vault.keystore.isDeviceSecure()}|${VaultSession.isOpen}|${vault.keyState()}"

    fun start() { vault.listen(onChange); VaultSession.onLock(onLock); render() }

    /**
     * This tab is done ([recreating]: only its screen is being re-created, and [saveState] kept the captures' paths).
     * A photo waiting on the save sheet is deleted; one still out with the camera is left to its result, the lock
     * (at most VaultSession.ROUND_TRIP_MS away) or the next start, each of which deletes it.
     */
    fun stop(recreating: Boolean = false) {
        vault.unlisten(onChange); VaultSession.removeOnLock(onLock)
        if (!recreating) {
            (page as? Page.Save)?.camera?.let { VaultCameraProvider.disarm(it) }
            stack.forEach { p -> (p as? Page.Save)?.camera?.let { VaultCameraProvider.disarm(it) } }
        }
    }

    /** What must survive a re-created screen: the camera round trip still out, and a photo waiting to be saved. */
    fun saveState(b: android.os.Bundle) {
        cameraFile?.let { b.putString(STATE_CAMERA, it.path) }
        (page as? Page.Save)?.camera?.let { b.putString(STATE_SAVE, it.path) }
    }

    fun restoreState(b: android.os.Bundle) {
        b.getString(STATE_CAMERA)?.let { File(it) }?.takeIf { VaultCameraProvider.isCapture(a, it) }?.let { cameraFile = it }
        val save = b.getString(STATE_SAVE)?.let { File(it) }?.takeIf { VaultCameraProvider.isCapture(a, it) } ?: return
        if (VaultSession.isOpen && save.length() > 0) go(Page.Save(listOf(vault.describe(save, "Photo", "image/jpeg")), save))
        else VaultCameraProvider.disarm(save)
    }

    /** From the keyboard's Vault page (Add, Show, Rename): only an action and an item id, never content. */
    fun openFromKeyboard(action: String, id: String?) { pending = action to id; if (VaultSession.isOpen) runPending() else render() }

    fun go(p: Page) { stack.addLast(page); page = p; render(top = true) }

    /** Back inside the tab; false at its list (the app's own Back takes over). */
    fun back(): Boolean {
        if (page == Page.Home) {
            if (query.isNotEmpty() || filter != ALL) { query = ""; filter = ALL; render(); return true }
            return false
        }
        if (page is Page.Save) (page as Page.Save).camera?.let { VaultCameraProvider.disarm(it) }
        page = stack.removeLastOrNull() ?: Page.Home
        render()
        return true
    }

    fun home() { stack.clear(); page = Page.Home; render(top = true) }

    // ---- the gate ------------------------------------------------------------------------

    fun unlock() {
        VaultAuth.request(a, "To open your Vault", fromKeyboard = false) { ok ->
            if (!ok) return@request
            VaultSession.open()
            Vault.worker.execute { vault.migrateNow(fromApp = true) }
            render()
            runPending()
        }
    }

    private fun runPending() {
        val (action, id) = pending ?: return
        pending = null
        when (action) {
            OPEN_ADD -> { home(); addSheet() }
            OPEN_SHOW -> id?.let { vault.item(it) }?.let { if (it.kind == VaultIndex.Kind.SECRET) showSecret(it.id) else go(Page.Doc(it.id)) }
            OPEN_RENAME -> id?.takeIf { vault.item(it) != null }?.let { go(Page.Rename(it)) }
        }
    }

    // ---- building ------------------------------------------------------------------------

    fun render(top: Boolean = false) {
        val y = if (top) 0 else scroll?.scrollY ?: 0
        root.removeAllViews()
        root.setBackgroundColor(Brand.ground)
        val column = ui.column(20).apply { setPadding(ui.px(20), 0, ui.px(20), ui.px(28)) }
        val p = page
        host.showTabs(p == Page.Home || !VaultSession.isOpen)
        gateShown = gate()
        val keys = vault.keyState()
        when {
            !vault.keystore.isDeviceSecure() -> noScreenLock(column)
            // the key is gone for good: only the Restore page (unlocked) goes on, into a fresh vault (VaultBackupUi)
            keys == VaultStore.KeyState.GONE && !(VaultSession.isOpen && p == Page.Restore) -> keyLost(column)
            keys == VaultStore.KeyState.UNAVAILABLE -> cantOpenNow(column, key = true)
            !VaultSession.isOpen -> locked(column)
            // the index can't be read right now (never shown as an empty vault); while the first migration runs: loading
            p == Page.Home && vault.migrateTried && !vault.index.available() -> cantOpenNow(column, key = false)
            else -> when (p) {
                Page.Home -> home(column)
                is Page.Doc -> VaultDocPage(this, p.id).build(column)
                is Page.Viewer -> VaultDocPage(this, p.id).buildViewer(column)
                is Page.Rename -> rename(column, p.id)
                is Page.ShowSecret -> buildShowSecret(column, p.id)
                Page.AddPassword -> buildSecretForm(column)
                Page.AddText -> buildTextForm(column)
                is Page.Save -> VaultSaveForm(ui, p.sources, fromShare = false) { id ->
                    p.camera?.let { VaultCameraProvider.disarm(it) }
                    stack.clear(); page = if (id != null) Page.Doc(id) else Page.Home; render(top = true)
                }.build(column)
                Page.Backup -> backup.buildBackup(column)
                Page.Restore -> backup.buildRestore(column)
            }
        }
        val sv = ScrollView(a).apply {
            isFillViewport = true; overScrollMode = View.OVER_SCROLL_NEVER; isVerticalScrollBarEnabled = false
            addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        scroll = sv
        root.addView(sv, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (y > 0) sv.post { sv.scrollTo(0, y) }
    }

    /** The page title with its round buttons on the right. */
    fun titleRow(column: LinearLayout, title: String, vararg side: View) {
        column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.px(44)
            addView(ui.text(title, 800, 34f).apply { letterSpacing = -0.025f; setLineSpacing(0f, 1f) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            side.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(ui.px(44), ui.px(44)).apply { if (i > 0) marginStart = ui.px(8) }) }
        }, ui.lp(top = 16, bottom = 16))
    }

    /** A round 44dp button with one of the icons; [ink]: the main one (ink by day, melon by night). */
    fun round(res: Int, description: String, ink: Boolean = false, onClick: () -> Unit): View = View(a).apply {
        background = android.graphics.drawable.LayerDrawable(arrayOf(ui.rounded(if (ink) Brand.button else Brand.card, 22f),
            if (ink) Mark(Mark.Kind.PLUS, ui.dp, Brand.onButton) else ui.icon(res))).apply {
            setLayerInset(1, ui.px(10), ui.px(10), ui.px(10), ui.px(10))
        }
        contentDescription = description
        Brand.pressable(this); setOnClickListener { VaultSession.touch(); onClick() }
    }

    fun backRow(column: LinearLayout, vararg side: View) {
        column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(round(R.drawable.ic_myna_back, "Back") { back() }, LinearLayout.LayoutParams(ui.px(44), ui.px(44)))
            addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
            side.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(ui.px(44), ui.px(44)).apply { if (i > 0) marginStart = ui.px(8) }) }
        }, ui.lp(top = 12, bottom = 12))
    }

    /** A row with an icon on the left (the document page's actions, the menus). */
    fun actionRow(res: Int?, label: String, sub: String? = null, right: View? = null, onClick: (() -> Unit)?): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.px(56)
        setPadding(ui.px(16), ui.px(8), ui.px(16), ui.px(8))
        res?.let { addView(ui.iconView(it, 22), LinearLayout.LayoutParams(ui.px(22), ui.px(22)).apply { marginEnd = ui.px(14) }) }
        addView(ui.column().apply {
            addView(ui.text(label, 650, 16.5f).apply { setLineSpacing(0f, 1.15f) })
            sub?.let { addView(ui.text(it, 500, 13f, Brand.muted), ui.lp(top = 3)) }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ui.px(10) })
        right?.let { addView(it) }
        contentDescription = label
        onClick?.let { c -> Brand.pressable(this, 0.985f); setOnClickListener { VaultSession.touch(); c() } }
    }

    /** A group of rows inside a sheet (the sheet is the card colour: its rows stand on paper). */
    fun raisedGroup(vararg rows: View) = ui.group(*rows).apply { background = ui.rounded(Brand.raised, 18f) }

    fun chevron() = View(a).apply { background = Mark(Mark.Kind.CHEVRON, ui.dp, Brand.muted) }
        .also { it.layoutParams = LinearLayout.LayoutParams(ui.px(20), ui.px(20)) }

    // ---- states before the list ------------------------------------------------------------

    /** The bird over a folder card with [badge] on it: the locked / can't open / no lock pictures. */
    private fun art(column: LinearLayout, badge: Int?) {
        fun top(w: Int, h: Int, y: Int, x: Int) = FrameLayout.LayoutParams(ui.px(w), ui.px(h), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = ui.px(y) }.also { _ -> } to ui.px(x).toFloat()
        fun put(v: View, lp: Pair<FrameLayout.LayoutParams, Float>, into: FrameLayout) { v.translationX = lp.second; into.addView(v, lp.first) }
        column.addView(FrameLayout(a).apply {
            // the bird looks over the top of a document card; the badge says what state it is in
            put(View(a).apply { background = BirdDrawable(Brand.text) }, top(84, 56, 0, -36), this)
            put(View(a).apply { background = ui.rounded(Brand.card, 22f); rotation = -4f }, top(184, 120, 40, 0), this)
            put(View(a).apply { background = ui.rounded(Brand.raised, 22f) }, top(184, 120, 48, 0), this)
            for ((w, y) in listOf(104 to 78, 72 to 96)) put(View(a).apply { background = ui.rounded(Brand.text(40), 4f) },
                top(w, 8, y, -92 + 24 + w / 2), this)
            badge?.let { put(View(a).apply {
                background = android.graphics.drawable.LayerDrawable(arrayOf(ui.rounded(Brand.text, 26f), Mark(if (it == 0) Mark.Kind.PLUS else Mark.Kind.CROSS, ui.dp, Brand.ground))).apply {
                    if (it != 0) setDrawable(1, LockMark(ui.dp, Brand.ground, it == 2))
                    setLayerInset(1, ui.px(13), ui.px(13), ui.px(13), ui.px(13))
                }
            }, top(52, 52, 128, 78), this) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(190)).apply { topMargin = ui.px(88) })
    }

    private fun stateText(column: LinearLayout, title: String, body: String) {
        column.addView(ui.text(title, 800, 30f).apply { gravity = Gravity.CENTER; letterSpacing = -0.02f; setLineSpacing(0f, 1.05f) }, ui.lp(top = 24, bottom = 10))
        column.addView(ui.text(body, 500, 16f, Brand.text(220)).apply { gravity = Gravity.CENTER }, ui.lp(bottom = 22))
    }

    private fun locked(column: LinearLayout) {
        art(column, 1)
        stateText(column, "Your Vault is locked", "Open it with your fingerprint or your phone's PIN.")
        column.addView(ui.mainButton("Unlock") { unlock() })
        column.addView(ui.link("How this is kept safe") { backup.safeSheet() }, ui.lp(WRAP_CONTENT, top = 8).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    private fun noScreenLock(column: LinearLayout) {
        art(column, 1)
        stateText(column, "Set a screen lock first", "The Vault opens with your phone's fingerprint or PIN. Without a screen lock anyone holding the phone could open it.")
        column.addView(ui.mainButton("Open security settings") { runCatching { a.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) } })
        column.addView(ui.link("How this is kept safe") { backup.safeSheet() }, ui.lp(WRAP_CONTENT, top = 8).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    /**
     * The key that opens the documents is gone for good (VaultFileKey decides that only on definite evidence). Says only
     * what is known, never a cause. Neither button deletes anything: Restore runs into a fresh vault and Start empty
     * starts one; either way the unreadable vault is moved aside intact (VaultStore.setAside) until the user deletes it
     * in Safety and backup, with its own typed confirmation.
     */
    private fun keyLost(column: LinearLayout) {
        art(column, 2)
        stateText(column, "The Vault's key is gone", "This phone no longer has the key that opens your documents, so Myna " +
            "can't open them. Nothing has been deleted. A backup file can bring them back into a new, empty Vault.")
        column.addView(ui.mainButton("Restore a backup") {
            if (VaultSession.isOpen) go(Page.Restore)
            else VaultAuth.request(a, "To restore your Vault", fromKeyboard = false) { ok -> if (ok) { VaultSession.open(); go(Page.Restore) } }
        })
        column.addView(ui.link("Start with an empty Vault") { startEmpty() }, ui.lp(WRAP_CONTENT, top = 8).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    private fun startEmpty() {
        typedConfirm("Start with an empty Vault?",
            "Your documents, notes and their names stay unreadable: this phone can't open them any more, and they will not be " +
                "in the new Vault. They are moved aside on this phone, not deleted, until you delete them yourself in Safety " +
                "and backup. Passwords this phone can still read come back as \"Recovered password\" (their names were in " +
                "the part that can't be opened).", "empty", "Start empty") {
            VaultAuth.request(a, "To start an empty Vault", fromKeyboard = false) { ok ->
                if (!ok) return@request
                VaultSession.open()
                Vault.worker.execute {
                    val r = runCatching { vault.setAsideUnreadable() }
                    a.runOnUiThread {
                        toast(if (r.isSuccess) "A new, empty Vault. The old one is set aside." else "Nothing changed: try again in a moment.")
                        render(top = true)
                    }
                }
            }
        }
    }

    /** The key or the list can't be had right now (Keystore busy, a locked device, an I/O error): try again. Nothing
     *  here can delete or reset anything. */
    private fun cantOpenNow(column: LinearLayout, key: Boolean) {
        art(column, 2)
        stateText(column, if (key) "Myna can't open the Vault's key right now" else "Myna can't read your Vault right now",
            "Your documents are still here and nothing was changed. Try again in a moment.")
        column.addView(ui.mainButton("Try again") {
            Vault.worker.execute { vault.migrateNow(); a.runOnUiThread { render(top = true) } }
        })
    }

    /**
     * A confirm that can't be tapped through: the button works only once [word] is typed. For what can't be undone or
     * changes the vault for good (Start empty, deleting the copy set aside).
     */
    fun typedConfirm(title: String, message: String, word: String, yes: String, onYes: () -> Unit) {
        val field = ui.field("Type ${word.uppercase()} to confirm").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        val box = ui.column().apply { setPadding(ui.px(20), ui.px(8), ui.px(20), 0); addView(field) }
        val d = AlertDialog.Builder(a).setTitle(title).setMessage(message).setView(box)
            .setPositiveButton(yes) { _, _ -> if (field.text.toString().trim().equals(word, ignoreCase = true)) onYes() }
            .setNegativeButton("Keep", null).create()
        d.setOnShowListener {
            val b = d.getButton(AlertDialog.BUTTON_POSITIVE)
            b.isEnabled = false
            field.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, bf: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { b.isEnabled = s.toString().trim().equals(word, ignoreCase = true) }
            })
        }
        d.show()
        d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    // ---- the list --------------------------------------------------------------------------

    private fun docs() = vault.items()

    private fun groupOf(i: VaultIndex.Item): String = if (i.kind == VaultIndex.Kind.SECRET) PASSWORDS else VaultCategory.of(i.category).code

    private fun groupTitle(g: String) = if (g == PASSWORDS) "Passwords" else VaultCategory.of(g).title

    private val recentFirst = compareByDescending<VaultIndex.Item> { maxOf(it.opened, it.created) }

    private fun home(column: LinearLayout) {
        val all = docs()
        titleRow(column, "Vault",
            round(R.drawable.ic_myna_lock, "Safety and backup") { backup.safetyMenu() },
            round(R.drawable.ic_myna_add, "Add a document", ink = true) { addSheet() })
        if (all.isEmpty() && vault.migrateTried && vault.index.available()) { empty(column); return }
        column.addView(searchBox(column))
        reminder(column, all)
        val q = query.trim()
        if (q.isEmpty()) column.addView(chips(all), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = ui.px(12); marginStart = -ui.px(20); marginEnd = -ui.px(20) })
        if (!vault.migrateTried && all.isEmpty()) { skeleton(column); return }
        when {
            q.isNotEmpty() -> results(column, all, q)
            filter == ALL -> {
                if (searchFocused) all.filter { it.opened > 0 }.sortedByDescending { it.opened }.take(4).takeIf { it.isNotEmpty() }?.let {
                    header(column, "Recently opened", null); column.addView(ui.group(*it.map { d -> row(d) }.toTypedArray()))
                }
                val groups = all.groupBy { groupOf(it) }
                for (g in VaultCategory.entries.map { it.code } + PASSWORDS) {
                    val list = groups[g] ?: continue
                    header(column, groupTitle(g), list.size)
                    column.addView(ui.group(*list.sortedWith(recentFirst).map { row(it) }.toTypedArray()))
                }
                if (all.size == 1) column.addView(ui.text("Open a document and pin it to paste it from the keyboard.", 500, 15f, Brand.text(220)), ui.lp(top = 8))
            }
            filter == PINNED -> {
                val list = all.filter { it.pinned && it.kind != VaultIndex.Kind.SECRET }.sortedWith(recentFirst)
                header(column, "Pinned to the keyboard", list.size)
                if (list.isEmpty()) column.addView(ui.text("Nothing is pinned yet. Open a document and switch on Pin to keyboard.", 500, 15f, Brand.text(220)))
                else column.addView(ui.group(*list.map { row(it) }.toTypedArray()))
            }
            else -> category(column, all.filter { groupOf(it) == filter })
        }
    }

    private fun header(column: LinearLayout, title: String, count: Int?) {
        column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
            addView(ui.text(title, 700, 15f))
            count?.let { addView(ui.text(it.toString(), 500, 15f, Brand.muted).apply { fontFeatureSettings = "tnum" },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ui.px(8) }) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = if (count != null) "$title, $count" else title
        }, ui.lp(top = 18, bottom = 8).apply { marginStart = ui.px(4) })
    }

    private fun searchBox(column: LinearLayout): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.px(16), 0, ui.px(6), 0)
        background = ui.rounded(Brand.card, 24f)
        addView(ui.iconView(R.drawable.ic_myna_search, 20), LinearLayout.LayoutParams(ui.px(20), ui.px(20)).apply { marginEnd = ui.px(12) })
        val field = EditText(a).apply {
            hint = "Search your Vault"; setHintTextColor(Brand.muted); setTextColor(Brand.text)
            Brand.type(this, 550, 16.5f); background = null; isSingleLine = true; setPadding(0, 0, 0, 0)
            setText(query); setSelection(query.length)
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            contentDescription = "Search your Vault"
            if (searchFocused) post { requestFocus() }
            setOnFocusChangeListener { _, f -> if (f != searchFocused) { searchFocused = f; if (query.isEmpty()) post { renderKeepingSearch() } } }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    VaultSession.touch()
                    if (s.toString() != query) { query = s.toString(); post { renderKeepingSearch() } }
                }
            })
        }
        addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (query.isNotEmpty()) addView(View(a).apply {
            background = android.graphics.drawable.LayerDrawable(arrayOf(ui.rounded(Brand.text(20), 18f), ui.icon(R.drawable.ic_myna_close))).apply {
                setLayerInset(1, ui.px(10), ui.px(10), ui.px(10), ui.px(10)) }
            contentDescription = "Clear search"
            setOnClickListener { query = ""; render() }
        }, LinearLayout.LayoutParams(ui.px(36), ui.px(36)))
        minimumHeight = ui.px(48)
        layoutParams = ui.lp()
    }

    /** Typing in the search box rebuilds the list under it, keeping the box (and the keyboard) where it is. */
    private fun renderKeepingSearch() {
        val sv = scroll ?: return render()
        val column = sv.getChildAt(0) as? LinearLayout ?: return render()
        val box = column.getChildAt(1)
        while (column.childCount > 2) column.removeViewAt(2)
        val tmp = ui.column()
        home(tmp)
        // the rebuilt list without its title and search box (those stay)
        val views = (2 until tmp.childCount).map { tmp.getChildAt(it) }
        tmp.removeAllViews()
        views.forEach { column.addView(it) }
        if (box !is LinearLayout) render()
    }

    private fun chips(all: List<VaultIndex.Item>): View {
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        fun add(key: String, label: String, n: Int) {
            row.addView(ui.chip(label, n, filter == key) { filter = if (filter == key && key != ALL) ALL else key; render() },
                LinearLayout.LayoutParams(WRAP_CONTENT, ui.px(44)).apply { marginEnd = ui.px(8) })
        }
        add(ALL, "All", all.size)
        all.count { it.pinned && it.kind != VaultIndex.Kind.SECRET }.takeIf { it > 0 }?.let { add(PINNED, "Pinned", it) }
        val groups = all.groupingBy { groupOf(it) }.eachCount()
        for (g in VaultCategory.entries.map { it.code } + PASSWORDS) groups[g]?.let { add(g, groupTitle(g), it) }
        return HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false; setPadding(ui.px(20), 0, ui.px(12), 0)
            addView(row)
        }
    }

    /** Documents of one category: pictures in two columns, sorted Recent / Name / Size. */
    private fun category(column: LinearLayout, list: List<VaultIndex.Item>) {
        column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ui.text("${list.size} in ${groupTitle(filter)}", 650, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(ui.segments(listOf("Recent", "Name", "Size"), sortBy) { sortBy = it; render() })
        }, ui.lp(top = 16, bottom = 12))
        val sorted = when (sortBy) {
            1 -> list.sortedBy { it.label.lowercase() }
            2 -> list.sortedByDescending { it.size }
            else -> list.sortedWith(recentFirst)
        }
        if (filter == PASSWORDS) { column.addView(ui.group(*sorted.map { row(it) }.toTypedArray())); return }
        for (pair in sorted.chunked(2)) column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            pair.forEachIndexed { i, it -> addView(card(it), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (i == 0) marginEnd = ui.px(12) }) }
            if (pair.size == 1) addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        }, ui.lp(bottom = 12))
    }

    /** A picture card for the two-column view: the thumbnail (or the type's tile), the name under it. */
    private fun card(item: VaultIndex.Item): View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        val pic = FrameLayout(a).apply { background = ui.rounded(Brand.card, 16f); clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND }
        thumbInto(pic, item, 168, 44)
        addView(pic, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(112)))
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ui.text(item.label, 650, 14f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (item.pinned) addView(ui.iconView(R.drawable.ic_myna_pin, 16), LinearLayout.LayoutParams(ui.px(16), ui.px(16)).apply { marginStart = ui.px(4) })
        }, ui.lp(top = 6))
        minimumHeight = ui.px(44)
        contentDescription = item.label
        sensitive(this)
        Brand.pressable(this, 0.985f); setOnClickListener { VaultSession.touch(); open(item) }
    }

    /** One document in a list: its picture or tile, the name, a small line, the pin. */
    fun row(item: VaultIndex.Item): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.px(60)
        setPadding(ui.px(12), ui.px(8), ui.px(16), ui.px(8))
        val tile = FrameLayout(a).apply { background = ui.rounded(Brand.raised, 12f); clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND }
        thumbInto(tile, item, 44, 24)
        addView(tile, LinearLayout.LayoutParams(ui.px(44), ui.px(44)).apply { marginEnd = ui.px(12) })
        addView(ui.column().apply {
            addView(ui.text(item.label, 650, 16.5f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            addView(ui.text(subline(item), 500, 13f, Brand.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, ui.lp(top = 3))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ui.px(8) })
        if (item.pinned && item.kind != VaultIndex.Kind.SECRET)
            addView(ui.iconView(R.drawable.ic_myna_pin, 18).apply { contentDescription = "Pinned" }, LinearLayout.LayoutParams(ui.px(18), ui.px(18)))
        contentDescription = item.label
        sensitive(this)
        Brand.pressable(this, 0.985f); setOnClickListener { VaultSession.touch(); open(item) }
    }

    fun subline(i: VaultIndex.Item): String = when (i.kind) {
        VaultIndex.Kind.SECRET -> listOf(i.username.ifEmpty { null }, "Password").filterNotNull().joinToString(" · ")
        VaultIndex.Kind.TEXT -> "Note"
        else -> listOfNotNull(VaultInsert.extension(i.mime).uppercase().let { if (it == "BIN") "File" else it },
            if (i.pageCount > 1) "${i.pageCount} pages" else null, VaultIndex.mb(i.size)).joinToString(" · ")
    }

    private fun open(item: VaultIndex.Item) {
        if (item.kind != VaultIndex.Kind.SECRET) Vault.worker.execute { vault.markOpened(item.id) }
        go(Page.Doc(item.id))
    }

    /** The thumbnail (decrypted into memory on the vault's thread, cached until the section locks), else the type's tile. */
    fun thumbInto(frame: FrameLayout, item: VaultIndex.Item, sizeDp: Int, iconDp: Int) {
        val icon = when (item.kind) {
            VaultIndex.Kind.SECRET, VaultIndex.Kind.TEXT -> Icons.kind(item.kind)
            else -> Icons.fileType(item.mime)
        }
        frame.addView(ui.iconView(icon, iconDp).apply { layoutParams = FrameLayout.LayoutParams(ui.px(iconDp), ui.px(iconDp), Gravity.CENTER) })
        if (item.kind == VaultIndex.Kind.SECRET || item.kind == VaultIndex.Kind.TEXT || item.enc == 0) return
        val px = ui.px(sizeDp)
        thumbs.get(item.id)?.let { show(frame, it); return }
        Vault.worker.execute {
            val b = vault.thumbForApp(item.id, px, px) ?: return@execute
            thumbs.put(item.id, b)
            frame.post { if (VaultSession.isOpen) show(frame, b) }
        }
    }

    private fun show(frame: FrameLayout, b: Bitmap) {
        frame.removeAllViews()
        frame.addView(ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(b); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun skeleton(column: LinearLayout) {
        for (n in listOf(5, 3)) {
            column.addView(View(a).apply { background = ui.rounded(Brand.text(26), 6f) }, LinearLayout.LayoutParams(ui.px(64), ui.px(12)).apply { topMargin = ui.px(22); bottomMargin = ui.px(10) })
            column.addView(ui.group(*(0 until n).map {
                LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.px(60); setPadding(ui.px(12), 0, ui.px(16), 0)
                    addView(View(a).apply { background = ui.rounded(Brand.raised, 12f) }, LinearLayout.LayoutParams(ui.px(44), ui.px(44)).apply { marginEnd = ui.px(12) })
                    addView(View(a).apply { background = ui.rounded(Brand.text(20), 6f) }, LinearLayout.LayoutParams(ui.px(120 + it * 17 % 60), ui.px(12)))
                }
            }.toTypedArray()))
        }
        column.contentDescription = "Opening your documents"
    }

    private fun results(column: LinearLayout, all: List<VaultIndex.Item>, q: String) {
        val words = q.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        fun hay(i: VaultIndex.Item) = (listOf(i.label, i.username, VaultCategory.of(i.category).title) + i.details.flatMap { listOf(it.label, it.value) })
            .joinToString(" ").lowercase()
        val hits = all.filter { i -> val h = hay(i); words.all { h.contains(it) } }.sortedWith(recentFirst)
        if (hits.isNotEmpty()) {
            header(column, if (hits.size == 1) "1 match" else "${hits.size} matches", null)
            column.addView(ui.group(*hits.map { row(it) }.toTypedArray()))
            return
        }
        column.addView(ui.text("Nothing in your Vault matches “$q”", 650, 16.5f), ui.lp(top = 18, bottom = 12))
        closest(all, q)?.let {
            column.addView(ui.label("Did you mean"), ui.lp(bottom = 8))
            column.addView(ui.group(row(it)))
        }
        column.addView(ui.outlineButton("Clear search") { query = ""; render() }, LinearLayout.LayoutParams(WRAP_CONTENT, ui.px(44)).apply { topMargin = ui.px(4) })
    }

    /** The name closest to [q] (fewest letter edits against any word of it), if it is close at all. */
    private fun closest(all: List<VaultIndex.Item>, q: String): VaultIndex.Item? {
        val t = q.lowercase()
        return all.map { i -> i to i.label.lowercase().split(' ').minOf { edits(it, t) } }
            .filter { it.second <= maxOf(2, t.length / 3) }.minByOrNull { it.second }?.first
    }

    private fun edits(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) { val t = d[j]; d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = t }
        }
        return d[b.length]
    }

    private fun empty(column: LinearLayout) {
        art(column, 0)
        stateText(column, "Keep your documents here", "Encrypted, and they never leave this phone unless you share them or back them up.")
        column.addView(ui.mainButton("Add a document") { addSheet() })
        column.addView(ui.link("Restore a backup") { go(Page.Restore) }, ui.lp(WRAP_CONTENT, top = 8).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    /** "12 documents, never backed up" / "23 new since your backup, 41 days ago": Later hides it for 14 days. */
    private fun reminder(column: LinearLayout, all: List<VaultIndex.Item>) {
        val n = all.size
        if (n == 0) return
        val now = System.currentTimeMillis()
        if (now < vault.reminderHiddenUntil()) return
        val last = vault.lastBackup()
        val days = if (last > 0) ((now - last) / 86_400_000L).toInt() else -1
        val since = n - vault.countAtLastBackup()
        val text = when {
            last == 0L -> "$n ${if (n == 1) "document" else "documents"}, never backed up"
            days >= 30 && since > 0 -> "$since new since your backup, $days days ago"
            days >= 30 -> "Last backed up $days days ago"
            since >= 20 -> "$since new since your last backup"
            else -> return
        }
        column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.px(16), ui.px(8), ui.px(8), ui.px(8)); minimumHeight = ui.px(60)
            background = ui.rounded(Brand.note, 18f)
            addView(ui.text(text, 650, 15f, Brand.onNote), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ui.px(8) })
            addView(ui.text("Later", 650, 15f, Brand.onNote).apply {
                gravity = Gravity.CENTER; minWidth = ui.px(56); minHeight = ui.px(44)
                setOnClickListener { vault.hideReminder(); render() }
            })
            addView(ui.text("Back up", 700, 15f, Brand.INK).apply {
                gravity = Gravity.CENTER; setPadding(ui.px(16), 0, ui.px(16), 0); minHeight = ui.px(44)
                background = ui.rounded(Brand.MELON, 22f)
                Brand.pressable(this); setOnClickListener { go(Page.Backup) }
            })
        }, ui.lp(top = 12))
    }

    // ---- adding ----------------------------------------------------------------------------

    fun addSheet() {
        ui.sheet(secure = true) { body, d ->
            body.addView(ui.text("Add to your Vault", 800, 26f), ui.lp(bottom = 14))
            val secure = vault.keystore.isDeviceSecure()
            body.addView(raisedGroup(
                actionRow(R.drawable.ic_myna_scan, "Take a photo") { d.dismiss(); takePhoto() },
                actionRow(R.drawable.ic_myna_photos, "Photos", "Pick one or more") { d.dismiss(); pickPhotos() },
                actionRow(R.drawable.ic_myna_folder, "Files", "PDFs and documents, up to ${VaultIndex.mb(VaultIndex.MAX_FILE)}") { d.dismiss(); pickFiles() },
                actionRow(R.drawable.ic_myna_text, "Text or note", "An address, an account number") { d.dismiss(); go(Page.AddText) },
                actionRow(R.drawable.ic_myna_key, "Password", "PINs, Wi-Fi, recovery codes") {
                    d.dismiss()
                    if (secure) go(Page.AddPassword) else toast("Set a screen lock first: passwords are locked with it")
                },
            ))
            body.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(ui.px(16), ui.px(14), ui.px(16), ui.px(14))
                background = ui.rounded(Brand.raised, 18f)
                addView(ui.iconView(R.drawable.ic_myna_digilocker, 24), LinearLayout.LayoutParams(ui.px(24), ui.px(24)).apply { marginEnd = ui.px(14); topMargin = ui.px(2) })
                addView(ui.column().apply {
                    addView(ui.text("From DigiLocker", 650, 16.5f))
                    addView(ui.text("Open a document in DigiLocker, tap Share and pick Save to Myna Vault.", 500, 14f, Brand.muted), ui.lp(top = 4, bottom = 10))
                    addView(ui.outlineButton("Open DigiLocker") { d.dismiss(); openDigiLocker() }, LinearLayout.LayoutParams(WRAP_CONTENT, ui.px(44)))
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }, ui.lp(top = 12))
        }
    }

    fun openDigiLocker() {
        val pm = a.packageManager
        val launch = pm.getLaunchIntentForPackage(DIGILOCKER)
        val i = launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$DIGILOCKER"))
        try { a.startActivity(i) } catch (e: Exception) {
            runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$DIGILOCKER"))) }
        }
    }

    private var cameraFile: File? = null

    private fun takePhoto() {
        val (uri, f) = VaultCameraProvider.arm(a)
        cameraFile = f
        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = ClipData.newRawUri("photo", uri)
        if (!host.startForResult(i, REQ_CAMERA)) { VaultCameraProvider.disarm(f); cameraFile = null; toast("No camera app on this phone") }
    }

    private fun pickPhotos(code: Int = REQ_PHOTOS) {
        val i = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).apply {
            if (code == REQ_PHOTOS) putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, minOf(VaultIndex.MAX_PAGES, MediaStore.getPickImagesMaxLimit()))
        } else Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, code == REQ_PHOTOS)
        if (!host.startForResult(i, code)) toast("No photo picker on this phone")
    }

    private fun pickFiles(code: Int = REQ_FILES) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, code == REQ_FILES)
        if (!host.startForResult(i, code)) toast("No file picker on this phone")
    }

    /** Adding a page to document [id]: a photo or a file. */
    private var pageFor: String? = null
    fun addPageTo(id: String) {
        pageFor = id
        ui.sheet(secure = true) { body, d ->
            body.addView(ui.text("Add a page", 800, 26f), ui.lp(bottom = 14))
            body.addView(raisedGroup(
                actionRow(R.drawable.ic_myna_photos, "A photo") { d.dismiss(); pickPhotos(REQ_PAGE) },
                actionRow(R.drawable.ic_myna_folder, "A file") { d.dismiss(); pickFiles(REQ_PAGE) },
            ))
        }
    }

    /** The pickers' and the camera's answers (MainActivity hands them over). True when the code was the Vault's. */
    fun onResult(code: Int, ok: Boolean, data: Intent?): Boolean {
        if (code !in REQ_CAMERA..REQ_RESTORE) return false
        when (code) {
            REQ_CAMERA -> {
                // no path (a screen re-created without its state): no photo can be matched to this result, and none
                // may stay behind in plain: the whole capture folder goes
                val f = cameraFile ?: run { VaultCameraProvider.sweep(a); return true }
                cameraFile = null
                if (!ok || f.length() == 0L || !VaultSession.isOpen) {
                    VaultCameraProvider.disarm(f)
                    if (ok) toast("The photo didn't arrive. Take it again.")
                    return true
                }
                go(Page.Save(listOf(vault.describe(f, "Photo", "image/jpeg")), f))
            }
            REQ_PHOTOS, REQ_FILES -> {
                val uris = uris(data)
                if (!ok || uris.isEmpty()) return true
                val routed = VaultShareRoute.routeAll(uris.map { vault.describe(it).let { d -> d.mime to d.name } }, false)
                if (routed == VaultShareRoute.To.WORDS_IMPORT) toast("That looks like a word list. Bring it in from Settings, Bring your words.")
                go(Page.Save(uris.take(VaultIndex.MAX_PAGES).map { vault.describe(it) }, null))
            }
            REQ_PAGE -> {
                val id = pageFor ?: return true
                val uri = uris(data).firstOrNull() ?: return true
                if (!ok) return true
                toast("Adding the page…")
                Vault.worker.execute {
                    val r = vault.addPage(id, vault.describe(uri))
                    a.runOnUiThread { if (r is Vault.Added.Refused) toast(r.why) else render() }
                }
            }
            REQ_BACKUP, REQ_RESTORE -> backup.onResult(code, ok, data)
        }
        return true
    }

    /** What a picker returned: only content:// from another app's provider (VaultUris, REVIEW-4 minor 13). */
    private fun uris(data: Intent?): List<Uri> {
        data ?: return emptyList()
        val clip = data.clipData
        val all = if (clip != null && clip.itemCount > 0) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        return all.filter { VaultUris.acceptable(it, a.packageName) }.also { if (it.size < all.size) toast("Some of those can't be read from there") }
    }

    // ---- forms -----------------------------------------------------------------------------

    private fun formTitle(column: LinearLayout, title: String) {
        backRow(column)
        column.addView(ui.text(title, 800, 30f).apply { letterSpacing = -0.02f }, ui.lp(bottom = 18))
    }

    fun secretField(hint: String) = ui.field(hint).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        Brand.type(this, 550, 16.5f)      // the password type switched it to monospace
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        isSaveEnabled = false            // never kept in the saved state of the screen
        isLongClickable = false          // no copy menu on it
        setTextIsSelectable(false)
    }

    private fun buildSecretForm(column: LinearLayout) {
        formTitle(column, "Add a password")
        val label = ui.quietName(ui.field("Name, like Wi-Fi at home"))
        val user = ui.field("Username (optional)").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        val value = secretField("Password")
        column.addView(label); column.addView(user); column.addView(value)
        column.addView(ui.text("The name and username show in the keyboard without unlocking. The password itself is " +
            "encrypted, and typed only after your fingerprint or screen lock.", 500, 14f, Brand.text(220)), ui.lp(bottom = 18))
        column.addView(ui.mainButton("Save") { saveSecret(label, user, value) })
        label.requestFocus()
    }

    /** Copies the field's characters out without a String, clears the field, encrypts; asks to unlock first if needed. */
    private fun saveSecret(label: EditText, user: EditText, value: EditText) {
        val e: Editable = value.text ?: return
        if (e.isEmpty()) { toast("Type the password first"); return }
        if (label.text.isNullOrBlank()) { toast("Give it a name"); return }
        val chars = CharArray(e.length).also { TextUtils.getChars(e, 0, e.length, it, 0) }
        val name = label.text.toString(); val username = user.text.toString()
        fun attempt(afterUnlock: Boolean) {
            val copy = chars.copyOf()                      // addSecret zeroes what it is given
            when (vault.addSecret(name, username, copy)) {
                is VaultCrypto.Result.Ok -> { Arrays.fill(chars, '\u0000'); e.clear(); toast("Password saved"); home() }
                VaultCrypto.Result.NeedsAuth -> if (afterUnlock) { Arrays.fill(chars, '\u0000'); toast("Not unlocked") }
                    else VaultAuth.request(a, "To save $name", fromKeyboard = false) { ok ->
                        if (ok) attempt(true) else { Arrays.fill(chars, '\u0000'); toast("Not saved: not unlocked") }
                    }
                VaultCrypto.Result.NoLock -> { Arrays.fill(chars, '\u0000'); toast("Set a screen lock first") }
                VaultCrypto.Result.KeyGone -> { Arrays.fill(chars, '\u0000'); toast("Your old passwords can no longer be read. Delete them first (Passwords)") }
                VaultCrypto.Result.Corrupt -> { Arrays.fill(chars, '\u0000'); toast(vault.index.whyNot(0) ?: "Could not save the password") }
            }
        }
        attempt(false)
    }

    private fun buildTextForm(column: LinearLayout) {
        formTitle(column, "Add text")
        val label = ui.quietName(ui.field("Name (optional)"))
        val text = ui.quiet(ui.field("The text to paste").apply {
            isSingleLine = false; maxLines = 8; minLines = 3; gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        })
        column.addView(label); column.addView(text)
        column.addView(ui.mainButton("Save") {
            val t = text.text.toString()
            if (t.isBlank()) { toast("Type the text first"); return@mainButton }
            when (val r = vault.addText(label.text.toString(), t, VaultCategory.guess(label.text.toString()), pinned = true)) {
                is Vault.Added.Ok -> home()
                is Vault.Added.Refused -> toast(r.why)
            }
        })
        text.requestFocus()
    }

    private fun rename(column: LinearLayout, id: String) {
        val item = vault.item(id) ?: run { home(); return }
        formTitle(column, "Rename")
        val label = ui.quietName(ui.field("Name").apply { setText(item.label) })
        column.addView(label)
        val user = if (item.kind == VaultIndex.Kind.SECRET) ui.field("Username (optional)").apply {
            setText(item.username)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING // usernames are never learned
            column.addView(this)
        } else null
        column.addView(ui.mainButton("Save") {
            vault.rename(id, label.text.toString())
            user?.let { vault.setUsername(id, it.text.toString()) }
            back()
        })
        label.requestFocus()
    }

    // ---- showing a password -----------------------------------------------------------------

    fun showSecret(id: String) {
        val item = vault.item(id) ?: return
        if (!VaultAuth.fresh()) {
            VaultAuth.request(a, "To show ${item.label}", fromKeyboard = false) { ok -> if (ok) go(Page.ShowSecret(id)) }
            return
        }
        go(Page.ShowSecret(id))
    }

    private fun buildShowSecret(column: LinearLayout, id: String) {
        val item = vault.item(id) ?: run { home(); return }
        formTitle(column, item.label)
        if (item.username.isNotEmpty()) column.addView(ui.text(item.username, 600, 16f, Brand.muted), ui.lp(bottom = 10))
        val box = TextView(a).apply {
            Brand.type(this, 650, 22f); setTextColor(Brand.text)
            background = ui.rounded(Brand.card, 18f); setPadding(ui.px(16), ui.px(18), ui.px(16), ui.px(18))
            setTextIsSelectable(false); isSaveEnabled = false
            if (Build.VERSION.SDK_INT >= 34) setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        }
        when (val r = vault.revealSecret(id)) {
            is VaultCrypto.Result.Ok -> { box.setText(r.value, 0, r.value.size); Arrays.fill(r.value, '\u0000') }
            // the key's own window ran out although ours said fresh: forget our unlock and ask again, after this render
            VaultCrypto.Result.NeedsAuth -> { VaultAuth.lock(); page = stack.removeLastOrNull() ?: Page.Home; root.post { render(); showSecret(id) }; return }
            VaultCrypto.Result.KeyGone -> box.text = "This password can't be read any more: this phone no longer has its key."
            else -> box.text = "This password could not be read."
        }
        column.addView(box, ui.lp(bottom = 14))
        column.addView(ui.text("It hides when you leave this screen.", 500, 14f, Brand.text(220)))
    }

    /** Leaving the app hides a shown password. */
    fun onStop() { if (page is Page.ShowSecret) { page = stack.removeLastOrNull() ?: Page.Home; render() } }

    // ---- bits ------------------------------------------------------------------------------

    fun toast(s: String) = Toast.makeText(a, s, Toast.LENGTH_SHORT).show()

    fun confirm(title: String, message: String, yes: String, onYes: () -> Unit) {
        AlertDialog.Builder(a).setTitle(title).setMessage(message)
            .setPositiveButton(yes) { _, _ -> onYes() }.setNegativeButton("Keep", null)
            .show().window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** Copies [value] to the clipboard, marked sensitive and as the Vault's (VaultClip: kept out of the keyboard's
     *  clipboard history, cleared after a minute if still there; Android 13+ hides it in the clipboard preview). */
    fun copy(label: String, value: String) {
        VaultClip.copy(a, label, value)
        if (Build.VERSION.SDK_INT < 33) toast("Copied")
    }

    fun sensitive(v: View) { if (Build.VERSION.SDK_INT >= 34) v.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES) }

    fun dateOf(t: Long): String = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(t))

    fun startForResult(i: Intent, code: Int) = host.startForResult(i, code)

    companion object {
        const val OPEN_ADD = "add"
        const val OPEN_RENAME = "rename"
        const val OPEN_SHOW = "show"
        const val EXTRA_VAULT = "vault_open"
        const val EXTRA_ID = "vault_id"
        const val DIGILOCKER = "com.digilocker.android"
        private const val ALL = "all"
        private const val PINNED = "pinned"
        private const val PASSWORDS = "passwords"
        const val REQ_CAMERA = 61
        const val REQ_PHOTOS = 62
        const val REQ_FILES = 63
        const val REQ_PAGE = 64
        const val REQ_BACKUP = 65
        const val REQ_RESTORE = 66
        private const val STATE_CAMERA = "vault_camera"
        private const val STATE_SAVE = "vault_camera_save"

        /** Pictures decrypted for the list: memory only, emptied whenever the section locks. */
        val thumbs = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }

        /** Opens the app's Vault tab from the keyboard ([action] OPEN_*, [id] an item); the keys hide first. */
        fun start(c: android.content.Context, action: String? = null, id: String? = null) {
            c.startActivity(Intent(c, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_VAULT, action ?: "open")
                id?.let { putExtra(EXTRA_ID, it) }
            })
        }
    }
}

/** A padlock (closed, or with a "!" when [warn]) drawn in [color], for the lock pictures. */
class LockMark(private val dp: Float, private val color: Int, private val warn: Boolean) : android.graphics.drawable.Drawable() {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds; val u = minOf(b.width(), b.height()) / 24f
        val x = b.exactCenterX(); val y = b.exactCenterY()
        p.color = color
        if (warn) {
            p.style = android.graphics.Paint.Style.FILL
            c.drawRoundRect(x - 1.6f * u, y - 9 * u, x + 1.6f * u, y + 3.5f * u, 1.6f * u, 1.6f * u, p)
            c.drawCircle(x, y + 8f * u, 2f * u, p)
            return
        }
        p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 2.6f * u; p.strokeCap = android.graphics.Paint.Cap.ROUND
        c.drawArc(x - 5.5f * u, y - 11 * u, x + 5.5f * u, y + 0.5f * u, 180f, 180f, false, p)
        c.drawLine(x - 5.5f * u, y - 5.25f * u, x - 5.5f * u, y - 1 * u, p)
        c.drawLine(x + 5.5f * u, y - 5.25f * u, x + 5.5f * u, y - 1 * u, p)
        p.style = android.graphics.Paint.Style.FILL
        c.drawRoundRect(x - 8.5f * u, y - 2 * u, x + 8.5f * u, y + 10 * u, 2.5f * u, 2.5f * u, p)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
