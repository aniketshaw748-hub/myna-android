// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import com.aniket.voicebubble.Vault
import com.aniket.voicebubble.VaultTab
import com.aniket.voicebubble.VaultAuth
import com.aniket.voicebubble.VaultCrypto
import com.aniket.voicebubble.VaultIndex
import com.aniket.voicebubble.VaultInsert
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.databinding.ClipboardSuggestionBinding
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.ToolbarKey
import java.nio.CharBuffer
import java.util.Arrays

/**
 * Myna: the keyboard's side of the vault (com.aniket.voicebubble.Vault): putting a pinned thing into the box.
 *
 * - Text: typed like a pasted clip.
 * - Password: typed with commitText straight into the box, never through the clipboard, never into the clipboard
 *   history, never learned (it bypasses InputLogic.onTextInput and the suggestion restart after it). It needs an
 *   unlock made for the vault in the last 30 s; else [VaultAuth] shows Android's prompt in its own small screen.
 *   That screen takes the focus, so the box's input ends and starts again around it: the keyboard remembers "type
 *   item X into this box" for [PENDING_MS] (in memory only), and types it when the same box is back. A different
 *   box gets a one-tap "Paste <name>" chip instead (never typed into a box the user didn't pick). When the app came
 *   back without a box ("Tap the box to paste", Chrome), the box that comes next is never typed into either: it
 *   may be another page or tab with the same field id (REVIEW-2 N-M1), so it gets the chip too. A waiting paste
 *   is dropped when the keys stay hidden for a moment, when the screen goes off, and after [PENDING_MS].
 * - Picture or file: the box's accepted types decide (VaultInsert.plan): commitContent with a read grant; a picture
 *   converted to PNG/JPEG for a box that takes only those; otherwise it goes on the clipboard as a URI and the user
 *   is told plainly that this app does not take files from keyboards (Share is in the item's long-press menu).
 *   The app reads it through VaultProvider, which decrypts it into a pipe (the files are sealed, VaultStream).
 * - "Ask before pasting" (IDs and anything shared into Myna by default): text, a detail, a picture or a file of such
 *   an item is only decrypted through a release made for that one paste (VaultStore.release: one open of that one
 *   target, within a minute, made while an unlock for the vault is fresh; VaultStore.openForPaste checks it at the
 *   decrypt, not just here). Without a fresh unlock the tap shows the prompt; after it the user taps the item again.
 *   The keyboard never shows a gated item's picture, words or detail values (Myna: REVIEW-4 M4).
 *
 * Nothing here logs a password, a name or a username (debug builds log fixed step names only, [trace]), and nothing
 * about vault items reaches analytics.
 */
object MynaVault {
    private const val PENDING_MS = 60_000L
    /** How long a vault file put on the clipboard stays there ([toClipboard]). */
    private const val CLIPBOARD_FILE_MS = 60_000L

    private class Pending(val id: String, val pkg: String?, val fieldId: Int, val inputType: Int, val at: Long) {
        var unlocked = false
        var restarted = false
        var hinted = false
    }

    private var pending: Pending? = null
        set(v) { field = v; v?.let { armExpiry(it) } }
    private var chip: Pending? = null      // unlocked, but the box changed: offer it as a chip instead
        set(v) { field = v; v?.let { armExpiry(it) } }
    private var chipConfirming: Pending? = null // the chip was tapped once in a normal box: the next tap types
    private var lastIme: LatinIME? = null  // for the timers below; the keyboard service lives as long as the process

    /** How long the keys may stay hidden before a waiting paste is dropped. */
    private const val HIDDEN_MS = 3_000L

    /** At [PENDING_MS] after the tap the waiting paste (or its chip) goes, on time, not only when next looked at. */
    private fun armExpiry(p: Pending) {
        val ime = lastIme ?: return
        val left = (p.at + PENDING_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        ime.mHandler.postDelayed({ if (pending === p || chip === p) drop(ime, "expired") }, left + 50)
    }

    /** Forgets the waiting paste and its chip (memory only: an id and a box, never a value). */
    private fun drop(ime: LatinIME, why: String) {
        if (pending == null && chip == null) return
        trace("dropped: $why")
        pending = null
        val hadChip = chip != null
        chip = null
        chipConfirming = null
        if (hadChip) runCatching { ime.clipboardHistoryManager.removeClipboardSuggestion() }
    }

    /** Myna: StuffReceiver, the screen went off. */
    @JvmStatic
    fun onScreenOff(ime: LatinIME) = drop(ime, "screen off")

    private fun vault(c: Context) = Vault.get(c)

    /** The keyboard service behind a view's context (the keyboard's views sit in theme wrappers around it). */
    @JvmStatic
    fun imeOf(c: Context?): LatinIME? {
        var x = c
        while (x != null) {
            if (x is LatinIME) return x
            x = (x as? android.content.ContextWrapper)?.baseContext ?: return null
        }
        return null
    }
    private fun toast(s: String) = KeyboardSwitcher.getInstance().showToast(s, false)

    /** What the user is asked before a password is typed into a box that is not a password field (every time). */
    const val CONFIRM_VISIBLE = "Type this password into a normal text box? It will be visible."

    /**
     * True when typing [item] here needs the user's yes first ([CONFIRM_VISIBLE], Type / Cancel): a password (not its
     * username) into a box that is not a password field. Asked every time, whether or not the vault was just unlocked.
     */
    fun needsVisibleConfirm(ime: LatinIME, item: VaultIndex.Item, username: Boolean = false): Boolean =
        item.kind == VaultIndex.Kind.SECRET && !username && !isPasswordBox(ime.currentInputEditorInfo)

    private fun isPasswordBox(ei: EditorInfo?): Boolean {
        val t = ei?.inputType ?: return false
        return InputTypeUtils.isPasswordInputType(t) || InputTypeUtils.isVisiblePasswordInputType(t)
    }

    /**
     * A tap on a vault tile. [username]: the small button on a password tile, types its username. [confirmedVisible]:
     * the user said yes to [CONFIRM_VISIBLE]; without it a password is never typed into a box that is not a password field.
     */
    fun insert(ime: LatinIME, item: VaultIndex.Item, username: Boolean = false, confirmedVisible: Boolean = false) {
        when (item.kind) {
            VaultIndex.Kind.TEXT -> if (unlockedFor(ime, item, com.aniket.voicebubble.VaultStore.page(0))) insertText(ime, item)
            VaultIndex.Kind.SECRET ->
                if (username) { if (item.username.isNotEmpty()) typeRaw(ime, item.username.toCharArray()) }
                else if (confirmedVisible || !needsVisibleConfirm(ime, item)) typeSecret(ime, item)
            VaultIndex.Kind.IMAGE, VaultIndex.Kind.FILE -> insertFile(ime, item)
        }
    }

    /**
     * An item behind "Ask before pasting": true when it may be pasted now, and then [target] of it (a page, its
     * converted picture, a detail) is released for exactly one open by this paste (VaultStore.release); else the
     * unlock prompt shows, and after it the user taps the item again.
     */
    private fun unlockedFor(ime: LatinIME, item: VaultIndex.Item, target: String): Boolean {
        val v = vault(ime)
        if (!item.askPaste) return true
        if (VaultAuth.fresh() && v.store.release(item.id, target)) return true
        KeyboardSwitcher.getInstance().resetKeyboardStateToAlphabet()   // the prompt's PIN box gets the letter keys
        VaultAuth.request(ime, "To paste ${item.label}", fromKeyboard = true) { ok ->
            toast(if (ok) "Unlocked. Tap ${item.label} again to paste it." else "Not unlocked. Nothing was pasted.")
        }
        return false
    }

    /**
     * A detail of a pinned document (DL number, Valid till), typed like a paste; [masked]: an Aadhaar number as
     * XXXX XXXX 1234 (no unlock needed for that one). Never learned: committed as typed, like a password.
     */
    fun insertDetail(ime: LatinIME, item: VaultIndex.Item, index: Int, masked: Boolean) {
        val d = item.details.getOrNull(index) ?: return
        val value = if (masked) d.masked ?: com.aniket.voicebubble.VaultCategory.maskAadhaar(d.value) ?: return else {
            if (!unlockedFor(ime, item, com.aniket.voicebubble.VaultStore.detail(index))) return
            // the value from the vault itself, behind the gate (a gated item's list entry carries none)
            vault(ime).detailForPaste(item.id, index) ?: return
        }
        typeRaw(ime, value.toCharArray())
        markUsed(vault(ime), item.id)
    }

    /** A pinned text: read on the vault's thread, typed like a paste if the box is still the same. */
    private fun insertText(ime: LatinIME, item: VaultIndex.Item) {
        val v = vault(ime)
        val ei = ime.currentInputEditorInfo
        Vault.worker.execute {
            val text = v.readText(item.id) ?: return@execute
            ime.mHandler.post {
                if (ime.currentInputEditorInfo !== ei) return@post   // the box changed meanwhile
                ime.onTextInput(text)
                markUsed(v, item.id)
            }
        }
    }

    /** The index file is written on the vault's thread, never while typing. */
    private fun markUsed(v: Vault, id: String) = Vault.worker.execute { v.markUsed(id) }

    // ---- passwords -----------------------------------------------------------------------

    private const val LOST = "Saved passwords can't be read: this phone no longer has their key. Delete them in the Vault (Passwords) and save them again."

    /**
     * Types the password of [item] into the box the user tapped in. The Keystore decrypt (hundreds of ms on StrongBox)
     * runs on the vault's thread; the typing happens back on the main thread, only if that same box still has the input.
     */
    private fun typeSecret(ime: LatinIME, item: VaultIndex.Item) {
        lastIme = ime
        val v = vault(ime)
        val ei = ime.currentInputEditorInfo
        val box = Pending(item.id, ei?.packageName, ei?.fieldId ?: 0, ei?.inputType ?: 0, SystemClock.elapsedRealtime())
        val fresh = VaultAuth.fresh()
        Vault.worker.execute {
            val lost = v.secretsLost()
            val r = if (!lost && fresh) v.revealSecret(item.id) else null
            ime.mHandler.post { onSecretRead(ime, v, item, box, lost, r) }
        }
    }

    private fun onSecretRead(ime: LatinIME, v: Vault, item: VaultIndex.Item, box: Pending, lost: Boolean,
                             r: VaultCrypto.Result<CharArray>?) {
        if (lost) { toast(LOST); return }
        val ei = ime.currentInputEditorInfo
        val sameBox = ime.currentInputStarted && ei != null && sameBox(box, ei)
        when (r) {
            is VaultCrypto.Result.Ok -> {
                if (sameBox) { typeRaw(ime, r.value, secret = true); markUsed(v, item.id) }
                else { Arrays.fill(r.value, '\u0000'); toast("The text box changed. Nothing was typed.") }
                return
            }
            null, VaultCrypto.Result.NeedsAuth -> Unit             // not unlocked lately, or the key's own window ran out
            VaultCrypto.Result.KeyGone -> { toast(LOST); return }
            VaultCrypto.Result.NoLock -> { toast("Set a screen lock to use passwords"); return }
            VaultCrypto.Result.Corrupt -> { toast("This password could not be read"); return }
        }
        if (!sameBox) return // asked for one box: the unlock is never spent on another
        val p = box
        pending = p
        chip = null
        // the unlock prompt's PIN box gets these keys: show the letters/numbers, not the clipboard panel (QA: the PIN
        // box opened on the Vault page, with no number keys until ABC was tapped)
        KeyboardSwitcher.getInstance().resetKeyboardStateToAlphabet()
        VaultAuth.request(ime, "To paste ${item.label}", fromKeyboard = true) { ok ->
            if (pending !== p) return@request
            if (!ok) { pending = null; toast("Not unlocked. Nothing was typed."); return@request }
            p.unlocked = true
            // the box's input usually starts again right away (onStartInput); if it never ended, finish from here
            // a fallback only (the box's input normally restarts first, then onStartInput types); complete() itself waits
            // while the unlock screen still holds the input, so this may be short (was 900 ms)
            ime.mHandler.postDelayed({ if (!p.restarted && ime.currentInputStarted) complete(ime) }, 600)
        }
    }

    /** Myna: LatinIME.onStartInputInternal. The box is back after the unlock screen: show the keys, type soon. */
    @JvmStatic
    fun onStartInput(ime: LatinIME) {
        // a password box opens the clipboard panel on the Vault page (ClipboardHistoryView.defaultPage asks the index):
        // read the index file now on the vault's thread, so that question never reads a file on the main thread
        if (isPasswordBox(ime.currentInputEditorInfo)) { val v = vault(ime); Vault.worker.execute { v.items() } }
        val p = pending ?: return
        if (!p.unlocked) return
        p.restarted = true
        if (!ime.isInputViewShown) ime.mHandler.post { if (pending === p) ime.requestShowSelf(0) }
        ime.mHandler.postDelayed({ complete(ime) }, 600)   // the keys may stay hidden: type anyway into the same box
    }

    /** Myna: LatinIME.onStartInputViewInternal. */
    @JvmStatic
    fun onStartInputView(ime: LatinIME) {
        // a moment later: Chrome dropped a commit sent while its page was still focusing the box (QA)
        if (pending?.unlocked == true) ime.mHandler.postDelayed({ complete(ime) }, 250)
    }

    /** Debug builds only: which way a waiting password went (never the password, never the item's name). */
    private fun trace(step: String) { if (helium314.keyboard.latin.define.DebugFlags.DEBUG_ENABLED) android.util.Log.d("MynaVault", step) } // steps only, never a label or value

    /**
     * Myna: LatinIME.onFinishInputViewInternal. The keys are going: no secure flag left behind. If they stay hidden
     * for [HIDDEN_MS], a waiting paste is dropped (the user went elsewhere), except while it legitimately waits with
     * the keys down: the unlock prompt still open, or the app back without a box ("Tap the box to paste").
     */
    @JvmStatic
    fun onFinishInputView(ime: LatinIME) {
        setSecure(ime, false)
        if (pending == null && chip == null) return
        ime.mHandler.postDelayed({
            if (ime.isInputViewShown) return@postDelayed
            val p = pending
            val waiting = p != null && (!p.unlocked || isPageWithoutBox(ime, p))
            if (waiting) { chip = null; chipConfirming = null } else drop(ime, "keys hidden")
        }, HIDDEN_MS)
    }

    /** The app the password is for has the input but no box (Chrome after the unlock screen, until a box is tapped). */
    private fun isPageWithoutBox(ime: LatinIME, p: Pending): Boolean {
        val ei = ime.currentInputEditorInfo ?: return false
        return ime.currentInputStarted && ei.inputType == android.text.InputType.TYPE_NULL && ei.packageName == p.pkg
    }

    private fun complete(ime: LatinIME) {
        val p = pending ?: return
        if (!p.unlocked) return
        val ei = ime.currentInputEditorInfo
        // the unlock screen itself (no editor, our own package) can hold the input for a moment after the prompt:
        // keep waiting for the real box instead of spending the unlock on a chip
        if (ei != null && ei.inputType == android.text.InputType.TYPE_NULL && ei.packageName == ime.packageName
            && p.pkg != ime.packageName && SystemClock.elapsedRealtime() - p.at <= PENDING_MS) return
        // Myna QA: Chrome gives the input back to the page without a box (TYPE_NULL) after the unlock screen; the
        // password box comes back only when it is tapped. Wait for that tap (same box: typed; another box: the chip)
        if (ei != null && ei.inputType == android.text.InputType.TYPE_NULL && ei.packageName == p.pkg
            && SystemClock.elapsedRealtime() - p.at <= PENDING_MS) {
            trace("wait: page without a box")
            if (!p.hinted) { p.hinted = true; vault(ime).item(p.id)?.let { toast("Tap the box to paste ${it.label}") } }
            return
        }
        pending = null
        if (SystemClock.elapsedRealtime() - p.at > PENDING_MS) return
        val item = vault(ime).item(p.id) ?: return
        // REVIEW-2 N-M1: after the wait for a box, "the same box" proves nothing (Chrome gives every field of every tab
        // one field id): never typed on its own, the user taps the chip (which asks first in a normal box)
        if (p.hinted) {
            trace("after the wait: chip")
            chip = p
            ime.setNeutralSuggestionStrip()
            return
        }
        if (!ime.currentInputStarted || ei == null || !sameBox(p, ei)) {
            trace("another box: chip")
            chip = p                                       // another box: ask with a chip, don't type
            ime.setNeutralSuggestionStrip()
            return
        }
        val v = vault(ime)
        Vault.worker.execute {                             // the decrypt off the main thread, the typing back on it
            val r = v.revealSecret(item.id)
            ime.mHandler.post {
                val now = ime.currentInputEditorInfo
                val stillSameBox = ime.currentInputStarted && now != null && sameBox(p, now)
                when (r) {
                    is VaultCrypto.Result.Ok ->
                        if (stillSameBox) { trace("same box: typed"); typeRaw(ime, r.value, secret = true); markUsed(v, item.id) }
                        else { trace("box changed during the read: chip"); Arrays.fill(r.value, '\u0000'); chip = p; ime.setNeutralSuggestionStrip() }
                    VaultCrypto.Result.NeedsAuth -> { trace("key window over: chip"); chip = p; ime.setNeutralSuggestionStrip() }   // too slow: one more tap, one more unlock
                    else -> { trace("unreadable"); toast("This password could not be read") }
                }
            }
        }
    }

    private fun sameBox(p: Pending, ei: EditorInfo) = p.pkg == ei.packageName && p.fieldId == ei.fieldId && p.inputType == ei.inputType

    /**
     * Commits [chars] into the box as they are and zeroes them. Not through InputLogic.onTextInput: no autocorrect
     * of the word before, no suggestions restarted on the inserted text, nothing for the dictionaries to learn.
     * A word being typed is finished as typed first.
     */
    private fun typeRaw(ime: LatinIME, chars: CharArray, secret: Boolean = false) {
        try {
            // a dictation watch on this box would read the password back and could learn it as a "fix"
            if (secret) MynaLearn.onPrivateSession()
            val logic = ime.mInputLogic
            if (logic.composingLength > 0) logic.finishInput()
            // REVIEW-2 N-M2: a word equal to it is never learned or resumed anywhere (a salted hash, never the value)
            if (secret) MynaSecretSession.rememberSecret(chars)
            val c = logic.mConnection
            val at = c.expectedSelectionStart
            c.beginBatchEdit()
            c.commitText(CharBuffer.wrap(chars), 1)
            c.endBatchEdit()
            val ei = ime.currentInputEditorInfo
            if (secret && !isPasswordBox(ei)) {
                // a password in a normal box: nothing in this box is learned from now on (MynaSecretSession), so it can
                // never become a word, the context of the next word, a phrase, an emoji trigger or letter counts; and a
                // word touching where it went is never resumed into the strip (backspacing into it)
                MynaSecretSession.start(ei?.packageName, ei?.fieldId ?: 0, ei?.inputType ?: 0, at, chars.size)
                MynaKeyTargets.forgetHeld()
                ime.mynaReloadSettingsForSecret()
            }
            ime.setNeutralSuggestionStrip()
        } finally {
            Arrays.fill(chars, '\u0000')
        }
    }

    /** Myna: the "Paste <name>" chip, first in ClipboardHistoryManager.getClipboardSuggestionView; null when there is none. */
    @JvmStatic
    fun suggestionView(ime: LatinIME, parent: ViewGroup): View? {
        val p = chip ?: return null
        if (SystemClock.elapsedRealtime() - p.at > PENDING_MS) { chip = null; return null }
        val item = vault(ime).item(p.id) ?: run { chip = null; return null }
        // only in the app the password was asked for: never offered in another app's box (it stays for when that app is back)
        if (ime.currentInputEditorInfo?.packageName != p.pkg) return null
        val binding = ClipboardSuggestionBinding.inflate(LayoutInflater.from(ime), parent, false)
        val colors = Settings.getValues().mColors
        val textView = binding.clipboardSuggestionText
        val icon = KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.PASTE.name.lowercase())
        icon?.setBounds(0, 0, textView.lineHeight, textView.lineHeight)
        textView.setCompoundDrawablesRelative(icon, null, null, null)
        KeyboardTypeface.applyToTextView(textView)
        textView.text = if (chipConfirming === p) "Type it visibly? Tap again" else "Paste ${item.label}"
        textView.setTextColor(colors.get(ColorType.KEY_TEXT))
        icon?.let { colors.setColor(it, ColorType.CLIPBOARD_SUGGESTION_ICON) }
        textView.setOnClickListener {
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            // not a password field: the first tap only asks ([CONFIRM_VISIBLE]), a second tap types; the x cancels
            if (needsVisibleConfirm(ime, item) && chipConfirming !== p) {
                chipConfirming = p
                textView.text = "Type it visibly? Tap again"
                toast(CONFIRM_VISIBLE)
                return@setOnClickListener
            }
            chip = null
            chipConfirming = null
            ime.clipboardHistoryManager.removeClipboardSuggestion()
            typeSecret(ime, item)
        }
        val close = binding.clipboardSuggestionClose
        close.setImageDrawable(KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
        close.scaleX = 0.8f; close.scaleY = 0.8f
        close.setOnClickListener { chip = null; chipConfirming = null; ime.clipboardHistoryManager.removeClipboardSuggestion() }
        colors.setColor(close, ColorType.REMOVE_SUGGESTION_ICON)
        colors.setBackground(binding.root, ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)
        return binding.root
    }

    // ---- pictures and files --------------------------------------------------------------

    private fun insertFile(ime: LatinIME, item: VaultIndex.Item) {
        val ei = ime.currentInputEditorInfo ?: return
        val declared = EditorInfoCompat.getContentMimeTypes(ei).toList()
        val plan = VaultInsert.plan(item.mime, declared)
        // a gated item: exactly the one target this paste hands over is released, for one open by the app
        val target = if (plan is VaultInsert.Plan.Convert) com.aniket.voicebubble.VaultStore.CONVERTED else com.aniket.voicebubble.VaultStore.page(0)
        if (!unlockedFor(ime, item, target)) return
        when (plan) {
            is VaultInsert.Plan.Commit ->
                if (commit(ime, ei, Vault.uri(item.id), item.label, plan.mime)) markUsed(vault(ime), item.id)
                else toClipboard(ime, item, ei)
            // converted in memory by VaultProvider as the app reads it (never a file on disk)
            is VaultInsert.Plan.Convert ->
                if (commit(ime, ei, Vault.outUri(item.id, plan.mime), item.label, plan.mime)) markUsed(vault(ime), item.id)
                else toClipboard(ime, item, ei)
            VaultInsert.Plan.Clipboard -> toClipboard(ime, item, ei)
        }
    }

    private fun commit(ime: LatinIME, ei: EditorInfo, uri: Uri, label: String, mime: String): Boolean {
        val ic = ime.currentInputConnection ?: return false
        val info = InputContentInfoCompat(uri, ClipDescription(label, arrayOf(mime)), null)
        return try {
            InputConnectionCompat.commitContent(ic, ei, info, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        } catch (e: Exception) { false }
    }

    /** The app takes no files from keyboards here: the file goes on the clipboard (as a URI it may read), and we say so. */
    private fun toClipboard(ime: LatinIME, item: VaultIndex.Item, ei: EditorInfo) {
        val app = appName(ime, ei.packageName)
        try {
            val cm = ime.getSystemService(ClipboardManager::class.java) ?: return
            val uri = Vault.uri(item.id)
            cm.setPrimaryClip(ClipData(ClipDescription(item.label, arrayOf(item.mime)), ClipData.Item(uri)))
            // the granted URI would stay readable by any app that may read the clipboard: gone after a minute, if it
            // is still the clip (anything the user copied since is left alone)
            ime.mHandler.postDelayed({
                runCatching { if (cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri == uri) cm.clearPrimaryClip() }
            }, CLIPBOARD_FILE_MS)
            toast("$app does not take files from keyboards. Copied for a minute: paste it, or hold the item for Share.")
        } catch (e: Exception) {
            toast("$app does not take files from keyboards. Hold the item for Share.")
        }
    }

    /** True for a clip the vault put on the clipboard: ClipboardHistoryManager keeps it out of the clipboard history. */
    @JvmStatic
    fun isVaultUri(uri: Uri?) = uri?.authority == Vault.AUTHORITY

    private fun appName(c: Context, pkg: String?): String {
        if (pkg == null) return "This app"
        return try {
            c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString().ifBlank { "This app" }
        } catch (e: Exception) { "This app" }
    }

    /** The system share sheet for a pinned picture or file, with a read grant for that one URI. */
    fun share(c: Context, item: VaultIndex.Item) {
        if (!unlockedFor(imeOf(c) ?: return, item, com.aniket.voicebubble.VaultStore.page(0))) return
        val uri = Vault.uri(item.id)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = item.mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData(ClipDescription(item.label, arrayOf(item.mime)), ClipData.Item(uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            c.startActivity(Intent.createChooser(send, "Share ${item.label}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) { toast("Nothing on this phone can share that") }
    }

    /** Opens the app's Vault tab (Add, Rename, Show): the keys hide first, as for any screen of the app. */
    fun openApp(ime: LatinIME, open: String?, id: String? = null) {
        ime.requestHideSelf(0)
        VaultTab.start(ime, open, id)
    }

    // ---- pinning from the clipboard ------------------------------------------------------

    /** Pins a text clip. */
    fun pinText(ime: LatinIME, text: String) {
        val r = vault(ime).addText("", text)   // the name: its first line, cut at a word (Vault.textLabel)
        toast(if (r is Vault.Added.Refused) r.why else "Pinned to the vault")
    }

    /** Pins a clipboard picture or file (copied; the clip itself still expires as usual). */
    fun pinFile(ime: LatinIME, file: java.io.File, label: String?, mime: String?) {
        val v = vault(ime)
        Vault.worker.execute {
            val r = v.addFromFile(file, label?.takeIf { it.isNotBlank() } ?: "Screenshot", mime)
            ime.mHandler.post { toast(if (r is Vault.Added.Refused) r.why else "Pinned to the vault") }
        }
    }

    // ---- the secure flag -----------------------------------------------------------------

    /**
     * FLAG_SECURE on the keyboard's own window while the Vault page shows: screenshots and screen sharing of the
     * keys come out black. Off again on any other page and when the keys hide.
     */
    fun setSecure(ime: LatinIME, on: Boolean) {
        val w = ime.window?.window ?: return
        if (on) w.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else w.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
