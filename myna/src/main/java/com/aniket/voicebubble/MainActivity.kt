// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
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
 * The app. Until everything is set up it is one setup screen (three steps, one button for the next,
 * and the optional "help make Myna better" choice). After that: Home, History and Words tabs, with
 * Settings behind the gear on Home.
 *
 * Myna types in one of two ways: its own keyboard (the bird key), or the floating bird over another
 * keyboard. Setup leads to the keyboard; someone who already uses the floating bird counts as set up.
 */
class MainActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var content: FrameLayout
    private lateinit var tabBar: LinearLayout

    private enum class Tab { HOME, HISTORY, WORDS }
    private var tab = Tab.HOME
    private var settingsOpen = false
    private enum class Sub { WORKING_WORDS, BRING_WORDS }
    private var sub: Sub? = null                // a page opened from Settings, or none
    private var importNote = ""                 // what the last import brought, shown on "Bring your words"
    private var forgetting = false              // "Delete everything I shared" is on its way to the server (it is slow)
    private var shown = ""                      // what the screen was last built from; rebuilt only when this changes
    private var tryBox: EditText? = null        // kept across rebuilds so typed text survives
    private var footer: TextView? = null        // the versions line in Settings, updated in place
    private var historyPage: HistoryPage? = null
    private val onUpdate: (Updater.State) -> Unit = { runOnUiThread { render() } }

    private enum class Step { MODEL, MIC, KEYBOARD }

    private companion object {
        const val ASK_PHOTOS = 2                // permission request: photos, for pasting screenshots
        const val PICK_WORDS = 7                // file picker: a word list to import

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        content = FrameLayout(this)
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Brand.OAT)
            setPadding(0, ui.px(8), 0, ui.px(10))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(tabBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
    }

    override fun onResume() {
        super.onResume()
        Updater.listen(onUpdate)
        if (Updater.modelFile(this) == null && Updater.isUnmetered(this)) Updater.run(this, force = false)
        else Updater.maybeCheck(this)
        Donor.flush(this)                        // anything queued while off Wi-Fi
        Updater.schedule(this)                   // the hourly background check, any network
        Vocabulary.syncAsync(this)               // names and terms from Words and History, taught to the keyboard
        shown = ""                               // history and words may have changed while we were away
        render()
    }

    override fun onPause() { Updater.unlisten(onUpdate); historyPage?.stop(); super.onPause() }

    override fun onStart() { super.onStart(); main.removeCallbacks(restartWhenIdle) }

    /** Leaving Myna with a freshly installed swipe library: restart once it's safe, so the keyboard loads it. */
    override fun onStop() {
        super.onStop()
        if (swipeRestartPending && !isChangingConfigurations) {
            main.removeCallbacks(restartWhenIdle)
            main.postDelayed(restartWhenIdle, 1_000)
        }
    }

    override fun onDestroy() { content.removeCallbacks(watchKeyboard); super.onDestroy() }

    /** The keyboard chooser is a system dialog over this screen: when it closes, look again. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) { render(); content.postDelayed({ render() }, 400) }   // the setting lands a moment after the dialog closes
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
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
        val uri = data?.data
        if (requestCode != PICK_WORDS || resultCode != RESULT_OK || uri == null) return
        importNote = "Reading the file"; shown = ""; render()
        Thread({ val r = VocabularyImport.read(applicationContext, uri); runOnUiThread { showImport(r) } }, "myna-import").start()
    }

    /** Back inside the app: Settings closes, History and Words go to Home. True if there was somewhere to go back to. */
    private fun goBack(): Boolean {
        when {
            sub != null -> sub = null
            settingsOpen -> settingsOpen = false
            tab != Tab.HOME && ready() -> tab = Tab.HOME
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

    private fun ready() = Updater.modelFile(this) != null && micAllowed() && (keyboardChosen() || bubbleEnabled())
    private fun micAllowed() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun render() {
        val st = Updater.state
        val hasModel = Updater.modelFile(this) != null
        val mic = micAllowed()
        val bubble = bubbleEnabled()
        val keyboard = "${keyboardOn()}${keyboardChosen()}"
        val update = Updater.pendingApk(this) != null
        val ready = hasModel && mic && (keyboardChosen() || bubble)

        val key = when {
            !ready -> "setup|$hasModel|$mic|$keyboard|$update|${st.phase}|${st.message}|${st.liveModelVersion}"
            sub != null -> "sub|$sub|$importNote"
            settingsOpen -> "settings|$update|$bubble|${st.phase == Updater.Phase.IDLE}|${canSelfUpdate()}|${ScreenshotAccess.granted(this)}|${swipeState()}"
            else -> "$tab|$update|$keyboard|${canSelfUpdate()}"
        }
        if (key != shown) {
            shown = key
            historyPage?.stop(); historyPage = null
            content.removeAllViews()
            when {
                !ready -> content.addView(scroll(buildSetup(st, hasModel, mic)))
                sub == Sub.WORKING_WORDS -> content.addView(scroll(buildWorkingWords()))
                sub == Sub.BRING_WORDS -> content.addView(scroll(buildBringWords()))
                settingsOpen -> content.addView(scroll(buildSettings()))
                tab == Tab.HOME -> content.addView(scroll(buildHome()))
                tab == Tab.HISTORY -> content.addView(HistoryPage(ui).also { historyPage = it }.view())
                tab == Tab.WORDS -> content.addView(scroll(WordsPage(ui).view()))
            }
            buildTabs(visible = ready && !settingsOpen && sub == null)
        }
        if (ready && settingsOpen && sub == null) showFooter(st)
        claimBack(sub != null || settingsOpen || (tab != Tab.HOME && ready))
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
            Triple(Tab.WORDS, "Words", Mark.Kind.WORDS))) {
            val on = t == tab
            tabBar.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                addView(View(this@MainActivity).apply {
                    background = android.graphics.drawable.LayerDrawable(arrayOf(
                        ui.rounded(if (on) Brand.MELON else android.graphics.Color.TRANSPARENT, 15f), Mark(icon, ui.dp))).apply {
                        setLayerInset(1, ui.px(18), ui.px(5), ui.px(18), ui.px(5))
                    }
                }, LinearLayout.LayoutParams(ui.px(56), ui.px(30)))
                addView(ui.text(label, 650, 13f, if (on) Brand.INK else Brand.MUTED), ui.lp(WRAP_CONTENT, top = 5))
                setOnClickListener { if (tab != t) { tab = t; render() } }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
    }

    // ---- setup ---------------------------------------------------------------------------

    private fun buildSetup(st: Updater.State, hasModel: Boolean, mic: Boolean): View {
        val column = ui.column(22).apply { setPadding(ui.px(22), 0, ui.px(22), ui.px(26)) }
        val step = when { !hasModel -> Step.MODEL; !mic -> Step.MIC; else -> Step.KEYBOARD }
        val downloading = st.phase == Updater.Phase.DOWNLOADING_MODEL
        val checking = st.phase == Updater.Phase.CHECKING
        val failed = st.phase == Updater.Phase.ERROR
        val name = modelName(if (hasModel) Updater.modelVersion(this) else st.liveModelVersion)

        ui.header(column, "Set up Myna")
        addUpdateCard(column)
        if (step != Step.MODEL) column.addView(row(name, done = true))
        else column.addView(row(name, note = when {
            downloading -> st.message.substringAfterLast(" · ")
            checking -> "Checking"
            failed -> "Download stopped"
            else -> "700 MB"
        }, progress = if (downloading) st.progress else null))
        column.addView(row("Microphone", done = step == Step.KEYBOARD, waiting = step == Step.MODEL,
            onTap = if (step == Step.MIC) ::askMic else null))
        column.addView(row("Keyboard", waiting = step != Step.KEYBOARD, onTap = if (step == Step.KEYBOARD) ::nextKeyboardStep else null))
        column.addView(ui.donateBox())

        column.addView(View(this), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = ui.px(8) })
        when (step) {
            Step.MODEL -> if (!downloading && !checking) {
                if (failed) column.addView(ui.smallText("The connection dropped. Try again picks up where it stopped.")
                    .apply { setPadding(0, 0, 0, ui.px(12)) })
                column.addView(ui.mainButton(if (failed) "Try again" else "Download $name") { Updater.run(this, force = true) })
            }
            Step.MIC -> column.addView(ui.mainButton("Allow microphone", ::askMic))
            Step.KEYBOARD -> column.addView(ui.mainButton(if (keyboardOn()) "Switch to Myna keyboard" else "Turn on Myna keyboard", ::nextKeyboardStep))
        }
        return column
    }

    // ---- home ----------------------------------------------------------------------------

    private fun buildHome(): View {
        val column = ui.column(20).apply { setPadding(ui.px(20), 0, ui.px(20), ui.px(26)) }
        column.addView(FrameLayout(this).apply {
            addView(ui.roundButton(Mark(Mark.Kind.GEAR, ui.dp)) { settingsOpen = true; render() },
                FrameLayout.LayoutParams(ui.px(40), ui.px(40), Gravity.END))
        }, ui.lp(top = 18))
        ui.header(column, "Myna is ready", birdTop = 6)
        addUpdateCard(column)
        if (!canSelfUpdate() && Build.VERSION.SDK_INT >= 31) column.addView(ui.group(ui.setting(
            "Let Myna update itself", "One switch, once. After that new versions install on their own",
            chevron(), ::allowSelfUpdate)), ui.lp(bottom = 10))
        if (!keyboardChosen()) column.addView(ui.group(ui.setting(
            if (keyboardOn()) "Switch to Myna keyboard" else "Turn on Myna keyboard",
            "The bird sits on the keyboard, and payment apps keep working",
            chevron(), ::nextKeyboardStep)), ui.lp(bottom = 10))
        val box = tryBox ?: EditText(this).apply {
            hint = "Tap here and try it"; setHintTextColor(Brand.MUTED); setTextColor(Brand.INK)
            Brand.type(this, 500, 17f); setLineSpacing(0f, 1.2f)
            gravity = Gravity.TOP; minHeight = ui.px(128)
            background = ui.rounded(Brand.OAT, 18f)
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
        column.addView(ui.pageTitle("Settings", ui.roundButton(Mark(Mark.Kind.BACK, ui.dp)) { settingsOpen = false; render() }))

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
        if (forgetting) shareRows += ui.setting("Deleting what you shared", "Takes about half a minute")
        else if (count > 0) shareRows += ui.setting("Delete everything I shared", right = View(this).apply { background = Mark(Mark.Kind.CROSS, ui.dp) }
            .also { it.layoutParams = LinearLayout.LayoutParams(ui.px(24), ui.px(24)) }) { confirmForget() }
        column.addView(ui.group(*shareRows.toTypedArray()))

        val bubble = bubbleEnabled()
        column.addView(ui.group(
            ui.setting("Keyboard", when {
                keyboardChosen() -> "On. Keys, look, typing and clipboard"
                keyboardOn() -> "Tap to switch to the Myna keyboard"
                else -> "Off. Tap to turn on the Myna keyboard"
            }, chevron()) { if (keyboardChosen()) openKeyboardSettings() else nextKeyboardStep() },
            ui.setting("Floating bird", if (bubble) "On. A bird over any keyboard" else "Off. For talking with another keyboard",
                chevron(), ::openAccessibility),
        ))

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
                ui.switch(Keyboard.link?.hinglish == true) { Keyboard.link?.hinglish = it }),
            ui.setting("Bring your words", "From Gboard, SwiftKey and other keyboards", chevron()) { sub = Sub.BRING_WORDS; render() },
            swipeRow(),
        ))

        if (bubble) {                            // these only matter to the floating bird
            val shortcut = PaymentApps.shortcutReady(this)
            column.addView(ui.group(
                ui.setting("Turn off in payment apps", "UPI and bank apps won't open while the floating bird is on",
                    ui.switch(prefs.pauseForPayments) { prefs.pauseForPayments = it }),
                ui.setting("Volume-key shortcut",
                    if (shortcut) "On. Hold both volume keys to turn the bird on or off" else "Off. Turn it on to bring the bird back in a second",
                    chevron()) {
                    PaymentApps.openShortcutSettings(this)
                    if (!shortcut) Toast.makeText(this, "Switch on \"Myna shortcut\"", Toast.LENGTH_LONG).show()
                },
                ui.setting("Paste last dictation", "Long-press the floating bird", ui.switch(prefs.pasteLast) { prefs.pasteLast = it }),
            ))
        }

        column.addView(ui.group(
            ui.setting("Buzz on start and stop", right = ui.switch(prefs.buzz) { prefs.buzz = it }),
            ui.setting("Remove um and uh", right = ui.switch(prefs.removeFillers) { prefs.removeFillers = it }),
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
            ui.setting("Clear history", right = View(this).apply { background = Mark(Mark.Kind.CROSS, ui.dp) }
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
        column.addView(ui.pageTitle("While it works", ui.roundButton(Mark(Mark.Kind.BACK, ui.dp)) { sub = null; render() }))
        column.addView(ui.text("Myna shows one of these while it turns your voice into text. Make the list yours.", 500, 15f,
            android.graphics.Color.argb(205, 41, 35, 31)), ui.lp(bottom = 14))
        val reset = ui.outlineButton("Use Myna's own words") { WorkingWords.reset(this); shown = ""; render() }
        ChipEditor(ui, "Add a word, like Unmumbling", { WorkingWords.list(this) },
            { WorkingWords.add(this, it) }, { WorkingWords.remove(this, it) }) {
            reset.visibility = if (WorkingWords.isCustom(this)) View.VISIBLE else View.GONE
        }.addTo(column)
        reset.visibility = if (WorkingWords.isCustom(this)) View.VISIBLE else View.GONE
        column.addView(reset, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = ui.px(18) })
        return column
    }

    /** Words from the keyboard you used before: from its export file, or from the phone's own dictionary. */
    private fun buildBringWords(): View {
        val column = ui.column(20).apply { setPadding(ui.px(20), 0, ui.px(20), ui.px(26)) }
        column.addView(ui.pageTitle("Bring your words", ui.roundButton(Mark(Mark.Kind.BACK, ui.dp)) { sub = null; render() }))
        column.addView(ui.text("Myna takes the words you taught your old keyboard, so it suggests them and stops changing them.", 500, 15f,
            android.graphics.Color.argb(205, 41, 35, 31)), ui.lp(bottom = 14))
        column.addView(ui.group(
            ui.setting("From a file", "A Gboard or SwiftKey export, or any list of words", chevron()) {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_WORDS)
            },
            ui.setting("From this phone's dictionary", "Words other keyboards saved on this phone", chevron()) {
                importNote = "Reading the phone's dictionary"; shown = ""; render()
                Thread({ val r = VocabularyImport.fromPhoneDictionary(applicationContext); runOnUiThread { showImport(r) } }, "myna-import").start()
            },
        ))
        if (importNote.isNotEmpty()) column.addView(ui.column().apply {
            setPadding(ui.px(16), ui.px(14), ui.px(16), ui.px(14)); background = ui.rounded(Brand.INK, 18f)
            addView(ui.text(importNote, 650, 15.5f, Brand.OAT).apply { setLineSpacing(0f, 1.2f) })
        }, ui.lp(bottom = 12))

        column.addView(ui.text("How to get your words out", 700, 17f), ui.lp(top = 8, bottom = 10))
        for ((keyboard, how) in VocabularyImport.HELP) column.addView(ui.column().apply {
            setPadding(ui.px(16), ui.px(14), ui.px(16), ui.px(14)); background = ui.rounded(Brand.OAT, 18f)
            addView(ui.text(keyboard, 700, 15.5f))
            addView(ui.text(how, 500, 14.5f, android.graphics.Color.argb(205, 41, 35, 31)).apply { setLineSpacing(0f, 1.2f) }, ui.lp(top = 4))
        }, ui.lp(bottom = 10))
        return column
    }

    private fun showImport(r: VocabularyImport.Result) {
        val found = r.words.size + r.shortcuts.size
        importNote = r.error ?: when {
            found == 0 -> "No words found in that."
            r.added == 0 -> "Myna already knew all $found of them."
            else -> "${r.added} new ${if (r.added == 1) "word" else "words"} added from ${r.source}. $found found in all."
        }
        shown = ""; render()
    }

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

    private fun downloadSwipe() {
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
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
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
        val versions = "App ${BuildConfig.VERSION_NAME} · ${modelName(Updater.modelVersion(this))}"
        val size = st.message.substringAfterLast(" · ")
        footer?.text = when (st.phase) {
            Updater.Phase.CHECKING -> "Checking for updates"
            Updater.Phase.DOWNLOADING_MODEL -> "Getting ${modelName(st.liveModelVersion)} · $size"
            Updater.Phase.DOWNLOADING_APP -> "Getting the app update · $size"
            Updater.Phase.ERROR -> "$versions\n${st.message}"
            Updater.Phase.IDLE -> "$versions · $checked"
        }
    }

    private fun modelName(version: Int) = if (version > 0) "Myna $version" else "Myna"

    // ---- actions -------------------------------------------------------------------------

    private fun askMic() =
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)

    private fun openAccessibility() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        Toast.makeText(this, "Tap Myna, then switch it on", Toast.LENGTH_LONG).show()
    }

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

    private fun bubbleEnabled(): Boolean {
        val want = ComponentName(this, BubbleService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return enabled.split(':').any { it.equals(want, ignoreCase = true) }
    }

    // ---- the parts -----------------------------------------------------------------------

    private fun addUpdateCard(column: LinearLayout) {
        if (Updater.pendingApk(this) == null) return
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.px(18), 0, ui.px(10), 0); minimumHeight = ui.px(62)
            background = ui.rounded(Brand.INK, 18f)
            addView(ui.text("Update ready", 650, 18f, Brand.OAT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(ui.text("Install", 700, 16f).apply {
                gravity = Gravity.CENTER; setPadding(ui.px(18), 0, ui.px(18), 0); minHeight = ui.px(42)
                background = ui.rounded(Brand.OAT, 21f)
                Brand.pressable(this); setOnClickListener { installUpdate() }
            })
        }, ui.lp(bottom = 10))
    }

    /**
     * One setup row. [done] shows a tick, [onTap] makes it the current step (chevron, tappable),
     * [waiting] fades a step whose turn has not come, [note] is the small text on the right and
     * [progress] 0..1 draws the download bar under it.
     */
    private fun row(label: String, done: Boolean = false, waiting: Boolean = false, note: String? = null,
                    progress: Float? = null, onTap: (() -> Unit)? = null): View {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.px(58)
            addView(ui.text(label, 650, 18f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            when {
                done -> addView(View(this@MainActivity).apply { background = Mark(Mark.Kind.TICK, ui.dp) }, LinearLayout.LayoutParams(ui.px(26), ui.px(26)))
                onTap != null -> addView(View(this@MainActivity).apply { background = Mark(Mark.Kind.CHEVRON, ui.dp) }, LinearLayout.LayoutParams(ui.px(26), ui.px(26)))
                note != null -> addView(ui.text(note, 500, 15f, Brand.MUTED))
            }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.px(18), 0, ui.px(18), 0)
            background = ui.rounded(if (waiting) android.graphics.Color.argb(115, 247, 243, 235) else Brand.OAT, 18f)
            addView(line)
            if (progress != null) addView(LinearLayout(this@MainActivity).apply {
                background = ui.rounded(android.graphics.Color.argb(36, 41, 35, 31), 3f)
                val p = progress.coerceIn(0.01f, 1f)
                addView(View(this@MainActivity).apply { background = ui.rounded(Brand.INK, 3f) }, LinearLayout.LayoutParams(0, MATCH_PARENT, p))
                addView(View(this@MainActivity), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f - p))
            }, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(5)).apply { bottomMargin = ui.px(12) })
            if (onTap != null) { Brand.pressable(this, 0.985f); setOnClickListener { onTap() } }
            layoutParams = ui.lp(bottom = 10)
        }
    }
}
