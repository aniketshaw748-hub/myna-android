// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The app. The first time it is the first-run [Onboarding] (download, microphone, keyboard, words, swipe,
 * screenshots, sharing). After that: Home, History, Words, Vault and Settings tabs (the Vault: VaultTab).
 *
 * Myna types through its own keyboard (the bird key). The floating bird over other keyboards was removed in
 * 2.7: it needed an accessibility service, and Play Protect blocks such apps installed from a link.
 */
class MainActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var content: FrameLayout
    private lateinit var tabBar: LinearLayout

    private enum class Tab { HOME, HISTORY, WORDS, VAULT, SETTINGS }
    private var tab = Tab.HOME
    private enum class Sub { WORKING_WORDS, BRING_WORDS }
    private var sub: Sub? = null                // a page opened from Settings, or none
    private var bringWords: BringWordsPage? = null  // "Bring your words" while it is open (it keeps its own state)
    private var forgetting = false              // "Delete everything I shared" is on its way to the server (it is slow)
    private var shown = ""                      // what the screen was last built from; rebuilt only when this changes
    private var tryBox: EditText? = null        // kept across rebuilds so typed text survives
    private var footer: TextView? = null        // the versions line in Settings, updated in place
    private var historyPage: HistoryPage? = null
    private val onUpdate: (Updater.State) -> Unit = { runOnUiThread { render() } }
    private var onboarding: Onboarding? = null  // the first run, while it is on screen
    private var restoreScroll = 0               // where the page was scrolled before the screen was re-created
    private var vaultTab: VaultTab? = null      // the Vault tab while it is the one shown
    private var vaultState: Bundle? = null      // the Vault tab's saved state, until the tab is built again
    private var awayForResult = false           // a picker or the camera is open for the Vault: leaving is not "leaving"
    // the Vault's screen-off lock and idle timer live in the process (VaultSession, REVIEW-4 M7), not in this screen

    private companion object {
        const val ASK_PHOTOS = 2                // permission request: photos, for pasting screenshots
        const val PICK_WORDS = 7                // file picker: a word list to import
        const val ASK_CONTACTS = 9              // permission request: contacts, for suggesting contact names
        // 1 (microphone) and 8 (the words zip) belong to Onboarding

        /**
         * Google's swipe library, per ABI, at the commit HeliBoard's README points to. Myna does not ship it (closed
         * source); the keyboard checks the download against the known SHA-256 for this ABI before using it.
         */
        const val SWIPE_LIB_URL = "https://github.com/erkserkserks/openboard/raw/46fdf2b550035ca69299ce312fa158e7ade36967/app/src/main/jniLibs/%s/libjni_latinimegoogle.so"
        val SWIPE_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        const val SWIPE_LIB_MAX_BYTES = 8L shl 20   // the real files are about 1 MB

        /**
         * The swipe library is installed but loads only when this process starts again. Kept for the process (not the
         * screen), so a rotation doesn't lose it; the restart clears it.
         */
        @Volatile var swipeRestartPending = false
        @Volatile var swipeDownloading = false  // the library is downloading (kept across a rotation, like the above)
        val main = Handler(Looper.getMainLooper())

        /**
         * Ends the process once nobody would notice: no Myna screen in front, the keyboard not on screen, no dictation
         * and no app or model download running. Android starts the keyboard (and the floating bird) again by itself
         * the next time they are needed, and the keyboard then loads the swipe library. Checks every few seconds.
         */
        val restartWhenIdle: Runnable = object : Runnable {
            override fun run() {
                if (!swipeRestartPending) return
                val me = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
                val busy = me.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                    || Keyboard.link?.keyboardShowing == true || Session.active
                    || Updater.state.phase == Updater.Phase.DOWNLOADING_MODEL || Updater.state.phase == Updater.Phase.DOWNLOADING_APP
                if (busy) main.postDelayed(this, 3_000) else Runtime.getRuntime().exit(0)
            }
        }
    }

    /** Android 11 and older: start in the Look picked in Settings (12 and newer keep it for the app themselves). */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Look.override(base)?.let { applyOverrideConfiguration(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Look.applyOnStart(this)
        Brand.dark = Look.isDark(this)           // before anything is built: every colour role reads it
        savedInstanceState?.let { s ->           // a change of Look re-creates the screen: come back to the same place
            tab = runCatching { Tab.valueOf(s.getString("tab", "")) }.getOrDefault(Tab.HOME)
            sub = s.getString("sub")?.let { n -> runCatching { Sub.valueOf(n) }.getOrNull() }
            restoreScroll = s.getInt("scroll")
        }
        ui = Ui(this)
        OldKeyboard.remember(this)
        content = FrameLayout(this)
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Brand.card)
            setPadding(0, ui.px(8), 0, ui.px(10))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(tabBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        receiveShared(intent)
        receiveVault(intent)
        VaultSession.screenShown()
        vaultState = savedInstanceState?.getBundle("vault")   // a camera round trip or a photo on the save sheet
    }

    /** The keyboard's Vault page opened the app (Add, Show, Rename): the Vault tab, then that, once it is unlocked. */
    private fun receiveVault(intent: Intent?) {
        val action = intent?.getStringExtra(VaultTab.EXTRA_VAULT) ?: return
        val id = intent.getStringExtra(VaultTab.EXTRA_ID)
        intent.removeExtra(VaultTab.EXTRA_VAULT)
        tab = Tab.VAULT; sub = null; shown = ""
        render()
        vaultTab?.openFromKeyboard(action, id)
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        if (VaultSession.isOpen) VaultSession.touch()
        return super.dispatchTouchEvent(ev)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("tab", tab.name)
        sub?.let { outState.putString("sub", it.name) }
        (content.getChildAt(0) as? ScrollView)?.let { outState.putInt("scroll", it.scrollY) }
        vaultTab?.let { t -> outState.putBundle("vault", Bundle().also { t.saveState(it) }) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveShared(intent)
        receiveVault(intent)
    }

    /** A word list shared to Myna (Gboard: Export, then Myna). During setup it lands on the words page; later it imports quietly. */
    private fun receiveShared(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        @Suppress("DEPRECATION")
        val uri = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri) ?: return
        intent.action = null                                // handled once, not again on rotation
        onboarding?.let { if (it.onSharedWords(uri)) return }
        if (sub == Sub.BRING_WORDS) { bringWordsPage().onFile(uri); return }
        Thread({
            val r = VocabularyImport.read(applicationContext, uri)
            runOnUiThread {
                val found = r.words.size + r.shortcuts.size
                Toast.makeText(this, r.error ?: when {
                    found == 0 -> "No words in that file"
                    r.added == 0 -> "Myna already knew all $found"
                    else -> "${r.added} words moved in"
                }, Toast.LENGTH_LONG).show()
            }
        }, "myna-import").start()
    }

    override fun onResume() {
        super.onResume()
        awayForResult = false
        VaultSession.back()
        Updater.listen(onUpdate)
        onboarding?.resumed()
        bringWords?.resumed()
        // Without a model this only reads which model is live (the first one waits for Download in the onboarding).
        if (Updater.modelFile(this) == null && Updater.isUnmetered(this)) Updater.run(this, force = false)
        else Updater.maybeCheck(this)
        Donor.flush(this)                        // anything queued while off Wi-Fi
        Analytics.appOpened()                // anonymous: at most once per half hour
        Updater.schedule(this)                   // the hourly background check, any network
        Vocabulary.syncAsync(this)               // names and terms from Words and History, taught to the keyboard
        shown = ""                               // history and words may have changed while we were away
        render()
    }

    override fun onPause() { Updater.unlisten(onUpdate); historyPage?.stop(); onboarding?.paused(); super.onPause() }

    override fun onStart() { super.onStart(); main.removeCallbacks(restartWhenIdle) }

    /** Leaving Myna with a freshly installed swipe library: restart once it's safe, so the keyboard loads it. */
    override fun onStop() {
        super.onStop()
        // the Vault locks when Myna leaves the screen, except for its own picker, camera or unlock prompt
        if (!isChangingConfigurations && !awayForResult && !VaultAuth.asking()) VaultSession.lock()
        vaultTab?.onStop()
        if (swipeRestartPending && !isChangingConfigurations) {
            main.removeCallbacks(restartWhenIdle)
            main.postDelayed(restartWhenIdle, 1_000)
        }
    }

    override fun onDestroy() {
        content.removeCallbacks(watchKeyboard); content.removeCallbacks(watchSpellCheck)
        vaultTab?.stop(recreating = isChangingConfigurations)
        // the last Vault screen gone (not a rotation): locked, unless a picker or the camera is out (bounded grace)
        VaultSession.screenGone(isChangingConfigurations)
        super.onDestroy()
    }

    /** The keyboard chooser is a system dialog over this screen: when it closes, look again. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) { render(); content.postDelayed({ render() }, 400) }   // the setting lands a moment after the dialog closes
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        onboarding?.let { it.onPermissions(requestCode); render(); return }
        if (requestCode == ASK_CONTACTS) {
            // granted: the switch goes on now; refused: it stays off (the keyboard never reads contacts without it)
            if (checkSelfPermission(android.Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED)
                Keyboard.link?.contactNames = true
        }
        if (requestCode == ASK_PHOTOS && !ScreenshotAccess.granted(this)) {
            // Refused, or only "selected photos": Android will not ask again by itself, so open the app's permissions.
            if (!shouldShowRequestPermissionRationale(ScreenshotAccess.permission)) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                Toast.makeText(this, "Permissions > Photos and videos > Allow all", Toast.LENGTH_LONG).show()
            }
        }
        shown = ""; render()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (vaultTab?.onResult(requestCode, resultCode == RESULT_OK, data) == true) return
        if (requestCode == Onboarding.PICK_ZIP) { onboarding?.onWordsFile(if (resultCode == RESULT_OK) data?.data else null); return }
        val uri = data?.data
        if (requestCode != PICK_WORDS || resultCode != RESULT_OK || uri == null) return
        bringWords?.onFile(uri)
    }

    /** Back inside the app: a page opened from Settings goes back to Settings, the other tabs go to Home. True if there was somewhere to go back to. */
    private fun goBack(): Boolean {
        onboarding?.let { return it.back() }
        if (sub == null && tab == Tab.VAULT && vaultTab?.back() == true) return true
        when {
            sub != null -> sub = null
            tab != Tab.HOME -> tab = Tab.HOME
            else -> return false
        }
        render()
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!goBack()) @Suppress("DEPRECATION") super.onBackPressed()
    }

    // Android 13+ no longer calls onBackPressed in this app (the keyboard turns on the new back handling for the whole
    // app), so Back is claimed only while there is somewhere to go back to; at Home the system's own Back leaves the app.
    private val backCallback by lazy { OnBackInvokedCallback { goBack() } }
    private var backClaimed = false

    private fun claimBack(want: Boolean) {
        if (Build.VERSION.SDK_INT < 33 || want == backClaimed) return
        backClaimed = want
        if (want) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
        else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback)
    }

    // ---- what to show --------------------------------------------------------------------

    private fun micAllowed() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun render() {
        val st = Updater.state
        val hasModel = Updater.modelFile(this) != null
        val mic = micAllowed()
        val keyboard = "${keyboardOn()}${keyboardChosen()}"
        val update = Updater.pendingApk(this) != null
        val ready = hasModel && mic && keyboardChosen()

        if (onboarding == null && Onboarding.needed(this, ready)) onboarding = Onboarding(ui, onboardingHost)
        onboarding?.let { ob ->
            if (ob.view.parent !== content) {
                historyPage?.stop(); historyPage = null
                content.removeAllViews(); content.addView(ob.view)
                buildTabs(visible = false)
            }
            shown = "onboarding"
            ob.start()
            ob.refresh()
            claimBack(ob.canGoBack())
            return
        }

        val key = when {
            sub != null -> "sub|$sub"
            tab == Tab.SETTINGS -> "settings|$update|${st.phase == Updater.Phase.IDLE}|${canSelfUpdate()}|${ScreenshotAccess.granted(this)}|${swipeState()}|${keyboardChosen()}|${SpellCheck.isMynas(this)}"
            else -> "$tab|$update|$keyboard|${canSelfUpdate()}"
        }
        secureVault(sub == null && tab == Tab.VAULT)
        if (key != shown) {
            shown = key
            historyPage?.stop(); historyPage = null
            if (tab != Tab.VAULT || sub != null) { vaultTab?.stop(); vaultTab = null }
            if (sub != Sub.BRING_WORDS) bringWords = null
            content.removeAllViews()
            when {
                sub == Sub.WORKING_WORDS -> content.addView(scroll(buildWorkingWords()))
                sub == Sub.BRING_WORDS -> content.addView(scroll(bringWordsPage().view.also { (it.parent as? ScrollView)?.removeView(it) }))
                tab == Tab.SETTINGS -> content.addView(scroll(buildSettings()))
                tab == Tab.HOME -> content.addView(scroll(buildHome()))
                tab == Tab.HISTORY -> content.addView(HistoryPage(ui).also { historyPage = it }.view())
                tab == Tab.WORDS -> content.addView(scroll(WordsPage(ui).view()))
                tab == Tab.VAULT -> content.addView(vaultPage().view())
            }
            if (restoreScroll > 0) {
                val y = restoreScroll; restoreScroll = 0
                (content.getChildAt(0) as? ScrollView)?.let { sv -> sv.post { sv.scrollTo(0, y) } }
            }
            buildTabs(visible = sub == null)
        }
        if (tab == Tab.VAULT && sub == null) vaultTab?.refresh()
        if (tab == Tab.SETTINGS && sub == null) showFooter(st)
        claimBack(sub != null || tab != Tab.HOME)
    }

    private fun vaultPage(): VaultTab = vaultTab ?: VaultTab(ui, object : VaultTab.Host {
        override fun startForResult(i: Intent, code: Int): Boolean = try {
            awayForResult = true
            VaultSession.away()
            @Suppress("DEPRECATION") startActivityForResult(i, code); true
        } catch (e: Exception) { awayForResult = false; VaultSession.back(); false }
        override fun showTabs(visible: Boolean) { tabBar.visibility = if (visible) View.VISIBLE else View.GONE }
    }).also { vaultTab = it; it.start(); vaultState?.let { s -> it.restoreState(s) }; vaultState = null }

    /**
     * While the Vault tab shows: no screenshots or screen recording of the window (FLAG_SECURE), and a blank card in
     * Recents (Android 13+; FLAG_SECURE does it before that). Off again on the other tabs.
     */
    private fun secureVault(on: Boolean) {
        if (on) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!on)
    }

    private fun scroll(v: View) = ScrollView(this).apply {
        isFillViewport = true; overScrollMode = View.OVER_SCROLL_NEVER
        addView(v, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun buildTabs(visible: Boolean) {
        tabBar.removeAllViews()
        tabBar.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        for ((t, label, icon) in listOf(Triple(Tab.HOME, "Home", Mark.Kind.HOME), Triple(Tab.HISTORY, "History", Mark.Kind.CLOCK),
            Triple(Tab.WORDS, "Words", Mark.Kind.WORDS), Triple(Tab.VAULT, "Vault", Mark.Kind.VAULT),
            Triple(Tab.SETTINGS, "Settings", Mark.Kind.GEAR))) {
            val on = t == tab
            tabBar.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                addView(View(this@MainActivity).apply {
                    background = android.graphics.drawable.LayerDrawable(arrayOf(
                        ui.rounded(if (on) Brand.MELON else android.graphics.Color.TRANSPARENT, 15f),
                        Mark(icon, ui.dp, if (on) Brand.INK else Brand.text))).apply {   // ink on the melon pill, day and night
                        setLayerInset(1, ui.px(18), ui.px(5), ui.px(18), ui.px(5))
                    }
                }, LinearLayout.LayoutParams(ui.px(56), ui.px(30)))
                addView(ui.text(label, 650, 13f, if (on) Brand.text else Brand.muted), ui.lp(WRAP_CONTENT, top = 5))
                setOnClickListener { if (tab != t) { tab = t; render() } }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
    }

    // ---- the first run -------------------------------------------------------------------

    private val onboardingHost = object : Onboarding.Host {
        override fun keyboardOn() = this@MainActivity.keyboardOn()
        override fun keyboardChosen() = this@MainActivity.keyboardChosen()
        override fun askMic() = this@MainActivity.askMic()
        override fun openKeyboardList() = nextKeyboardStep()
        override fun showKeyboardPicker() = imm.showInputMethodPicker()
        override fun swipeAvailable() = swipeState() == "off" && (Build.SUPPORTED_ABIS.firstOrNull() ?: "") in SWIPE_ABIS
        override fun downloadSwipe() = this@MainActivity.downloadSwipe(quiet = true)
        override fun finished() { onboarding = null; tab = Tab.HOME; shown = ""; render() }
    }

    // ---- home ----------------------------------------------------------------------------

    private fun buildHome(): View {
        val column = ui.column(20).apply { setPadding(ui.px(20), 0, ui.px(20), ui.px(26)) }
        ui.header(column, "Myna is ready", birdTop = 56)
        addUpdateCard(column)
        if (!canSelfUpdate() && Build.VERSION.SDK_INT >= 31) column.addView(ui.group(ui.setting(
            "Let Myna update itself", "One switch, once. After that new versions install on their own",
            chevron(), ::allowSelfUpdate)), ui.lp(bottom = 10))
        if (!keyboardChosen()) column.addView(ui.group(ui.setting(
            if (keyboardOn()) "Switch to Myna keyboard" else "Turn on Myna keyboard",
            "The bird sits on the keyboard",
            chevron(), ::nextKeyboardStep)), ui.lp(bottom = 10))
        val box = tryBox ?: EditText(this).apply {
            hint = "Tap here and try it"; setHintTextColor(Brand.muted); setTextColor(Brand.text)
            Brand.type(this, 500, 17f); setLineSpacing(0f, 1.2f)
            gravity = Gravity.TOP; minHeight = ui.px(128)
            background = ui.rounded(Brand.card, 18f)
            setPadding(ui.px(18), ui.px(16), ui.px(18), ui.px(16))
        }.also { tryBox = it }
        (box.parent as? LinearLayout)?.removeView(box)
        column.addView(box, ui.lp())
        return column
    }

    // ---- settings ------------------------------------------------------------------------

    private fun buildSettings(): View {
        val prefs = Prefs(this)
        val column = ui.column(20).apply { setPadding(ui.px(20), 0, ui.px(20), ui.px(26)) }
        column.addView(ui.pageTitle("Settings"))

        val count = Donor.sharedCount(this)
        val sharedSub = when {
            !prefs.donate -> "Off"
            count == 0 -> "On. Shares on Wi-Fi after each dictation"
            else -> "On · $count shared"
        }
        val shareRows = mutableListOf(
            ui.setting("Help make Myna better", sharedSub, ui.switch(prefs.donate) {
                prefs.donate = it
                if (it) Donor.flush(this) else Donor.dropQueue(this)
                shown = ""; render()
            }),
            ui.setting("What's shared", right = View(this).apply { background = Mark(Mark.Kind.CHEVRON, ui.dp) }
                .also { it.layoutParams = LinearLayout.LayoutParams(ui.px(26), ui.px(26)) }) { ui.whatsShared() })
        shareRows += ui.setting("Anonymous usage stats",
            if (Analytics.enabled(this)) "On. Counts like how fast dictation is. Never your words or voice" else "Off. Nothing is sent",
            ui.switch(Analytics.enabled(this)) { Analytics.setEnabled(this, it); shown = ""; render() })
        if (forgetting) shareRows += ui.setting("Deleting what you shared", "Takes about half a minute")
        else if (count > 0) shareRows += ui.setting("Delete everything I shared", right = View(this).apply { background = ui.icon(R.drawable.ic_myna_delete) }
            .also { it.layoutParams = LinearLayout.LayoutParams(ui.px(24), ui.px(24)) }) { confirmForget() }
        column.addView(ui.group(*shareRows.toTypedArray()))

        column.addView(ui.group(*listOfNotNull(
            ui.setting("Keyboard", when {
                keyboardChosen() -> "On. Keys, look, typing and clipboard"
                keyboardOn() -> "Tap to switch to the Myna keyboard"
                else -> "Off. Tap to turn on the Myna keyboard"
            }, chevron()) { if (keyboardChosen()) openKeyboardSettings() else nextKeyboardStep() },
            spellCheckRow(),
            ui.setting("Look", "This app",
                ui.segments(listOf("System", "Light", "Dark"), prefs.look.coerceIn(Look.SYSTEM, Look.DARK)) { Look.set(this, it) }),
            ui.setting("Keyboard look", "Also in its menu",
                ui.segments(listOf("System", "Light", "Dark"), Look.keyboard()) { Look.setKeyboard(it) }),
        ).toTypedArray()))

        val photos = ScreenshotAccess.granted(this)
        column.addView(ui.group(
            ui.setting("Paste screenshots", when {
                !prefs.pasteScreenshots -> "Off"
                photos -> "On. A screenshot you take waits above the keys"
                else -> "Needs photo access. Turn on, then choose Allow all"
            }, ui.switch(prefs.pasteScreenshots && photos) { on ->
                prefs.pasteScreenshots = on
                if (on && !ScreenshotAccess.granted(this)) requestPermissions(arrayOf(ScreenshotAccess.permission), ASK_PHOTOS)
                else { shown = ""; render() }
            }),
            ui.setting("Hinglish too", "Suggest and correct Hinglish alongside English",
                ui.switch(Keyboard.link?.hinglish == true) { Keyboard.link?.hinglish = it; Analytics.setting("hinglish", it) }),
            ui.setting("Names from contacts", if (Keyboard.link?.contactNames == true) "On. Suggests the names in your contacts"
                else "Off. Turn on to suggest your contacts' names (asks for contacts)",
                ui.switch(Keyboard.link?.contactNames == true) { on ->
                    if (on && checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
                        requestPermissions(arrayOf(android.Manifest.permission.READ_CONTACTS), ASK_CONTACTS)
                    else { Keyboard.link?.contactNames = on; shown = ""; render() }
                }),
            ui.setting("Bring your words", "From your old keyboard or WhatsApp", chevron()) { sub = Sub.BRING_WORDS; render() },
            swipeRow(),
        ))

        column.addView(ui.group(
            ui.setting("Buzz on start and stop", right = ui.switch(prefs.buzz) { prefs.buzz = it }),
            ui.setting("Remove um and uh", right = ui.switch(prefs.removeFillers) { prefs.removeFillers = it }),
            ui.setting("Leave out filler “like”",
                "Only where it is a filler: “and like the files” becomes “and the files”. “I like it” and “looks like” stay.",
                ui.switch(prefs.leaveOutLike) { prefs.leaveOutLike = it }),
            ui.setting("Expressive mode", "CAPS for shouts, … for whispers", ui.switch(prefs.expressive) { prefs.expressive = it }),
            ui.setting("Words while it works", WorkingWords.list(this).take(3).joinToString(", ") + "…", chevron()) {
                sub = Sub.WORKING_WORDS; render()
            },
        ))

        val keep = listOf(7, 30, 0)
        val mb = History.audioBytes(this) / 1e6
        column.addView(ui.group(
            ui.setting("Keep history", right = ui.segments(listOf("7 days", "30 days", "Always"), keep.indexOf(prefs.keepDays).coerceAtLeast(1)) {
                prefs.keepDays = keep[it]; Thread { History.prune(applicationContext) }.start()
            }),
            ui.setting("Save the audio", if (mb < 1) "Under 1 MB used" else "%.0f MB used".format(mb), ui.switch(prefs.saveAudio) { prefs.saveAudio = it }),
            ui.setting("Clear history", right = View(this).apply { background = ui.icon(R.drawable.ic_myna_delete) }
                .also { it.layoutParams = LinearLayout.LayoutParams(ui.px(24), ui.px(24)) }) { confirmClear() },
        ))

        val selfUpdate = canSelfUpdate()
        column.addView(ui.group(
            ui.setting("Updates install by themselves", when {
                Build.VERSION.SDK_INT < 31 -> "This Android version asks before each update"
                selfUpdate -> "On. New versions arrive in the background, on any network"
                else -> "Tap, then switch on Allow from this source. Once"
            }, if (selfUpdate || Build.VERSION.SDK_INT < 31) null else chevron(),
                if (selfUpdate || Build.VERSION.SDK_INT < 31) null else ::allowSelfUpdate),
            ui.setting("New speech models on mobile data",
                if (prefs.modelOnMobileData) "On. A new model (about 730 MB) downloads on mobile data too"
                else "Off. A new model (about 730 MB) waits for Wi-Fi",
                ui.switch(prefs.modelOnMobileData) { prefs.modelOnMobileData = it; shown = ""; render() }),
        ))

        footer = ui.smallText("").also { column.addView(it, ui.lp(top = 6)) }
        if (Updater.state.phase == Updater.Phase.IDLE || Updater.state.phase == Updater.Phase.ERROR)
            column.addView(ui.outlineButton("Check for updates") { Updater.run(this, force = true) },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = ui.px(10) })
        return column
    }

    /** The words Myna shows while it turns your voice into text: add your own, remove any, or go back to Myna's. */
    private fun buildWorkingWords(): View {
        val column = ui.column(20).apply { setPadding(ui.px(20), 0, ui.px(20), ui.px(26)) }
        column.addView(ui.pageTitle("While it works", ui.roundButton(ui.icon(R.drawable.ic_myna_back)) { sub = null; render() }))
        column.addView(ui.text("Myna shows one of these while it turns your voice into text. Make the list yours.", 500, 15f,
            Brand.text(205)), ui.lp(bottom = 14))
        val reset = ui.outlineButton("Use Myna's own words") { WorkingWords.reset(this); shown = ""; render() }
        ChipEditor(ui, "Add a word, like Unmumbling", { WorkingWords.list(this) },
            { WorkingWords.add(this, it) }, { WorkingWords.remove(this, it) }) {
            reset.visibility = if (WorkingWords.isCustom(this)) View.VISIBLE else View.GONE
        }.addTo(column)
        reset.visibility = if (WorkingWords.isCustom(this)) View.VISIBLE else View.GONE
        column.addView(reset, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = ui.px(18) })
        return column
    }

    /** "Bring your words": made when the page opens, dropped when it closes, so each visit starts fresh. */
    private fun bringWordsPage(): BringWordsPage = bringWords ?: BringWordsPage(ui, object : BringWordsPage.Host {
        override fun back() { goBack() }
        override fun pickFile(anyFile: Boolean) = OldKeyboard.pickFile(this@MainActivity, PICK_WORDS, anyFile)
    }).also { bringWords = it }

    /** Android lets an app install its own updates with no prompt once the user allows it as a source of apps. */
    private fun canSelfUpdate() = packageManager.canRequestPackageInstalls()

    private fun allowSelfUpdate() {
        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        Toast.makeText(this, "Switch on Allow from this source", Toast.LENGTH_LONG).show()
    }

    private fun confirmForget() {
        android.app.AlertDialog.Builder(this)
            .setTitle("Delete everything you shared?")
            .setMessage("Every recording and text this phone shared is removed from Myna's training data. Your history on this phone stays.")
            .setPositiveButton("Delete") { _, _ ->
                forgetting = true; shown = ""; render()
                Donor.forget(this) { ok -> runOnUiThread {
                    forgetting = false
                    Toast.makeText(this, if (ok) "Deleted everything you shared" else "Couldn't reach Myna. Try again on the internet.", Toast.LENGTH_LONG).show()
                    shown = ""; render()
                } }
            }
            .setNegativeButton("Keep", null)
            .show()
    }

    private fun confirmClear() {
        android.app.AlertDialog.Builder(this)
            .setTitle("Clear all history?")
            .setMessage("Every dictation and recording on this phone is deleted.")
            .setPositiveButton("Clear") { _, _ -> History.clear(this); shown = ""; render() }
            .setNegativeButton("Keep", null)
            .show()
    }

    // ---- swipe typing --------------------------------------------------------------------

    private fun swipeState() = when {
        swipeDownloading -> "downloading"
        swipeRestartPending -> "waiting"
        Keyboard.link?.swipeReady == true -> "on"
        else -> "off"
    }

    /** "Swipe typing" in Settings: on, downloading, installed but waiting for a restart, or off (tap to get it). */
    private fun swipeRow(): View = when (swipeState()) {
        "on" -> ui.setting("Swipe typing", "On. Glide your finger over the letters",
            View(this).apply { background = Mark(Mark.Kind.TICK, ui.dp) }.also { it.layoutParams = LinearLayout.LayoutParams(ui.px(26), ui.px(26)) })
        "downloading" -> ui.setting("Swipe typing", "Downloading…")
        "waiting" -> ui.setting("Swipe typing", "On. Starts working once you leave Myna")
        else -> ui.setting("Swipe typing", "Off. Tap to turn on (downloads Google's swipe library)", chevron(), ::confirmSwipe)
    }

    private fun confirmSwipe() {
        android.app.AlertDialog.Builder(this)
            .setTitle("Turn on swipe typing?")
            .setMessage("Swipe typing in Myna uses Google's swipe library. It is closed source and not part of Myna.\n\n" +
                "Myna downloads it from GitHub (about 1 MB), checks it against a known fingerprint, and turns swipe typing on.")
            .setPositiveButton("Download and turn on") { _, _ -> downloadSwipe() }
            .setNegativeButton("Not now", null)
            .show()
    }

    /** [quiet]: only a failure is said out loud (the onboarding moves on while it downloads). */
    private fun downloadSwipe(quiet: Boolean = false) {
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: ""   // the same ABI the keyboard checks the file for
        if (abi !in SWIPE_ABIS) {
            Toast.makeText(this, "Swipe typing isn't available for this phone's processor", Toast.LENGTH_LONG).show()
            return
        }
        swipeDownloading = true; shown = ""; render()
        val app = applicationContext
        Thread({
            val temp = File(app.cacheDir, "swipe-library.so")
            val error = try {
                fetchSwipeLibrary(SWIPE_LIB_URL.format(abi), temp)
                val link = Keyboard.link
                when {
                    link == null -> "The keyboard isn't ready yet. Try again in a moment"
                    !link.installSwipeLibrary(temp) -> "The download didn't match Google's swipe library, so Myna didn't use it"
                    else -> null
                }
            } catch (e: Exception) {
                "Couldn't download the swipe library. Check the internet and try again"
            } finally {
                temp.delete()
            }
            runOnUiThread {
                swipeDownloading = false
                val message = when {
                    error != null -> error
                    Keyboard.link?.swipeReady == true -> "Swipe typing is on"   // the library was already loaded
                    else -> { swipeRestartPending = true; "Swipe typing is on. It starts working once you leave Myna" }
                }
                if (!quiet || error != null) Toast.makeText(app, message, Toast.LENGTH_LONG).show()
                shown = ""; render()
            }
        }, "myna-swipe").start()
    }

    /** Downloads [url] to [to], following GitHub's redirect to its file server. Throws on anything but a whole file. */
    private fun fetchSwipeLibrary(url: String, to: File) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = true   // github.com -> raw.githubusercontent.com, both https
            conn.connectTimeout = 15_000; conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "Myna/${BuildConfig.VERSION_NAME} (Android keyboard)")
            if (conn.responseCode != 200) throw IllegalStateException("GitHub said ${conn.responseCode}")
            conn.inputStream.use { input ->
                to.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16); var total = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n
                        if (total > SWIPE_LIB_MAX_BYTES) throw IllegalStateException("too big")
                        out.write(buf, 0, n)
                    }
                }
            }
        } finally { conn.disconnect() }
    }

    /** The versions line at the bottom of Settings. Updated in place during update checks. */
    private fun showFooter(st: Updater.State) {
        val last = getSharedPreferences("updates", MODE_PRIVATE).getLong("last_check", 0)
        val checked = if (last == 0L) "Never checked"
        else "Checked ${android.text.format.DateUtils.getRelativeTimeSpanString(last).toString().lowercase()}"
        val versions = "App ${BuildConfig.VERSION_NAME} · ${Updater.modelLabel(this, Updater.modelVersion(this))}"
        val size = st.message.substringAfterLast(" · ")
        footer?.text = when (st.phase) {
            Updater.Phase.CHECKING -> "Checking for updates"
            Updater.Phase.DOWNLOADING_MODEL -> "Getting ${st.liveModelName.ifBlank { Updater.modelLabel(this, st.liveModelVersion) }} · $size"
            Updater.Phase.DOWNLOADING_APP -> "Getting the app update · $size"
            Updater.Phase.ERROR -> "$versions\n${st.message}"
            Updater.Phase.IDLE -> "$versions · $checked"
        }
    }

    // ---- actions -------------------------------------------------------------------------

    private fun askMic() =
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)

    // ---- the keyboard --------------------------------------------------------------------

    private val imm get() = getSystemService(InputMethodManager::class.java)

    /** Myna is switched on in the phone's keyboard list. */
    private fun keyboardOn() = imm.enabledInputMethodList.any { it.packageName == packageName }

    /** Myna is the keyboard in use. */
    private fun keyboardChosen(): Boolean {
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: return false
        return ComponentName.unflattenFromString(current)?.packageName == packageName
    }

    /** Two system steps: switch Myna on in the keyboard list, then pick it. Each tap does the next one. */
    private fun nextKeyboardStep() {
        if (keyboardOn()) { imm.showInputMethodPicker(); return }
        startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        Toast.makeText(this, "Switch on Myna", Toast.LENGTH_LONG).show()
        watchUntil = SystemClock.uptimeMillis() + 120_000
        content.removeCallbacks(watchKeyboard)
        content.postDelayed(watchKeyboard, 500)
    }

    /** While the phone's keyboard list is open: the moment Myna is switched on, come straight back here. */
    private var watchUntil = 0L
    private val watchKeyboard = object : Runnable {
        override fun run() {
            when {
                keyboardOn() -> startActivity(Intent(this@MainActivity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                SystemClock.uptimeMillis() < watchUntil -> content.postDelayed(this, 500)
            }
        }
    }

    /**
     * Only while Myna is the keyboard in use: whether the red underline comes from Myna's spell checker (which knows
     * your words) or another one (usually Gboard's, which marks them wrong). One tap opens the system page to switch.
     */
    private fun spellCheckRow(): View? {
        if (!keyboardChosen()) return null
        return if (SpellCheck.isMynas(this)) ui.setting("Spell check", "Myna's. Your words aren't marked wrong")
        else ui.setting("Spell check", "Use Myna's, so your words aren't marked wrong", chevron(), ::openSpellCheck)
    }

    /** Opens the phone's spell checker page; the moment Myna's is picked there, come straight back here. */
    private fun openSpellCheck() {
        SpellCheck.open(this)
        Toast.makeText(this, "Pick Myna as the spell checker", Toast.LENGTH_LONG).show()
        spellWatchUntil = SystemClock.uptimeMillis() + 120_000
        content.removeCallbacks(watchSpellCheck)
        content.postDelayed(watchSpellCheck, 500)
    }

    private var spellWatchUntil = 0L
    private val watchSpellCheck = object : Runnable {
        override fun run() {
            when {
                SpellCheck.isMynas(this@MainActivity) -> startActivity(Intent(this@MainActivity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                SystemClock.uptimeMillis() < spellWatchUntil -> content.postDelayed(this, 500)
            }
        }
    }

    /** The keyboard's own settings (layout, look, typing, clipboard), a separate screen in this app. */
    private fun openKeyboardSettings() =
        startActivity(Intent().setClassName(this, "helium314.keyboard.settings.SettingsActivity"))

    private fun chevron() = View(this).apply { background = Mark(Mark.Kind.CHEVRON, ui.dp) }
        .also { it.layoutParams = LinearLayout.LayoutParams(ui.px(26), ui.px(26)) }

    private fun installUpdate() {
        val apk = Updater.pendingApk(this) ?: return
        if (packageManager.canRequestPackageInstalls()) InstallReceiver.install(this, apk)
        else startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
    }

    // ---- the parts -----------------------------------------------------------------------

    private fun addUpdateCard(column: LinearLayout) {
        if (Updater.pendingApk(this) == null) return
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.px(18), 0, ui.px(10), 0); minimumHeight = ui.px(62)
            background = ui.rounded(Brand.note, 18f)
            addView(ui.text("Update ready", 650, 18f, Brand.onNote), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            // an oat pill on the ink card by day; by night the melon main button on the raised card
            addView(ui.text("Install", 700, 16f, Brand.INK).apply {
                gravity = Gravity.CENTER; setPadding(ui.px(18), 0, ui.px(18), 0); minHeight = ui.px(42)
                background = ui.rounded(if (Brand.dark) Brand.MELON else Brand.OAT, 21f)
                Brand.pressable(this); setOnClickListener { installUpdate() }
            })
        }, ui.lp(bottom = 10))
    }
}
