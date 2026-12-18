// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * "Save to Myna Vault" in the share sheet of any app (DigiLocker, Files, Gallery, a PDF viewer): a sheet over the app
 * that shared, with only what is being saved, its name, category, Pin to keyboard and Ask before pasting (on by
 * default here, for files and for shared text alike: a bank SMS or recovery codes then paste only after an unlock made
 * for that item). It needs no unlock because it shows nothing else of the vault; what is saved is sealed at once.
 * A keyboard's word export or a chat zip is never saved here: it goes on to the words import (VaultShareRoute).
 */
class VaultShareActivity : Activity() {
    private lateinit var ui: Ui

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        Look.override(base)?.let { applyOverrideConfiguration(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        Brand.dark = Look.isDark(this)
        ui = Ui(this)
        val vault = Vault.get(this)
        val i = intent
        val uris = streams(i)
        val parts = uris.map { vault.describe(it) }
        val text = if (uris.isEmpty()) i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() } else null
        when (VaultShareRoute.routeAll(parts.map { it.mime to it.name }, text != null)) {
            VaultShareRoute.To.WORDS_IMPORT -> { forwardToImport(i); return }
            VaultShareRoute.To.NOTHING -> { finish(); return }
            VaultShareRoute.To.VAULT -> Unit
        }
        val body = ui.column(20).apply {
            setPadding(ui.px(20), ui.px(14), ui.px(20), ui.px(24))
            background = android.graphics.drawable.GradientDrawable().apply {
                // the app's ground, like the save sheet inside the app: the name field and the chips are card-coloured,
                // and on a card-coloured sheet they had no edge at all (QA-device-3)
                setColor(Brand.ground)
                cornerRadii = floatArrayOf(28 * ui.dp, 28 * ui.dp, 28 * ui.dp, 28 * ui.dp, 0f, 0f, 0f, 0f)
            }
        }
        val content = ui.column()
        if (text != null) textForm(content, i.getStringExtra(Intent.EXTRA_SUBJECT), text)
        else VaultSaveForm(ui, parts.take(VaultIndex.MAX_PAGES), fromShare = true) { finish() }.build(content)
        body.addView(View(this).apply { background = ui.rounded(Brand.text(64), 3f) },
            LinearLayout.LayoutParams(ui.px(40), ui.px(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = ui.px(16) })
        body.addView(content)
        val root = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.argb(115, 0, 0, 0))
            filterTouchesWhenObscured = true          // no tapjacking over Save
            setOnClickListener { finish() }
        }
        root.addView(ScrollView(this).apply {
            isFillViewport = false; isVerticalScrollBarEnabled = false
            addView(body.apply { isClickable = true })
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        root.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            body.setPadding(ui.px(20), ui.px(14), ui.px(20), ui.px(24) + insets.systemWindowInsetBottom)
            insets
        }
        setContentView(root)
    }

    /** The shared files, only content:// from another app (VaultUris: never file:// or Myna's own providers). */
    private fun streams(i: Intent): List<Uri> = allStreams(i).filter { VaultUris.acceptable(it, packageName) }

    private fun allStreams(i: Intent): List<Uri> {
        @Suppress("DEPRECATION")
        return when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
            Intent.ACTION_SEND_MULTIPLE -> (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)) ?: emptyList()
            else -> emptyList()
        }
    }

    /** A word list or a chat export: on to MainActivity's import, with the same read grant. */
    private fun forwardToImport(i: Intent) {
        val uri = streams(i).firstOrNull()
        if (uri != null) runCatching {
            startActivity(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType(i.type)
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = android.content.ClipData.newRawUri("", uri) })
        }
        finish()
    }

    /** Shared plain text (not a file): saved as a note. */
    private fun textForm(column: LinearLayout, subject: String?, text: String) {
        column.addView(ui.text("Save to Myna Vault", 800, 24f), ui.lp(bottom = 14))
        column.addView(ui.text(text.take(300), 500, 15f).apply {
            background = ui.rounded(Brand.raised, 18f); setPadding(ui.px(16), ui.px(14), ui.px(16), ui.px(14)); maxLines = 6
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, ui.lp(bottom = 14))
        val name = ui.quietName(ui.field("Name (optional)").apply { setText(subject?.take(VaultIndex.MAX_LABEL) ?: "") })
        column.addView(name)
        var pin = true
        var ask = true                                  // REVIEW-4 M3: shared text asks before pasting, like every share
        column.addView(ui.group(
            ui.setting("Pin to keyboard", "Paste it from the keyboard's Vault", ui.switch(pin) { pin = it }),
            ui.setting("Ask before pasting", "Fingerprint or PIN before the keyboard pastes it", ui.switch(ask) { ask = it }),
        ))
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ui.text("Cancel", 700, 18f).apply { gravity = Gravity.CENTER; background = ui.rounded(Brand.card, 28f); setOnClickListener { finish() } },
                LinearLayout.LayoutParams(0, ui.px(56), 1f).apply { marginEnd = ui.px(12) })
            addView(ui.mainButton("Save") {
                when (val r = Vault.get(this@VaultShareActivity).addText(name.text.toString(), text, VaultCategory.guess(name.text.toString()), pin, askPaste = ask)) {
                    is Vault.Added.Ok -> { android.widget.Toast.makeText(this@VaultShareActivity, "Saved to your Vault", android.widget.Toast.LENGTH_SHORT).show(); finish() }
                    is Vault.Added.Refused -> android.widget.Toast.makeText(this@VaultShareActivity, r.why, android.widget.Toast.LENGTH_LONG).show()
                }
            }, LinearLayout.LayoutParams(0, ui.px(56), 1f))
        }, ui.lp(top = 4))
    }
}
