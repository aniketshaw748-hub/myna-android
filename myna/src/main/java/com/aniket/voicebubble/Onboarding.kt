// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Paint
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max

/**
 * Myna's first run: one picture, one heading, one decision per screen (design/onboarding). The speech model starts
 * downloading on the first screen and the bird in the pill top right fills with it on every screen after that.
 *
 * Order: Download, Microphone, Turn on Myna, Pick Myna, Bring your words, Swipe to type, Paste screenshots,
 * Help make Myna better, then Almost ready (only while the model is still downloading) or Ready.
 * [MainActivity] hosts it until it is [finished]; people who set Myna up before it existed never see it ([needed]).
 */
class Onboarding(private val ui: Ui, private val host: Host) {

    /** What the onboarding needs from the activity it lives in. */
    interface Host {
        fun keyboardOn(): Boolean
        fun keyboardChosen(): Boolean
        fun bubbleEnabled(): Boolean
        fun askMic()
        fun openKeyboardList()
        fun showKeyboardPicker()
        /** Swipe typing can be switched on here: not on already, not downloading, and this phone's processor has the library. */
        fun swipeAvailable(): Boolean
        fun downloadSwipe()
        /** Leave the onboarding for Home. */
        fun finished()
    }

    enum class Step { DOWNLOAD, MIC, KB_ON, KB_PICK, WORDS, SWIPE, SHOTS, HELP, ALMOST, READY }

    companion object {
        const val ASK_MIC = 1                   // the same request codes MainActivity uses
        const val ASK_PHOTOS = 2
        const val PICK_ZIP = 8

        private fun prefs(c: Context) = c.getSharedPreferences("onboarding", Context.MODE_PRIVATE)

        /**
         * True while the first run is not over. Someone who already had everything set up (model, microphone,
         * keyboard) before this onboarding existed counts as done and never sees it.
         */
        fun needed(c: Context, setUp: Boolean): Boolean {
            val p = prefs(c)
            if (p.getBoolean("done", false)) return false
            if (!p.getBoolean("started", false) && setUp) { p.edit().putBoolean("done", true).apply(); return false }
            return true
        }

        /** Remembers the keyboard in use before Myna, the first time Myna opens (it is the one to bring words from). */
        fun rememberPreviousKeyboard(c: Context) {
            val p = prefs(c)
            if (p.contains("prev_ime")) return
            val current = Settings.Secure.getString(c.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: return
            val pkg = ComponentName.unflattenFromString(current)?.packageName ?: return
            if (pkg != c.packageName) p.edit().putString("prev_ime", pkg).apply()
        }

        /** Keyboards that can hand their words over on the phone, and the line that says how. */
        private val EXPORT = mapOf(
            "com.google.android.inputmethod.latin" to "In Gboard, tap Export, then Myna.",
            "dev.patrickgold.florisboard" to "In FlorisBoard, tap Export, then Myna.",
            "com.menny.android.anysoftkeyboard" to "In AnySoftKeyboard, tap Backup, then Myna.",
        )
        private val SAMPLE = listOf("Aarav", "yaar", "Behala", "accha", "Zomato", "chai", "thik hai", "kal milte", "IIT", "bhai", "Howrah")
    }

    private val a = ui.a
    private val p = prefs(a)
    private fun px(v: Float) = ui.px(v)
    private val still = !Art.motion()

    // ---- the frame: top bar (back, steps, download pill) and the page under it --------------------------------------

    val view = FrameLayout(a).apply { setBackgroundColor(Brand.ground); clipChildren = false }
    private val column = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    private val topBar = FrameLayout(a).apply { setPadding(px(22f), 0, px(22f), 0); clipChildren = false }
    private val stage = FrameLayout(a).apply { clipChildren = false }
    private val dots = StepDots(a)
    private val backButton = View(a).apply {
        background = object : android.graphics.drawable.Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun draw(c: android.graphics.Canvas) {
                paint.color = Brand.card
                c.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), bounds.width() / 2f, paint)
                Art.glyph(c, "back", bounds.exactCenterX(), bounds.exactCenterY(), px(22f).toFloat(), Brand.text, paint)
            }
            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
            @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }
        contentDescription = "Back"
        Brand.pressable(this, 0.94f); setOnClickListener { back() }
    }
    private val pillBird = LevelBird(a, 26f, stroke = 62f)
    private val pillText = ui.text("", 700, 15f).apply { fontFeatureSettings = "tnum" }
    private val pill = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(px(12f), 0, px(15f), 0); background = ui.rounded(Brand.card, 22f)
        addView(pillBird); addView(pillText, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(8f) })
        contentDescription = "Speech model download"
        setOnClickListener { if (Updater.state.phase == Updater.Phase.ERROR) startDownload() }
    }

    init {
        topBar.addView(backButton, FrameLayout.LayoutParams(px(44f), px(44f), Gravity.START or Gravity.CENTER_VERTICAL))
        topBar.addView(dots, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        topBar.addView(pill, FrameLayout.LayoutParams(WRAP_CONTENT, px(44f), Gravity.END or Gravity.CENTER_VERTICAL))
        column.addView(topBar, LinearLayout.LayoutParams(MATCH_PARENT, px(56f)))
        column.addView(stage, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        view.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // Keep clear of the status and navigation bars when the window draws under them (Android 15 and newer).
        view.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            v.post {
                val at = IntArray(2); v.getLocationOnScreen(at)
                val screen = v.rootView.height
                column.setPadding(0, max(0, bars.top - at[1]), 0, max(0, at[1] + v.height - (screen - bars.bottom)))
            }
            insets
        }
        p.edit().putBoolean("started", true).apply()
    }

    // ---- where we are -----------------------------------------------------------------------------------------------

    private var step = Step.DOWNLOAD
    private val history = ArrayDeque<Step>()     // the steps shown before this one, for Back
    private var awaiting: Step? = null           // a system screen this step opened; move on when it did its job
    private var page: View? = null
    private var busy = false                     // the bird is flying into the pill
    private var maxPercent = 0
    private var lastPhase: Updater.Phase? = null

    private fun mic() = a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun keyboardSet() = host.keyboardChosen() || host.bubbleEnabled()

    private fun needs(s: Step): Boolean = when (s) {
        Step.DOWNLOAD -> !Updater.modelWanted(a)
        Step.MIC -> !mic()
        Step.KB_ON -> !host.keyboardOn() && !keyboardSet()
        Step.KB_PICK -> !keyboardSet()
        Step.WORDS -> previous != null
        Step.SWIPE -> host.swipeAvailable()
        Step.SHOTS -> !ScreenshotAccess.granted(a)
        Step.HELP -> true
        Step.ALMOST -> Updater.modelFile(a) == null
        Step.READY -> true
    }

    private fun optional(s: Step) = s in setOf(Step.WORDS, Step.SWIPE, Step.SHOTS, Step.HELP)

    /** Where someone opening the app continues: the first step that still needs doing (each optional step shows once). */
    private fun firstNeeded(): Step {
        val passed = p.getInt("pos", -1)
        return Step.values().first { s -> if (optional(s)) s.ordinal > passed && needs(s) else needs(s) }
    }

    private fun nextAfter(s: Step): Step = Step.values().first { it.ordinal > s.ordinal && needs(it) }

    private var begun = false

    /** Shows the right step, the first time only (the host calls it on every render). */
    fun start() {
        if (begun) return
        begun = true
        val s = firstNeeded()
        if (s == Step.WORDS) enterWords() else show(s, forward = true, first = true)
    }

    /** On to the next step that is needed; an optional step counts as seen once you leave it forwards. */
    private fun advance() {
        awaiting = null
        if (optional(step)) p.edit().putInt("pos", max(p.getInt("pos", -1), step.ordinal)).apply()
        val next = nextAfter(step)
        if (next == Step.WORDS) enterWords() else go(next)
    }

    private fun go(next: Step) {
        if (step != Step.DOWNLOAD && step != Step.ALMOST && step != next) history.addLast(step)
        show(next, forward = true)
    }

    fun canGoBack() = step == Step.READY || (history.isNotEmpty() && dotOf(step) >= 2)

    /** Back: the step before, or from Ready to Home. False when there is nowhere to go (the app closes). */
    fun back(): Boolean {
        if (busy) return true
        if (step == Step.READY) { leaveReady(); return true }
        if (dotOf(step) < 2) return false
        val prev = history.removeLastOrNull() ?: return false
        awaiting = null
        show(prev, forward = false)
        return true
    }

    private fun dotOf(s: Step) = when (s) {
        Step.DOWNLOAD, Step.MIC -> 1
        Step.KB_ON, Step.KB_PICK -> 2
        Step.WORDS -> 3
        Step.SWIPE -> 4
        Step.SHOTS -> 5
        Step.HELP -> 6
        else -> 0
    }

    // ---- staying in step with the phone -------------------------------------------------------------------------------

    /** The activity looked again (resumed, a dialog closed, the download moved): follow what changed. */
    fun refresh() {
        if (busy) return
        updatePill()
        val model = Updater.modelFile(a) != null
        when (awaiting) {
            Step.MIC -> if (mic()) advance()
            Step.KB_ON -> if (host.keyboardOn()) advance()
            Step.KB_PICK -> if (keyboardSet()) advance()
            Step.SHOTS -> if (ScreenshotAccess.granted(a)) { Prefs(a).pasteScreenshots = true; advance() }
            else -> {}
        }
        when (step) {
            Step.DOWNLOAD -> downloadTexts()
            Step.MIC -> micArt?.level = level()
            Step.ALMOST -> if (model) show(Step.READY, forward = true) else almostTexts()
            else -> {}
        }
        // The model was asked for but nothing is downloading (the app was closed, or an update check was running when
        // Download was tapped): start it again. A failed download waits for a tap on Retry.
        val phase = Updater.state.phase
        if (phase != lastPhase && phase == Updater.Phase.IDLE && !model && Updater.modelWanted(a)) Updater.run(a, force = true)
        lastPhase = phase
    }

    /** Back in the app after another one (Gboard, the app's permissions). */
    fun resumed() {
        if (awaiting == Step.WORDS && step == Step.WORDS && words is Words.Waiting) { words = Words.Returned; rebuild() }
        if (awaiting == Step.MIC && mic()) advance()
        lastPhase = null                         // look at the download afresh
    }

    fun paused() { view.removeCallbacks(listen) }

    fun onPermissions(code: Int) {
        when (code) {
            ASK_MIC -> if (step == Step.MIC) {
                if (mic()) advance() else { p.edit().putBoolean("mic_denied", true).apply(); awaiting = null; rebuild() }
            }
            ASK_PHOTOS -> if (step == Step.SHOTS) {
                if (ScreenshotAccess.granted(a)) { Prefs(a).pasteScreenshots = true; advance() }
                else { photosShort = true; awaiting = null; rebuild() }
            }
        }
    }

    // ---- the download -----------------------------------------------------------------------------------------------

    private fun percent(): Int {
        if (Updater.modelFile(a) != null) return 100
        val st = Updater.state
        if (st.phase == Updater.Phase.DOWNLOADING_MODEL) maxPercent = max(maxPercent, (st.progress * 100).toInt().coerceIn(0, 99))
        return maxPercent                         // never goes backwards
    }

    private fun level() = percent() / 100f

    private fun updatePill() {
        val pct = percent()
        pillBird.level(level())
        pillText.text = when {
            pct >= 100 -> "Ready"
            Updater.state.phase == Updater.Phase.ERROR -> "Retry"
            else -> "$pct%"
        }
    }

    private fun startDownload() {
        Updater.wantModel(a)
        Updater.run(a, force = true)
        lastPhase = Updater.state.phase
        updatePill()
    }

    private fun modelName() = Updater.state.liveModelVersion.let { if (it > 0) "Myna $it" else "Myna" }

    private fun onWifi() = Updater.isUnmetered(a)
    private fun online() = a.getSystemService(ConnectivityManager::class.java).activeNetwork != null

    // ---- pages ------------------------------------------------------------------------------------------------------

    private var bigBird: LevelBird? = null
    private var micArt: MicArt? = null
    private var mainButton: TextView? = null
    private var slotText: TextView? = null
    private var lineText: TextView? = null
    private var field: EditText? = null
    private var readyBird: LevelBird? = null

    private fun show(s: Step, forward: Boolean, first: Boolean = false) {
        step = s
        bigBird = null; micArt = null; mainButton = null; slotText = null; lineText = null; field = null; readyBird = null
        view.removeCallbacks(listen)
        val next = build(s)
        val old = page
        page = next
        stage.addView(next, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val shift = px(24f).toFloat() * (if (forward) 1 else -1)
        if (old != null) {
            if (still) stage.removeView(old)
            else old.animate().alpha(0f).translationX(-shift).setDuration(160).withEndAction { stage.removeView(old) }.start()
        }
        if (!still && !first) {
            next.alpha = 0f; next.translationX = shift
            next.animate().alpha(1f).translationX(0f).setStartDelay(60).setDuration(260).setInterpolator(DecelerateInterpolator(1.5f)).start()
        }
        updateTopBar()
        if (s == Step.READY) onReady()
    }

    /** Builds the current step's page again in place (its button or line changed). */
    private fun rebuild() {
        val old = page ?: return
        val again = build(step)
        stage.removeView(old); page = again
        stage.addView(again, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun updateTopBar() {
        val n = dotOf(step)
        topBar.visibility = if (step == Step.READY) View.GONE else View.VISIBLE
        dots.visibility = if (n > 0) View.VISIBLE else View.INVISIBLE
        if (n > 0) dots.step(n)
        fade(backButton, n >= 2 && history.isNotEmpty())
        fade(pill, n > 0 && step != Step.DOWNLOAD && Updater.modelWanted(a))
        updatePill()
    }

    private fun fade(v: View, on: Boolean) {
        val want = if (on) View.VISIBLE else View.INVISIBLE
        if (v.visibility == want) return
        if (still || !on) { v.visibility = want; v.alpha = 1f; return }
        v.alpha = 0f; v.visibility = View.VISIBLE; v.animate().alpha(1f).setDuration(220).start()
    }

    private fun build(s: Step): View = when (s) {
        Step.DOWNLOAD -> {
            val bird = LevelBird(a, 330f).also { bigBird = it }
            screen(bird, "Talk. Myna types.", "Your voice never leaves this phone.", one("") { onDownloadTap() }, slot = "")
                .also { downloadTexts() }
        }
        Step.MIC -> screen(MicArt(a, level()).also { micArt = it }, "Let Myna hear you", "It listens only after you tap the bird.",
            one(if (!mic() && p.getBoolean("mic_denied", false)) "Open settings" else "Allow microphone") { onMicTap() })
        Step.KB_ON -> screen(ImeArt(a, false, otherName()), "Turn on Myna", "Flip the switch and tap OK.",
            one("Open keyboard list") {
                if (host.keyboardOn()) advance() else { awaiting = Step.KB_ON; host.openKeyboardList() }
            })
        Step.KB_PICK -> screen(ImeArt(a, true, otherName()), "Now pick Myna", "One more tap makes it your keyboard.",
            one("Switch keyboard") {
                if (keyboardSet()) advance() else { awaiting = Step.KB_PICK; host.showKeyboardPicker() }
            })
        Step.WORDS -> wordsPage()
        Step.SWIPE -> screen(KeysArt(a, shot = false), "Swipe to type", "Uses Google's 1 MB swipe library.",
            two("Turn it off", { advance() }, "Keep it on", { host.downloadSwipe(); advance() }))
        Step.SHOTS -> screen(KeysArt(a, shot = true), "Paste screenshots",
            if (photosShort) "Pick Allow all, or screenshots can't show up." else "Pick Allow all when Android asks.",
            two("Not now", { advance() }, "Allow photos", { onPhotosTap() }))
        Step.HELP -> screen(ClipArt(a), "Help make\nMyna better", "Share future dictations to train Myna.",
            two("No thanks", { Prefs(a).donate = false; Donor.dropQueue(a); advance() },
                "Yes, share", { Prefs(a).donate = true; Donor.flush(a); advance() }),
            link = "What gets shared" to { ui.whatsShared() })
        Step.ALMOST -> {
            val bird = LevelBird(a, 330f, start = level()).also { bigBird = it }
            screen(bird, "Almost ready", "", one("Done") { onAlmostTap() }).also { almostTexts() }
        }
        Step.READY -> readyPage()
    }

    /** One screen of the design: picture (fills the space), heading and line (at least 128 high), buttons, a 48 slot. */
    private fun screen(picture: View?, title: String, line: String?, buttons: View, slot: String? = null,
                       link: Pair<String, () -> Unit>? = null): View {
        val page = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        page.addView(Fit().apply {
            picture?.let { addView(it, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER)) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        page.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(26f), 0, px(26f), 0); minimumHeight = px(128f)
            addView(ui.text(title, 800, 38f).apply {
                letterSpacing = -0.028f; gravity = Gravity.CENTER; lineHeight = px(38f * 1.04f)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            if (line != null) addView(ui.text(line, 500, 17f, Art.muted).apply {
                gravity = Gravity.CENTER; lineHeight = px(17f * 1.38f); maxWidth = px(330f)
                lineText = this
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = px(12f) })
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        page.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(22f), px(40f), px(22f), px(24f))
            addView(buttons, LinearLayout.LayoutParams(MATCH_PARENT, px(60f)))
            addView(FrameLayout(a).apply {
                if (slot != null) addView(ui.text(slot, 600, 15f, Art.muted).apply { gravity = Gravity.CENTER; slotText = this },
                    FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
                if (link != null) addView(ui.text(link.first, 700, 17f).apply {
                    paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG; gravity = Gravity.CENTER
                    setPadding(px(20f), 0, px(20f), 0); minHeight = px(44f)
                    setOnClickListener { link.second() }
                }, FrameLayout.LayoutParams(WRAP_CONTENT, px(44f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(MATCH_PARENT, px(48f)))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return page
    }

    /** The picture's space: a picture that doesn't fit (a short screen, landscape) is scaled down, never cropped. */
    private inner class Fit : FrameLayout(a) {
        private var fitted = 1f
        init { clipChildren = false }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            val child = getChildAt(0) ?: return
            if (child.measuredWidth == 0 || child.measuredHeight == 0) return
            val k = minOf(1f, height.toFloat() / child.measuredHeight, width.toFloat() / child.measuredWidth).coerceAtLeast(0f)
            if (k != fitted) { fitted = k; child.scaleX = k; child.scaleY = k }
        }
    }

    private fun button(label: String, soft: Boolean, onClick: () -> Unit) = ui.text(label, 700, 18f, if (soft) Brand.text else Brand.onButton).apply {
        gravity = Gravity.CENTER; maxLines = 1
        background = ui.rounded(if (soft) Brand.card else Brand.button, 30f)
        Brand.pressable(this); setOnClickListener { if (!busy) onClick() }
    }

    private fun one(label: String, onClick: () -> Unit) = button(label, false, onClick).also { mainButton = it }

    private fun two(soft: String, onSoft: () -> Unit, main: String, onMain: () -> Unit) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(button(soft, true, onSoft), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginEnd = px(5f) })
        addView(button(main, false, onMain).also { mainButton = it }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = px(5f) })
    }

    // ---- 1 Download, Microphone ---------------------------------------------------------------------------------------

    private fun downloadTexts() {
        val wifi = onWifi(); val net = online()
        mainButton?.text = if (!wifi && net) "Download anyway" else "Download ${modelName()}"
        slotText?.text = when {
            wifi -> "700 MB, once. You're on Wi-Fi."
            net -> "700 MB, once. You're on mobile data."
            else -> "700 MB, once. You're offline."
        }
    }

    /** Download: the hollow bird starts inking in, then shrinks into the pill top right and rides along from there. */
    private fun onDownloadTap() {
        startDownload()
        val bird = bigBird
        if (bird == null || still) { advance(); return }
        busy = true
        bird.level(max(0.03f, level()))
        (page as? ViewGroup)?.let { pg -> for (i in 1 until pg.childCount) pg.getChildAt(i).animate().alpha(0f).setDuration(220).start() }
        pill.visibility = View.VISIBLE; pill.alpha = 0f
        view.postDelayed({
            val from = IntArray(2); bird.getLocationInWindow(from)
            val to = IntArray(2); pillBird.getLocationInWindow(to)
            val s = pillBird.width.toFloat() / bird.width
            bird.pivotX = 0f; bird.pivotY = 0f
            bird.animate().translationX((to[0] - from[0]).toFloat()).translationY((to[1] - from[1]).toFloat())
                .scaleX(s).scaleY(s).setDuration(560).setInterpolator(DecelerateInterpolator(1.6f))
                .withEndAction { busy = false; page?.let { stage.removeView(it) }; page = null; advance() }.start()
            pill.animate().alpha(1f).setStartDelay(380).setDuration(200).start()
        }, 520)
    }

    private fun onMicTap() {
        when {
            mic() -> advance()
            p.getBoolean("mic_denied", false) -> {
                awaiting = Step.MIC
                a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}")))
            }
            else -> { awaiting = Step.MIC; host.askMic() }
        }
    }

    // ---- 3 Bring your words -------------------------------------------------------------------------------------------

    private data class Prev(val pkg: String, val name: String, val line: String?, val settings: ComponentName?)

    /** The keyboard used before Myna: the one saved when Myna first opened, else another keyboard switched on. */
    private val previous: Prev? by lazy {
        val imm = a.getSystemService(InputMethodManager::class.java)
        val list = imm.enabledInputMethodList.filter { it.packageName != a.packageName }
        val saved = p.getString("prev_ime", null)
        val typing = list.filter { imi -> (0 until imi.subtypeCount).any { imi.getSubtypeAt(it).mode == "keyboard" } || imi.subtypeCount == 0 }
        val imi = list.firstOrNull { it.packageName == saved } ?: typing.firstOrNull { it.packageName in EXPORT } ?: typing.firstOrNull()
        val pkg = imi?.packageName ?: saved ?: return@lazy null
        val name = runCatching { imi?.loadLabel(a.packageManager)?.toString() }.getOrNull()
            ?: runCatching { a.packageManager.getApplicationLabel(a.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
            ?: return@lazy null
        Prev(pkg, name, EXPORT[pkg], imi?.settingsActivity?.let { ComponentName(pkg, it) })
    }

    private fun otherName() = previous?.name ?: "Gboard"

    private sealed class Words {
        object Waiting : Words()                 // nothing exported yet
        object Returned : Words()                // back from the old keyboard: pick the file it saved
        object Reading : Words()
        class Error(val line: String) : Words()
        class Moved(val words: List<String>) : Words()
    }
    private var words: Words = Words.Waiting
    private val found = LinkedHashSet<String>()  // every word brought over, from the file and the phone's dictionary
    private var photosShort = false              // photos were refused or only some allowed

    /** Words step: the phone's own dictionary comes over by itself; a keyboard that can export gets its own page. */
    private fun enterWords() {
        val prev = previous ?: return go(nextAfter(Step.WORDS))
        busy = true
        Thread({
            val r = runCatching { VocabularyImport.fromPhoneDictionary(a.applicationContext) }.getOrNull()
            a.runOnUiThread {
                busy = false
                if (r != null) { found.addAll(r.words); found.addAll(r.shortcuts.values) }
                when {
                    words is Words.Moved -> words = Words.Moved(found.toList())
                    prev.line != null -> {}                       // its page: export, then pick the file
                    found.isNotEmpty() -> words = Words.Moved(found.toList())
                    else -> { go(nextAfter(Step.WORDS)); return@runOnUiThread }   // nothing to bring: no page
                }
                go(Step.WORDS)
            }
        }, "myna-words").start()
    }

    private fun wordsPage(): View {
        val prev = previous
        return when (val w = words) {
            is Words.Moved -> {
                val chips = w.words.filter { it.length <= 14 }.take(11).ifEmpty { SAMPLE }
                screen(WordsArt(a, chips, filled = true), "${w.words.size} ${if (w.words.size == 1) "word" else "words"} moved in", null,
                    one("Next") { advance() })
            }
            else -> {
                val line = when (w) {
                    is Words.Error -> w.line
                    else -> prev?.line ?: ""
                }
                val main = when (w) {
                    Words.Reading -> "Reading…"
                    Words.Returned, is Words.Error -> "Pick the file"
                    else -> "Open ${prev?.name ?: "Gboard"}"
                }
                screen(WordsArt(a, SAMPLE, filled = false), "Bring your words", line, two("Skip", { advance() }, main) {
                    when (words) {
                        Words.Reading -> {}
                        Words.Returned, is Words.Error -> pickZip()
                        else -> openOldKeyboard()
                    }
                })
            }
        }
    }

    /** Opens the old keyboard's settings, where its export is (Gboard: Dictionary > Personal dictionary). */
    private fun openOldKeyboard() {
        val prev = previous ?: return
        val intent = prev.settings?.let { Intent().setComponent(it) }
            ?: a.packageManager.getLaunchIntentForPackage(prev.pkg)
        awaiting = Step.WORDS
        if (intent == null || runCatching { a.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) {
            awaiting = null; words = Words.Returned; rebuild()
        }
    }

    /** The file picker, showing zip files (Gboard saves PersonalDictionary.zip). */
    private fun pickZip() {
        awaiting = null
        a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed")), PICK_ZIP)
    }

    /** A word list shared to Myna from the keyboard's export. True if the words page took it. */
    fun onSharedWords(uri: Uri): Boolean {
        if (step != Step.WORDS) return false
        onWordsFile(uri)
        return true
    }

    fun onWordsFile(uri: Uri?) {
        if (uri == null || step != Step.WORDS) return       // cancelled: back on the page, nothing lost
        words = Words.Reading; rebuild()
        Thread({
            val r = VocabularyImport.read(a.applicationContext, uri)
            a.runOnUiThread {
                found.addAll(r.words); found.addAll(r.shortcuts.values)
                words = when {
                    r.words.isEmpty() && r.shortcuts.isEmpty() -> Words.Error(r.error ?: "No words in that file. Pick the zip it saved.")
                    else -> Words.Moved(found.toList())
                }
                if (step == Step.WORDS) rebuild()
            }
        }, "myna-import").start()
    }

    // ---- 5 Screenshots ------------------------------------------------------------------------------------------------

    private fun onPhotosTap() {
        if (ScreenshotAccess.granted(a)) { Prefs(a).pasteScreenshots = true; advance(); return }
        val asked = p.getBoolean("photos_asked", false)
        if (asked && !a.shouldShowRequestPermissionRationale(ScreenshotAccess.permission)) {
            // Android won't ask again: Settings > Permissions > Photos and videos > Allow all.
            awaiting = Step.SHOTS
            a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}")))
            return
        }
        p.edit().putBoolean("photos_asked", true).apply()
        a.requestPermissions(arrayOf(ScreenshotAccess.permission), ASK_PHOTOS)
    }

    // ---- the end ------------------------------------------------------------------------------------------------------

    private fun almostTexts() {
        lineText?.text = "${percent()}% downloaded. Typing works now."
        bigBird?.level(level())
        mainButton?.text = if (Updater.state.phase == Updater.Phase.ERROR) "Retry" else "Done"
    }

    private fun onAlmostTap() {
        if (Updater.state.phase == Updater.Phase.ERROR) { startDownload(); almostTexts(); return }
        a.finish()                               // typing works now; Ready waits for the next open once the model is in
    }

    private fun readyPage(): View {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(LevelBird(a, 210f, start = 1f).also { readyBird = it },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(44f) })
        col.addView(LinearLayout(a).apply {             // the design's text block: 128 high, the heading 22 from its top
            orientation = LinearLayout.VERTICAL; minimumHeight = px(128f); setPadding(0, px(22f), 0, px(26f))
            addView(ui.text("Myna is ready", 800, 38f).apply {
                letterSpacing = -0.028f; gravity = Gravity.CENTER; lineHeight = px(38f * 1.04f)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(EditText(a).apply {
            hint = "Tap the bird, then talk"; setHintTextColor(Art.muted); setTextColor(Brand.text)
            Brand.type(this, 500, 19f); lineHeight = px(19f * 1.4f)
            gravity = Gravity.TOP or Gravity.START
            background = ui.rounded(Brand.card, 24f)
            setPadding(px(22f), px(20f), px(22f), px(20f))
            field = this
        }, LinearLayout.LayoutParams(MATCH_PARENT, px(126f)).apply { marginStart = px(22f); marginEnd = px(22f) })
        return col
    }

    /** Ready: setup is over. The field takes focus so Myna's keyboard comes up; the bird opens its bill while you talk. */
    private fun onReady() {
        p.edit().putBoolean("done", true).apply()
        val f = field ?: return
        f.postDelayed({
            f.requestFocus()
            a.getSystemService(InputMethodManager::class.java).showSoftInput(f, 0)
        }, if (still) 50 else 340)
        view.post(listen)
    }

    private val listen = object : Runnable {
        override fun run() {
            val bird = readyBird ?: return
            val want = if (Session.active) 1f else 0f
            bird.open = if (still) want else bird.open + (want - bird.open) * 0.3f
            view.postDelayed(this, 40)
        }
    }

    private fun leaveReady() {
        view.removeCallbacks(listen)
        field?.let { a.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
        host.finished()
    }
}
