// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.graphics.Bitmap
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The compact save sheet (design 04, 04b): what is being saved, its name and category (guessed from the file name,
 * the user confirms), Pin to keyboard, Ask before pasting, Cancel / Save. Used by the Vault tab after a picker and by
 * the share target ([VaultShareActivity]), which shows nothing else of the vault (no unlock needed to save).
 * Two or more photos offer "Keep as one document" (front and back). A file over the limit shows the "too large"
 * state with Close instead.
 */
class VaultSaveForm(
    private val ui: Ui,
    private val sources: List<Vault.Incoming>,
    private val fromShare: Boolean,
    /** Called on the main thread: saved (and the first new item's id), or cancelled (null). */
    private val done: (String?) -> Unit,
) {
    private val a = ui.a
    private val vault = Vault.get(a)
    private val photos = sources.size > 1 && sources.all { it.mime.startsWith("image/") }
    /** Guessed from the file name, then again from the typed name until a chip is tapped (QA-device-2 minor). */
    private val choice = VaultCategory.Choice(sources.firstOrNull()?.name)
    private val category get() = choice.current
    private var askTouched = false
    private var ask = fromShare || category == VaultCategory.IDS
    private var pin = false
    private var asOne = photos
    private var saving = false
    /** The chip row now on the sheet: replaced in place when typing changes the guess (the name keeps its focus). */
    private var chips: View? = null
    private val reguess = Runnable { onNameSettled() }
    /** Kept across rebuilds (a chip or a switch rebuilds the sheet), so what was typed stays. */
    private val name = ui.quietName(ui.field(if (photos) "Name, like Driving licence" else "Name").apply {
        setText(VaultCategory.nameFrom(sources.firstOrNull()?.name) ?: "")
        contentDescription = "Name"
    }).apply {
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (choice.pickedByHand) return
                removeCallbacks(reguess); postDelayed(reguess, REGUESS_MS)
            }
        })
    }

    /** The typed name settled: guess the category again (unless picked by hand) and redraw only the chips. */
    private fun onNameSettled() {
        if (!choice.onNameTyped(name.text.toString())) return
        if (!askTouched) ask = fromShare || category == VaultCategory.IDS
        val column = chips?.parent as? LinearLayout ?: return
        // never build(): that would take the name field (and the keyboard's box) away while the user types
        chips = replace(column, chips, categoryChips(column))
        // "Ask before pasting" follows the category (IDs ask) until touched: its row shows the new state
        if (!askTouched) toggles = replace(column, toggles, toggleGroup())
    }

    /** Puts [new] where [old] is in [column] (same place and layout params). */
    private fun replace(column: LinearLayout, old: View?, new: View): View {
        val i = if (old == null) -1 else column.indexOfChild(old)
        if (i < 0) return old ?: new
        val lp = old!!.layoutParams
        column.removeViewAt(i)
        column.addView(new, i, lp)
        return new
    }

    private var toggles: View? = null

    private fun toggleGroup(): View = ui.group(
        ui.setting("Pin to keyboard", "Paste it from the keyboard's Vault", ui.switch(pin) { pin = it }),
        ui.setting("Ask before pasting", "Fingerprint or PIN before the keyboard pastes it", ui.switch(ask) { ask = it; askTouched = true }),
    )

    fun build(column: LinearLayout) {
        column.removeAllViews()
        val title = when {
            sources.size == 1 && fromShare -> "Save to Myna Vault"
            photos -> "Save ${sources.size} photos"
            sources.size > 1 -> "Save ${sources.size} files"
            else -> "Save to your Vault"
        }
        column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(View(a).apply { background = BirdDrawable(Brand.text) }, LinearLayout.LayoutParams(ui.px(30), ui.px(20)).apply { marginEnd = ui.px(10) })
            addView(ui.text(title, 800, 24f).apply { letterSpacing = -0.02f; setLineSpacing(0f, 1.05f) })
        }, ui.lp(top = if (fromShare) 0 else 24, bottom = 14))

        val tooBig = sources.firstOrNull { it.size > VaultIndex.MAX_FILE }
        if (tooBig != null) { buildTooBig(column, tooBig); return }

        column.addView(preview(), ui.lp(bottom = 14))
        if (photos) column.addView(ui.group(ui.setting("Keep as one document", if (asOne) "Front and back, or pages of one thing" else "Each photo on its own",
            ui.switch(asOne) { asOne = it; build(column) })))

        (name.parent as? android.view.ViewGroup)?.removeView(name)
        if (!photos || asOne) {
            column.addView(ui.label("Name"), ui.lp(bottom = 8))
            column.addView(name)
        }
        column.addView(ui.label("Category"), ui.lp(top = 4, bottom = 8))
        chips = categoryChips(column).also { column.addView(it) }
        toggles = toggleGroup().also { column.addView(it, ui.lp(top = 12, bottom = 16)) }
        column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(softButton("Cancel") { done(null) }, LinearLayout.LayoutParams(0, ui.px(56), 1f).apply { marginEnd = ui.px(12) })
            addView(ui.mainButton(if (saving) "Saving…" else "Save") { save(name.text.toString(), column) },
                LinearLayout.LayoutParams(0, ui.px(56), 1f))
        })
    }

    private fun softButton(label: String, onClick: () -> Unit) = ui.text(label, 700, 18f).apply {
        gravity = Gravity.CENTER; background = ui.rounded(Brand.card, 28f)
        Brand.pressable(this); setOnClickListener { onClick() }
    }

    private fun categoryChips(column: LinearLayout): View = FlowLayout(a, ui.px(8)).apply {
        for (c in VaultCategory.entries) addView(ui.chip(c.title, null, c == category) {
            choice.onPicked(c) // from now on typing the name never changes the category
            name.removeCallbacks(reguess)
            if (!askTouched) ask = fromShare || c == VaultCategory.IDS
            build(column)
        })
    }

    /** The file (or the photos) being saved: a small picture or the type's tile, the name, type and size. */
    private fun preview(): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.px(12), ui.px(10), ui.px(16), ui.px(10)); minimumHeight = ui.px(64)
        background = ui.rounded(Brand.card, 18f)
        val first = sources.first()
        val tile = FrameLayout(a).apply { background = ui.rounded(Brand.raised, 12f); clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND }
        tile.addView(ui.iconView(Icons.fileType(first.mime), 24).apply { layoutParams = FrameLayout.LayoutParams(ui.px(24), ui.px(24), Gravity.CENTER) })
        addView(tile, LinearLayout.LayoutParams(ui.px(44), ui.px(44)).apply { marginEnd = ui.px(12) })
        if (first.mime.startsWith("image/")) Vault.worker.execute {
            val b: Bitmap? = runCatching {
                first.file?.let { Vault.decodeSmall(android.graphics.ImageDecoder.createSource(it), ui.px(44)) }
                    ?: first.uri?.let { Vault.decodeSmall(android.graphics.ImageDecoder.createSource(a.contentResolver, it), ui.px(44)) }
            }.getOrNull()
            if (b != null) tile.post { tile.removeAllViews(); tile.addView(ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(b) }) }
        }
        addView(ui.column().apply {
            addView(ui.text(if (sources.size > 1) "${sources.size} ${if (photos) "photos" else "files"}" else first.name ?: "Shared file", 650, 16.5f).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
            addView(ui.text(describe(), 500, 13f, Brand.muted), ui.lp(top = 4))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun describe(): String {
        val total = sources.sumOf { it.size.coerceAtLeast(0) }
        val type = VaultInsert.extension(sources.first().mime).uppercase().let { if (it == "BIN") "File" else it }
        return listOfNotNull(if (sources.size == 1) type else null, if (total > 0) VaultIndex.mb(total) else null).joinToString(", ")
    }

    private fun buildTooBig(column: LinearLayout, f: Vault.Incoming) {
        column.addView(preview(), ui.lp(bottom = 14))
        column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ui.iconView(R.drawable.ic_myna_warning, 20), LinearLayout.LayoutParams(ui.px(20), ui.px(20)).apply { marginEnd = ui.px(10); topMargin = ui.px(1) })
            addView(ui.text("This file is ${VaultIndex.mb(f.size)}. The Vault takes files up to ${VaultIndex.mb(VaultIndex.MAX_FILE)}, " +
                "so it was not saved. Share each page on its own, or a smaller PDF.", 500, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }, ui.lp(bottom = 18))
        column.addView(ui.mainButton("Close") { done(null) })
    }

    private fun save(name: String, column: LinearLayout) {
        if (saving) return
        saving = true
        build(column)
        val label = name.trim().ifEmpty { VaultCategory.nameFrom(sources.first().name) ?: if (photos) "Photos" else "Document" }
        val c = category; val p = pin; val k = ask; val separate = photos && !asOne || (!photos && sources.size > 1)
        Vault.worker.execute {
            val r = vault.addDocuments(sources, label, c, p, k, separate = separate)
            a.runOnUiThread {
                saving = false
                val ok = r.filterIsInstance<Vault.Added.Ok>()
                val refused = r.filterIsInstance<Vault.Added.Refused>()
                if (refused.isNotEmpty()) android.widget.Toast.makeText(a, refused.first().why, android.widget.Toast.LENGTH_LONG).show()
                if (ok.isNotEmpty()) {
                    android.widget.Toast.makeText(a, if (ok.size == 1) "Saved to your Vault" else "${ok.size} saved to your Vault", android.widget.Toast.LENGTH_SHORT).show()
                    done(ok.first().item.id)
                } else build(column)
            }
        }
    }

    private companion object {
        /** The pause after the last typed letter before the category is guessed again. */
        const val REGUESS_MS = 300L
    }
}
