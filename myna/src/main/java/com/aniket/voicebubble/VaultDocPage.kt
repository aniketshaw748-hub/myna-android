// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.graphics.Bitmap
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * One document in the Vault tab (design 05): its pages (pictures decrypted into memory; a PDF as the pictures of its
 * pages rendered when it was added), name, category, date and size, up to four typed details that copy on tap (an
 * Aadhaar number also masked), Pin to keyboard, Ask before pasting, Share, Rename, Move, Add a page, Delete.
 * A note shows its text; a password its username and "Show password" (after a fresh unlock).
 */
class VaultDocPage(private val tab: VaultTab, private val id: String) {
    private val ui = tab.ui
    private val a = tab.a
    private val vault = tab.vault

    fun build(column: LinearLayout) {
        val item = vault.item(id) ?: run { tab.home(); return }
        val shareable = item.kind == VaultIndex.Kind.IMAGE || item.kind == VaultIndex.Kind.FILE
        if (shareable) tab.backRow(column, tab.round(R.drawable.ic_myna_share, "Share") { share(item) }) else tab.backRow(column)

        when (item.kind) {
            VaultIndex.Kind.IMAGE, VaultIndex.Kind.FILE -> pages(column, item)
            VaultIndex.Kind.TEXT -> note(column, item)
            VaultIndex.Kind.SECRET -> Unit
        }
        column.addView(ui.text(item.label, 800, 26f).apply { letterSpacing = -0.02f; setLineSpacing(0f, 1.08f); tab.sensitive(this) }, ui.lp(top = 16, bottom = 6))
        column.addView(ui.text(meta(item), 500, 14f, Brand.muted), ui.lp(bottom = 4))

        if (item.kind == VaultIndex.Kind.SECRET) { secret(column, item); return }

        details(column, item)
        column.addView(ui.group(
            ui.setting("Pin to keyboard", if (item.details.isEmpty()) "Paste it from the keyboard's Vault" else "It and its details, in the keyboard's Vault",
                ui.switch(item.pinned) { vault.setPinned(id, it) }),
            ui.setting("Ask before pasting", "Fingerprint or PIN before the keyboard pastes it",
                ui.switch(item.askPaste) { vault.setAskPaste(id, it) }),
        ), ui.lp(top = 12, bottom = 12))
        column.addView(ui.group(*listOfNotNull(
            tab.actionRow(R.drawable.ic_myna_rename, "Rename") { tab.go(VaultTab.Page.Rename(id)) },
            tab.actionRow(R.drawable.ic_myna_move, "Move", right = LinearLayout(a).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(ui.text(VaultCategory.of(item.category).title, 600, 15f, Brand.muted), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = ui.px(6) })
                addView(tab.chevron())
            }) { move(item) },
            if (item.kind != VaultIndex.Kind.TEXT && item.enc == 1 && item.pages.size < VaultIndex.MAX_PAGES)
                tab.actionRow(R.drawable.ic_myna_add, "Add a page") { tab.addPageTo(id) } else null,
            tab.actionRow(R.drawable.ic_myna_delete, "Delete") { delete(item) },
        ).toTypedArray()))
    }

    private fun meta(i: VaultIndex.Item): String = when (i.kind) {
        VaultIndex.Kind.SECRET -> listOfNotNull(i.username.ifEmpty { null }, "Password").joinToString(" · ")
        else -> listOfNotNull(VaultCategory.of(i.category).title, "added ${tab.dateOf(i.created)}",
            if (i.pageCount > 1) "${i.pageCount} pages" else null, if (i.kind == VaultIndex.Kind.TEXT) null else VaultIndex.mb(i.size)).joinToString(", ")
    }

    /** The pages side by side (Front / Back for two photos), each tap opens them all big. */
    private fun pages(column: LinearLayout, item: VaultIndex.Item) {
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val names = if (item.pageCount == 2 && item.kind == VaultIndex.Kind.IMAGE) listOf("Front", "Back") else null
        for (n in 0 until item.pageCount) {
            val frame = FrameLayout(a).apply {
                background = ui.rounded(Brand.raised, 16f); clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                contentDescription = names?.get(n) ?: "Page ${n + 1}"
                Brand.pressable(this, 0.985f); setOnClickListener { tab.go(VaultTab.Page.Viewer(this@VaultDocPage.id)) }
            }
            frame.addView(ui.iconView(Icons.fileType(item.mimeOf(n)), 32).apply { layoutParams = FrameLayout.LayoutParams(ui.px(32), ui.px(32), Gravity.CENTER) })
            val w = if (item.pageCount == 1) 0 else ui.px(232)
            row.addView(frame, LinearLayout.LayoutParams(if (w == 0) MATCH_PARENT else w, ui.px(176)).apply { if (n > 0) marginStart = ui.px(12) })
            val label = names?.get(n) ?: if (item.pageCount > 1) "${n + 1}" else null
            label?.let { frame.addView(ui.text(it, 700, 13f, Brand.onNote).apply {
                setPadding(ui.px(10), ui.px(4), ui.px(10), ui.px(4)); background = ui.rounded(Brand.note, 12f)
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(ui.px(8), 0, 0, ui.px(8)) }) }
            loadPage(frame, item, n, 720, label != null)
        }
        if (item.pageCount == 1) column.addView(row, ui.lp(top = 4))
        else column.addView(HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false; setPadding(ui.px(20), 0, ui.px(20), 0); addView(row)
        }, ui.lp(top = 4).apply { marginStart = -ui.px(20); marginEnd = -ui.px(20) })
    }

    /** Page [n] as a picture: an image page itself, a PDF page's first rendered picture. */
    private fun loadPage(frame: FrameLayout, item: VaultIndex.Item, n: Int, px: Int, keepLabel: Boolean) {
        Vault.worker.execute {
            val b: Bitmap? = pageBitmap(item, n, 0, px)
            if (b != null) frame.post {
                if (!VaultSession.isOpen) return@post
                val label = if (keepLabel) frame.getChildAt(frame.childCount - 1) else null
                frame.removeAllViews()
                frame.addView(ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(b) }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                label?.let { frame.addView(it) }
            }
        }
    }

    private fun pageBitmap(item: VaultIndex.Item, n: Int, k: Int, px: Int): Bitmap? = when {
        item.enc == 0 -> null
        item.mimeOf(n).startsWith("image/") -> if (k == 0) vault.pageForApp(item.id, n, px) else null
        item.mimeOf(n) == "application/pdf" -> vault.renderForApp(item.id, n, k, px)
        else -> null
    }

    /** All pages big, one under the other (a PDF: every rendered page). */
    fun buildViewer(column: LinearLayout) {
        val item = vault.item(id) ?: run { tab.home(); return }
        tab.backRow(column)
        column.addView(ui.text(item.label, 800, 26f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; tab.sensitive(this) }, ui.lp(bottom = 12))
        for (n in 0 until item.pageCount) {
            val count = if (item.mimeOf(n) == "application/pdf") item.pages.getOrNull(n)?.renders ?: 0 else 1
            if (count == 0) {
                column.addView(tab.actionRow(Icons.fileType(item.mimeOf(n)), "Page ${n + 1} can't be shown here", "Share it to open it in another app", null) { share(item) },
                    ui.lp(bottom = 12).also { })
                continue
            }
            for (k in 0 until count) {
                val img = ImageView(a).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; background = ui.rounded(Brand.raised, 12f) }
                column.addView(img, ui.lp(bottom = 12).apply { height = ui.px(240) })
                Vault.worker.execute {
                    val b = pageBitmap(item, n, k, Vault.PAGE_PX)
                    if (b != null) img.post {
                        if (!VaultSession.isOpen) return@post
                        img.setImageBitmap(b)
                        img.layoutParams = (img.layoutParams as LinearLayout.LayoutParams).apply { height = WRAP_CONTENT }
                    }
                }
            }
        }
    }

    private fun note(column: LinearLayout, item: VaultIndex.Item) {
        val text = vault.readTextForApp(item.id) ?: "This note could not be read."
        column.addView(ui.text(text, 500, 17f).apply {
            background = ui.rounded(Brand.card, 18f); setPadding(ui.px(16), ui.px(16), ui.px(16), ui.px(16))
            tab.sensitive(this)
        }, ui.lp(top = 4))
        column.addView(ui.outlineButton("Copy") { tab.copy(item.label, text) }, LinearLayout.LayoutParams(WRAP_CONTENT, ui.px(44)).apply { topMargin = ui.px(10) })
    }

    private fun secret(column: LinearLayout, item: VaultIndex.Item) {
        column.addView(ui.group(
            tab.actionRow(R.drawable.ic_myna_eye, "Show password", "After your fingerprint or PIN") { tab.showSecret(id) },
            tab.actionRow(R.drawable.ic_myna_rename, "Rename or change username") { tab.go(VaultTab.Page.Rename(id)) },
            tab.actionRow(R.drawable.ic_myna_delete, "Delete") { delete(item) },
        ), ui.lp(top = 16))
        column.addView(ui.text("The keyboard types it after your fingerprint or PIN, and asks first in a box that is not a password field.",
            500, 14f, Brand.text(220)), ui.lp(top = 4))
    }

    // ---- details ---------------------------------------------------------------------------

    private var adding: Boolean
        get() = tab.addingDetailFor == id
        set(v) { tab.addingDetailFor = if (v) id else null }

    private fun details(column: LinearLayout, item: VaultIndex.Item) {
        column.addView(ui.label("Details"), ui.lp(top = 18, bottom = 8))
        val rows = item.details.mapIndexed { i, d -> detailRow(item, i, d) }.toMutableList<View>()
        if (adding) rows += detailForm(item)
        else if (item.details.size < VaultIndex.MAX_DETAILS) rows += tab.actionRow(R.drawable.ic_myna_add, "Add a detail",
            if (item.details.isEmpty()) "A number or a date to copy, like DL number" else null) { adding = true; tab.render() }
        column.addView(ui.group(*rows.toTypedArray()))
    }

    private fun detailRow(item: VaultIndex.Item, index: Int, d: VaultIndex.Detail): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.px(60)
        setPadding(ui.px(16), ui.px(8), ui.px(8), ui.px(8))
        addView(ui.column().apply {
            addView(ui.text(d.label.ifEmpty { "Detail" }, 600, 13f, Brand.muted))
            addView(ui.text(d.value, 650, 16.5f).apply { fontFeatureSettings = "tnum"; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, ui.lp(top = 3))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ui.px(8) })
        val masked = VaultCategory.maskAadhaar(d.value)?.takeIf { VaultCategory.isAadhaar(d.label, d.value, item.label) }
        masked?.let { m -> addView(ui.text("Masked", 700, 13f).apply {
            gravity = Gravity.CENTER; setPadding(ui.px(12), 0, ui.px(12), 0); minHeight = ui.px(40); minWidth = ui.px(44)
            background = ui.rounded(Brand.raised, 20f)
            contentDescription = "Copy masked, $m"
            setOnClickListener { tab.copy(d.label, m); tab.toast("Copied $m") }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, ui.px(40)).apply { marginEnd = ui.px(4) }) }
        addView(View(a).apply {
            background = android.graphics.drawable.LayerDrawable(arrayOf(ui.rounded(Brand.raised, 20f), ui.icon(R.drawable.ic_myna_copy))).apply {
                setLayerInset(1, ui.px(10), ui.px(10), ui.px(10), ui.px(10)) }
            contentDescription = "Copy ${d.label}"
            setOnClickListener { tab.copy(d.label, d.value) }
        }, LinearLayout.LayoutParams(ui.px(40), ui.px(40)))
        contentDescription = "${d.label}. Tap to copy, hold to remove"
        tab.sensitive(this)
        setOnClickListener { tab.copy(d.label, d.value) }
        setOnLongClickListener {
            tab.confirm("Remove ${d.label.ifEmpty { "this detail" }}?", "Only the detail goes; the document stays.", "Remove") {
                vault.setDetails(item.id, item.details.filterIndexed { i, _ -> i != index })
            }
            true
        }
    }

    private fun detailForm(item: VaultIndex.Item): View = ui.column().apply {
        setPadding(ui.px(12), ui.px(12), ui.px(12), ui.px(12))
        val label = ui.quietName(ui.field("Label, like DL number").apply { background = ui.rounded(Brand.raised, 14f) })
        val value = ui.field("Value").apply {
            background = ui.rounded(Brand.raised, 14f)
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        addView(label); addView(value)
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
            addView(ui.outlineButton("Cancel") { adding = false; tab.render() }, LinearLayout.LayoutParams(WRAP_CONTENT, ui.px(44)).apply { marginEnd = ui.px(8) })
            addView(ui.text("Add", 700, 15f, Brand.onButton).apply {
                gravity = Gravity.CENTER; setPadding(ui.px(22), 0, ui.px(22), 0); background = ui.rounded(Brand.button, 22f)
                setOnClickListener {
                    if (value.text.isNullOrBlank()) { tab.toast("Type the value first"); return@setOnClickListener }
                    adding = false
                    vault.setDetails(item.id, item.details + VaultIndex.Detail(label.text.toString(), value.text.toString()))
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, ui.px(44)))
        })
        label.post { label.requestFocus() }
    }

    // ---- actions ---------------------------------------------------------------------------

    /** The system share sheet with a read grant for each page's URI; an "Ask before pasting" item is released for the
     *  app it goes to: one open of each page (VaultStore.release: only while the section is open). */
    private fun share(item: VaultIndex.Item) {
        for (n in 0 until item.pageCount) vault.store.release(item.id, VaultStore.page(n))
        val uris = (0 until item.pageCount).map { Vault.pageUri(item.id, it) }
        val mime = if (item.pages.map { it.mime }.toSet().size <= 1) item.mime else "*/*"
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).apply { type = mime; putExtra(Intent.EXTRA_STREAM, uris[0]) }
            else Intent(Intent.ACTION_SEND_MULTIPLE).apply { type = mime; putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris)) }
        send.clipData = ClipData(ClipDescription(item.label, arrayOf(mime)), ClipData.Item(uris[0])).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { a.startActivity(Intent.createChooser(send, "Share ${item.label}").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        catch (e: Exception) { tab.toast("Nothing on this phone can share that") }
    }

    private fun move(item: VaultIndex.Item) {
        ui.sheet(secure = true) { body, d ->
            body.addView(ui.text("Move to", 800, 26f), ui.lp(bottom = 14))
            body.addView(tab.raisedGroup(*VaultCategory.entries.map { c ->
                tab.actionRow(Icons.category(c), c.title, right = if (c.code == item.category) View(a).apply {
                    background = Mark(Mark.Kind.TICK, ui.dp); layoutParams = LinearLayout.LayoutParams(ui.px(26), ui.px(26)) } else null) {
                    d.dismiss(); vault.setCategory(item.id, c)
                }
            }.toTypedArray()))
        }
    }

    private fun delete(item: VaultIndex.Item) {
        tab.confirm("Delete ${item.label}?", if (item.kind == VaultIndex.Kind.SECRET) "The password is deleted from this phone."
            else "It is deleted from this phone. Copies you shared or backed up stay where they are.", "Delete") {
            vault.remove(item.id); tab.home()
        }
    }
}
