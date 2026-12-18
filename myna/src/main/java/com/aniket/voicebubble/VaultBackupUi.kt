// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import java.util.Arrays
import javax.crypto.SecretKey

/**
 * The Vault tab's safety screens: the shield menu (12), Back up (07), Restore (08, s3) and "How this is kept safe"
 * (09). The passphrase lives only in its field and, between the save dialog and the write, in a CharArray that is
 * wiped as soon as the key is made; it is never stored. Key derivation (600,000 rounds) runs on its own thread
 * (Vault.backupWorker, never the one the keyboard needs) with a progress line.
 */
class VaultBackupUi(private val tab: VaultTab) {
    private val ui get() = tab.ui
    private val a get() = tab.a
    private val vault get() = tab.vault

    // ---- the menu and the sheet ------------------------------------------------------------

    fun safetyMenu() {
        val last = vault.lastBackup()
        ui.sheet(secure = true) { body, d ->
            body.addView(ui.text("Safety and backup", 800, 26f), ui.lp(bottom = 14))
            body.addView(tab.raisedGroup(
                tab.actionRow(R.drawable.ic_myna_backup, "Back up", if (last == 0L) "Never backed up" else "Last on ${tab.dateOf(last)}", tab.chevron()) {
                    d.dismiss(); tab.go(VaultTab.Page.Backup) },
                tab.actionRow(R.drawable.ic_myna_restore, "Restore a backup", right = tab.chevron()) { d.dismiss(); tab.go(VaultTab.Page.Restore) },
                tab.actionRow(R.drawable.ic_myna_info, "How this is kept safe", right = tab.chevron()) { d.dismiss(); safeSheet() },
                tab.actionRow(R.drawable.ic_myna_lock, "Lock now") { d.dismiss(); VaultSession.lock(); VaultAuth.lock() },
            ))
            // an unreadable vault set aside after its key was gone: deleted only here, with its own typed confirmation
            vault.setAsideCopies().forEach { f ->
                body.addView(tab.raisedGroup(tab.actionRow(R.drawable.ic_myna_delete, "Delete the old unreadable copy",
                    "Set aside on ${tab.dateOf(f.lastModified())}") { d.dismiss(); deleteSetAside(f) }), ui.lp(top = 12))
            }
        }
    }

    private fun deleteSetAside(f: java.io.File) {
        tab.typedConfirm("Delete the old unreadable copy?", "This deletes, for good, the old Vault that this phone can't open. " +
            "Only a backup file could bring those documents back. Your current Vault is not touched.", "delete", "Delete") {
            Vault.worker.execute {
                val ok = vault.deleteSetAside(f)
                a.runOnUiThread { tab.toast(if (ok) "The old copy is deleted" else "It could not be deleted. Try again."); tab.render() }
            }
        }
    }

    /**
     * What is and is not protected, in plain words (design 09). Every line is backed by the code (REVIEW-4, checked
     * again after its fixes): VaultStream / VaultFileKey (encryption, where the key is), VaultProvider + VaultStore's
     * releases (other apps), the backup rules and VaultBackup (backups), VaultSession (locking), FLAG_SECURE
     * (screenshots), MynaVaultAdapter / forKeyboard (Ask before pasting in the keyboard), VaultClip (copies).
     */
    fun safeSheet() {
        ui.sheet(secure = true) { body, d ->
            body.addView(ui.text("How this is kept safe", 800, 26f).apply { setLineSpacing(0f, 1.05f) }, ui.lp(bottom = 12))
            fun line(yes: Boolean, s: String) = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.px(8), 0, ui.px(8))
                addView(View(a).apply {
                    background = android.graphics.drawable.LayerDrawable(arrayOf(
                        ui.rounded(if (yes) Brand.MELON else Brand.text(26), 13f),
                        Mark(if (yes) Mark.Kind.CHECK_INK else Mark.Kind.CROSS, ui.dp)))
                }, LinearLayout.LayoutParams(ui.px(26), ui.px(26)).apply { marginEnd = ui.px(12) })
                addView(ui.text(s, 500, 15.5f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            body.addView(line(true, "Every document, picture, PDF and note, and the list of their names, is encrypted on this phone. " +
                lockedBy(vault.fileKey.protection())))
            body.addView(line(true, "Other apps can't read them. An app gets a document only when you paste or share it into that app"))
            body.addView(line(true, "With Ask before pasting, the keyboard shows only its name, and pastes it only after your fingerprint " +
                "or PIN, once"))
            body.addView(line(true, "Never in Google or computer backups of the phone. A backup file you make opens only with your passphrase"))
            body.addView(line(true, "The Vault locks when you leave Myna, when the screen goes off, and after 5 idle minutes"))
            body.addView(line(true, "No screenshots of it, and a blank card in Recents"))
            body.addView(line(true, "Details you copy stay out of Myna's clipboard history and are cleared after a minute"))
            body.addView(ui.label("Not protected"), ui.lp(top = 10, bottom = 2))
            body.addView(line(false, "Someone who knows your phone's PIN, or uses the phone while it is unlocked: pinned documents " +
                "without Ask before pasting paste for anyone"))
            body.addView(line(false, "An app or person with root, or an app with accessibility access: they see what you see"))
            body.addView(line(false, "A stolen phone that is switched on, if someone can get past its lock: the documents' key works " +
                "without your fingerprint and stays in Myna's memory while Myna runs" +
                if (android.os.Build.VERSION.SDK_INT >= 35) " (until the screen goes off)" else ""))
            body.addView(line(false, "Copies you share, paste or copy to the clipboard"))
            body.addView(ui.mainButton("Got it") { d.dismiss() }, ui.lp(top = 14))
        }
    }

    // ---- back up ---------------------------------------------------------------------------


    private var pass: CharArray? = null           // only between the save dialog and the write
    private var working: String? = null           // the progress line while a backup or restore runs
    private var result: String? = null

    private fun passField(): EditText = ui.field("Four or more words").apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        Brand.type(this, 550, 16.5f)              // a password input type switches to monospace: back to Bricolage
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        isSaveEnabled = false; isLongClickable = false
        contentDescription = "Passphrase"
        tab.sensitive(this)
    }

    private val backupField by lazy { passField() }
    private var hidden = false
    private var watcher: TextWatcher? = null

    fun buildBackup(column: LinearLayout) {
        tab.backRow(column)
        column.addView(ui.text("Back up", 800, 34f).apply { letterSpacing = -0.025f }, ui.lp(bottom = 16))
        val items = vault.items()
        val docs = items.count { it.kind != VaultIndex.Kind.SECRET }
        val pws = items.size - docs
        column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.px(16), 0, ui.px(16), 0); minimumHeight = ui.px(56); background = ui.rounded(Brand.card, 18f)
            addView(ui.iconView(R.drawable.ic_myna_backup, 22), LinearLayout.LayoutParams(ui.px(22), ui.px(22)).apply { marginEnd = ui.px(12) })
            addView(ui.text(listOfNotNull("$docs ${if (docs == 1) "document" else "documents"}", if (pws > 0) "$pws ${if (pws == 1) "password" else "passwords"}" else null)
                .joinToString(", "), 650, 16.5f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(ui.text(VaultIndex.mb(items.sumOf { it.size }), 500, 15f, Brand.muted))
        }, ui.lp(bottom = 18))

        working?.let { progress(column, it); return }
        result?.let { r ->
            column.addView(ui.text(r, 650, 17f), ui.lp(bottom = 18))
            column.addView(ui.mainButton("Done") { result = null; tab.home() })
            return
        }
        column.addView(ui.label("Passphrase"), ui.lp(bottom = 8))
        val field = backupField.also { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        val meter = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val word = ui.text("", 650, 13f)
        fun paintMeter() {
            val e = field.text ?: return
            val chars = CharArray(e.length).also { TextUtils.getChars(e, 0, e.length, it, 0) }
            val s = VaultBackup.strength(chars); Arrays.fill(chars, '\u0000')
            meter.removeAllViews()
            for (i in 1..4) meter.addView(View(a).apply { background = ui.rounded(if (i <= s) Brand.text else Brand.text(40), 2f) },
                LinearLayout.LayoutParams(0, ui.px(4), 1f).apply { if (i > 1) marginStart = ui.px(6) })
            word.text = if (e.isEmpty()) " " else VaultBackup.strengthWord(s)
        }
        column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(ui.text(if (hidden) "Show" else "Hide", 700, 15f).apply {
                gravity = Gravity.CENTER; minWidth = ui.px(56); minHeight = ui.px(48)
                setOnClickListener {
                    hidden = !hidden
                    field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                        if (hidden) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    Brand.type(field, 550, 16.5f)
                    text = if (hidden) "Show" else "Hide"
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, ui.px(56)).apply { marginStart = ui.px(4); bottomMargin = ui.px(12) })
        })
        column.addView(meter, ui.lp(top = 0, bottom = 6))
        column.addView(word, ui.lp(bottom = 14))
        watcher?.let { field.removeTextChangedListener(it) }
        watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { VaultSession.touch(); paintMeter() }
        }.also { field.addTextChangedListener(it) }
        paintMeter()
        column.addView(ui.text("Write it down. Nobody can open this backup without it, not even Myna, and it can't be reset.", 600, 15.5f), ui.lp(bottom = 8))
        column.addView(ui.text("Next, pick where to save it: Google Drive, Downloads or anywhere.", 500, 15f, Brand.text(220)), ui.lp(bottom = 22))
        column.addView(ui.mainButton("Save backup file") { startBackup(field) })
    }

    private fun startBackup(field: EditText) {
        val e = field.text ?: return
        val chars = CharArray(e.length).also { TextUtils.getChars(e, 0, e.length, it, 0) }
        if (VaultBackup.strength(chars) == 0) { Arrays.fill(chars, '\u0000'); tab.toast("Use at least ${VaultBackup.MIN_PASSPHRASE} characters"); return }
        pass?.let { Arrays.fill(it, '\u0000') }
        pass = chars
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
            .putExtra(Intent.EXTRA_TITLE, VaultBackup.fileName(date))
        if (!tab.startForResult(i, VaultTab.REQ_BACKUP)) { wipePass(); tab.toast("No place to save files on this phone") }
    }

    private fun wipePass() { pass?.let { Arrays.fill(it, '\u0000') }; pass = null }

    private fun writeBackup(uri: Uri) {
        val p = pass ?: return
        pass = null
        backupField.text?.clear()
        working = "Locking it with your passphrase…"
        tab.render()
        Vault.backupWorker.execute {
            val msg = try {
                val w = vault.backup(uri, p) { done, total ->
                    val pct = if (total > 0) (done * 100 / total).toInt() else 100
                    a.runOnUiThread { if (working != null) { working = "Writing the backup · $pct%"; tab.render() } }
                }
                "Backed up ${w.documents} ${if (w.documents == 1) "document" else "documents"}" +
                    (if (w.passwords > 0) " and ${w.passwords} ${if (w.passwords == 1) "password" else "passwords"}" else "") +
                    ". Keep the passphrase somewhere safe."
            } catch (e: Exception) {
                val removed = runCatching { android.provider.DocumentsContract.deleteDocument(a.contentResolver, uri) }.getOrDefault(false)
                VaultBackup.failedMessage(e.message == "password", removed, fileName(uri))
            } finally { Arrays.fill(p, '\u0000') }
            a.runOnUiThread { working = null; result = msg; tab.render() }
        }
    }

    /** The name the save dialog gave the file, for telling the user which one to delete. */
    private fun fileName(uri: Uri): String? = runCatching {
        a.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    private fun progress(column: LinearLayout, text: String) {
        column.addView(android.widget.ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true; indeterminateTintList = android.content.res.ColorStateList.valueOf(Brand.text)
        }, ui.lp(bottom = 10))
        column.addView(ui.text(text, 600, 16f), ui.lp(bottom = 8))
        column.addView(ui.text("Keep Myna open until it is done.", 500, 14f, Brand.text(220)))
    }

    // ---- restore ---------------------------------------------------------------------------

    private var restoreUri: Uri? = null
    private var restoreName: String? = null
    private var restoreSize = 0L
    private var wrong = false
    private var preview: VaultBackup.Preview? = null
    private var key: SecretKey? = null
    private val restoreField by lazy { passField().apply { hint = "Passphrase" } }

    private fun resetRestore() {
        restoreUri = null; restoreName = null; wrong = false; preview = null; key = null; result = null; restoreField.text?.clear()
    }

    fun buildRestore(column: LinearLayout) {
        tab.backRow(column)
        column.addView(ui.text("Restore", 800, 34f).apply { letterSpacing = -0.025f }, ui.lp(bottom = 16))
        working?.let { progress(column, it); return }
        result?.let { r ->
            column.addView(ui.text(r, 650, 17f), ui.lp(bottom = 18))
            column.addView(ui.mainButton("Done") { resetRestore(); tab.home() })
            return
        }
        val uri = restoreUri
        if (uri == null) {
            column.addView(ui.text("Pick the .mynabackup file you saved: from Google Drive, Downloads or wherever you put it.", 500, 16f), ui.lp(bottom = 20))
            column.addView(ui.mainButton("Choose the backup file") {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                if (!tab.startForResult(i, VaultTab.REQ_RESTORE)) tab.toast("No file picker on this phone")
            })
            return
        }
        column.addView(tab.actionRow(R.drawable.ic_myna_file, restoreName ?: "Backup file", VaultIndex.mb(restoreSize), null) {
            resetRestore(); tab.render() }, ui.lp(bottom = 16).also { })
        (column.getChildAt(column.childCount - 1)).background = ui.rounded(Brand.card, 18f)
        val p = preview
        if (p == null) {
            column.addView(ui.label("Passphrase"), ui.lp(bottom = 8))
            val field = restoreField.also { (it.parent as? android.view.ViewGroup)?.removeView(it) }
            field.background = if (wrong) android.graphics.drawable.GradientDrawable().apply {
                setColor(Brand.card); cornerRadius = 18 * ui.dp; setStroke(ui.px(2), ERROR) } else ui.rounded(Brand.card, 18f)
            column.addView(field)
            if (wrong) column.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(ui.iconView(R.drawable.ic_myna_warning, 18), LinearLayout.LayoutParams(ui.px(18), ui.px(18)).apply { marginEnd = ui.px(8); topMargin = ui.px(1) })
                addView(ui.text("That passphrase doesn't open this backup. Nothing was added.", 600, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }, ui.lp(bottom = 16))
            column.addView(ui.mainButton("Open backup") { check(uri, field) }, ui.lp(top = 8))
            return
        }
        // the preview: what will be added
        column.addView(ui.label("Will be added  ${p.newItems.size}"), ui.lp(bottom = 8))
        val counts = p.newItems.groupBy { if (it.kind == VaultIndex.Kind.SECRET) "Passwords" else VaultCategory.of(it.category).title }
        if (counts.isNotEmpty()) column.addView(ui.group(*counts.map { (g, list) ->
            val icon = if (g == "Passwords") R.drawable.ic_myna_key else Icons.category(VaultCategory.entries.first { it.title == g })
            tab.actionRow(icon, g, right = ui.text(list.size.toString(), 600, 16f).apply { fontFeatureSettings = "tnum" }, onClick = null)
        }.toTypedArray()))
        if (p.duplicates > 0) column.addView(ui.text("${p.duplicates} ${if (p.duplicates == 1) "is" else "are"} already here and will be skipped.",
            500, 15f, Brand.text(220)), ui.lp(top = 4, bottom = 16))
        if (p.newItems.isEmpty()) { column.addView(ui.mainButton("Done") { resetRestore(); tab.home() }, ui.lp(top = 8)); return }
        column.addView(ui.mainButton("Add ${p.newItems.size} to your Vault") { restore(uri, p) }, ui.lp(top = 8))
    }

    private fun check(uri: Uri, field: EditText, asked: Boolean = false) {
        val e = field.text ?: return
        if (e.isEmpty()) { tab.toast("Type the passphrase first"); return }
        // passwords already here can be told apart from the backup's only while they can be read: one unlock first, so
        // the preview does not list them as new (QA-device-3). Declined: the check runs anyway, the restore skips them.
        if (!asked && vault.items().any { it.kind == VaultIndex.Kind.SECRET } && !VaultAuth.fresh()) {
            VaultAuth.request(a, "To compare your passwords with the backup", fromKeyboard = false) { check(uri, field, asked = true) }
            return
        }
        val chars = CharArray(e.length).also { TextUtils.getChars(e, 0, e.length, it, 0) }
        wrong = false
        working = "Opening the backup with your passphrase…"
        tab.render()
        Vault.backupWorker.execute {
            val out: Any = try { vault.restoreCheck(uri, chars) { done, total ->
                val pct = if (total > 0) (done * 100 / total).toInt() else 100
                a.runOnUiThread { if (working != null) { working = "Checking every file · $pct%"; tab.render() } }
            } } catch (e: Exception) { e } finally { Arrays.fill(chars, '\u0000') }
            a.runOnUiThread {
                working = null
                when (out) {
                    is Pair<*, *> -> { preview = out.first as VaultBackup.Preview; key = out.second as SecretKey; field.text?.clear() }
                    is VaultBackup.WrongPassphrase -> wrong = true
                    is VaultBackup.TooNew -> result = "This backup was made by a newer Myna. Update Myna, then restore it. Nothing was added."
                    else -> result = "This backup is damaged or not a Myna backup, so nothing was added."
                }
                tab.render()
            }
        }
    }

    private fun restore(uri: Uri, p: VaultBackup.Preview) {
        val k = key ?: return
        val needsUnlock = p.newItems.any { it.kind == VaultIndex.Kind.SECRET } && !VaultAuth.fresh()
        if (needsUnlock) { VaultAuth.request(a, "To restore your passwords", fromKeyboard = false) { ok -> if (ok) restore(uri, p) }; return }
        working = "Adding to your Vault…"
        tab.render()
        Vault.backupWorker.execute {
            val msg = try {
                // the key is gone for good: the unreadable vault is moved aside intact (never deleted) and the backup goes
                // into a fresh one; only now, after the backup checked out and the user tapped Add
                val asideNow = vault.keyState() == VaultStore.KeyState.GONE
                if (asideNow) vault.setAsideUnreadable()
                val n = vault.restore(uri, k, p) { done, total ->
                    val pct = if (total > 0) (done * 100 / total).toInt() else 100
                    a.runOnUiThread { if (working != null) { working = "Adding to your Vault · $pct%"; tab.render() } }
                }
                (if (n == 0) "Nothing to add: everything in this backup is already in your Vault." else "Added $n to your Vault.") + if (asideNow) " The old Vault that can't be opened is kept aside on this phone; " +
                    "you can delete it in Safety and backup." else ""
            } catch (e: Exception) {
                (e.message?.takeIf { it.startsWith("Phone storage") }) ?: "Nothing was added: the backup could not be read to the end."
            }
            a.runOnUiThread { working = null; preview = null; key = null; result = msg; tab.render() }
        }
    }

    fun onResult(code: Int, ok: Boolean, data: Intent?) {
        // only content:// from another app's provider: never a file:// path or one of Myna's own (REVIEW-4 minor 13)
        val uri = data?.data?.takeIf { VaultUris.acceptable(it, a.packageName) }
        if (ok && data?.data != null && uri == null) tab.toast("Myna can't use that place. Pick Drive, Downloads or another app.")
        when (code) {
            VaultTab.REQ_BACKUP -> if (ok && uri != null) {
                val needsUnlock = vault.items().any { it.kind == VaultIndex.Kind.SECRET } && !VaultAuth.fresh()
                if (needsUnlock) VaultAuth.request(a, "To back up your passwords", fromKeyboard = false) { yes ->
                    if (yes) writeBackup(uri) else {
                        wipePass()
                        val removed = runCatching { android.provider.DocumentsContract.deleteDocument(a.contentResolver, uri) }.getOrDefault(false)
                        if (!removed) tab.toast("Not backed up. Delete the empty ${fileName(uri) ?: "backup file"} where you saved it.")
                    }
                } else writeBackup(uri)
            } else wipePass()
            VaultTab.REQ_RESTORE -> if (ok && uri != null) {
                resetRestore()
                restoreUri = uri
                runCatching {
                    a.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                        if (it.moveToFirst()) { restoreName = it.getString(0); if (!it.isNull(1)) restoreSize = it.getLong(1) }
                    }
                }
                tab.render()
            }
        }
    }

    companion object {
        private val ERROR by lazy { android.graphics.Color.rgb(179, 38, 30) }

        /** Where the key that opens the documents is locked, in words; [protection] from VaultFileKey (null: no key yet). */
        fun lockedBy(protection: String?): String = when (protection) {
            null -> "Their key is made with your first document."
            "StrongBox" -> "Their key is locked by a key in this phone's StrongBox chip, which never leaves it."
            "Secure hardware" -> "Their key is locked by a key in this phone's secure hardware, which never leaves it."
            else -> "Their key is locked by Android's key store on this phone (this phone has no secure hardware for it)."
        }
    }
}
