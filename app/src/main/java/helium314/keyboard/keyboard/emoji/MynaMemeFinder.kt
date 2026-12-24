// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.MynaEmojiSuggest
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import java.io.File
import java.util.concurrent.Executors

/**
 * Myna: Meme Finder, the glue (design direction B "Lanes", `design/gboard-parity/meme-finder/`). One panel
 * ([MynaMemeFinderView], the GIF side of the emoji panel) reached from the top row's Meme Finder button, the strip's
 * meme ("More" in its tray, the GIF chip) and the emoji panel's GIFs tab.
 *
 * - **Opening** ([open]): with text in the box, the phone writes up to three angles from the sentence ON THE DEVICE
 *   ([MynaMemeAngles.derive]: mood from MynaTone, topic words from the tables, the user's taste); with an empty box the
 *   panel shows Favourites, Recent, the reaction chips, My taste and Trending. Nothing is sent by opening it when the
 *   feature is off (the panel then shows the one switch and what it would search).
 * - **The session** ([Session]): the angles, the mood chosen in the selector and whether the panel took the whole
 *   keyboard (from the top row) last while the panel and its search field are used; never the message itself.
 * - **What it learns** ([MynaMemeTaste], [MynaMemeLibrary]): on the phone only, never in incognito, password or
 *   no-learning fields ([mayLearn]); in incognito, password, email, URL and number fields the feature does not open
 *   at all ([MynaGif.fieldAllowed]).
 */
object MynaMemeFinder {
    private const val TAG = "MynaMemeFinder"
    /**
     * "Suggest new memes while I type": LIVE strip suggestions; off: only memes saved on the phone. On by default since
     * 2.7.1, and only ever with "GIFs and memes" on: with it off the strip showed a search pill where a meme was expected.
     */
    const val PREF_LIVE = "myna_gif_live"
    const val DEFAULT_LIVE = true

    fun live(c: Context) = c.prefs().getBoolean(PREF_LIVE, DEFAULT_LIVE)

    /**
     * One opening of the panel. Myna 2.6.1: it keeps the moods read for the message ([scores]: subcategory ids of
     * [MynaMemeMoods] and their scores, table data only), the mood chosen in the drop-down ([selected]) and the strip's
     * own offer handed over ([seed]); never the message itself.
     */
    class Session(
        val scores: Map<String, Float>,
        var selected: String,
        /** Opened from the top row or the strip: the panel takes the keyboard (no emoji bottom bar). */
        val full: Boolean,
        val seed: List<MynaMemeAngles.Angle> = emptyList(),
        /** The message reads as Hinglish: a subcategory's desi search comes before its global one. */
        val desiFirst: Boolean = true,
    ) {
        /** The searches of the chosen mood (what the off state says it would search). */
        val angles: List<MynaMemeAngles.Angle> get() = MynaMemeMoods.sections(selected, scores, seed = seed).flatMap { it.lanes }
    }

    @Volatile var session: Session? = null
        private set

    /**
     * The moods of the sentence at the cursor, read ON THE PHONE: the mood model's probabilities (or the rules') and the
     * table's lexicon ([MynaMemeMoods.scores]). A sensitive sentence gives none.
     */
    class Reading(val scores: Map<String, Float>, val topic: List<MynaMemeAngles.Angle>, val desiFirst: Boolean)

    fun readMessage(): Reading {
        val (tokens, reading) = MynaEmojiSuggest.messageReading() ?: return Reading(emptyMap(), emptyList(), true)
        if (reading?.sensitive == true) return Reading(emptyMap(), emptyList(), true)
        return Reading(MynaMemeMoods.scores(tokens, MynaMemeMoods.classProbs(reading)), MynaMemeMoods.topicSeed(tokens),
            MynaMemeMoods.hinglish(tokens))
    }

    /**
     * A session for the message now (or the empty box): the drop-down on the best mood ([MynaMemeMoods.selectedFor]);
     * [seed] (the strip's offer) or else the message's topic search ("late again") comes first.
     */
    fun sessionFor(full: Boolean, seed: List<MynaMemeAngles.Angle> = emptyList()): Session {
        val r = readMessage()
        return Session(r.scores, MynaMemeMoods.selectedFor(r.scores), full, seed.ifEmpty { r.topic }, r.desiFirst)
    }

    /**
     * Opens the Meme Finder. [angles]: the strip's own offer (its tray's More), shown first; the moods come from the
     * sentence at the cursor now. [full]: the panel takes the whole keyboard (top row, strip); false from the emoji
     * panel's GIFs tab.
     */
    @JvmStatic
    @JvmOverloads
    fun open(angles: List<MynaMemeAngles.Angle>?, full: Boolean = true) {
        session = sessionFor(full, angles.orEmpty())
        MynaGif.requestOpen("", MynaGifGate.Cause.OPENED_GIF_TAB)
        KeyboardSwitcher.getInstance().setEmojiKeyboard()
    }

    /** The emoji panel's GIFs tab: the same panel inside the emoji panel (moods from the message too). */
    fun sessionForTab(): Session {
        session?.let { if (!it.full) return it }
        return sessionFor(full = false).also { session = it }
    }

    /** The panel closed for good (not into its search field): the session ends. */
    fun endSession() { session = null }

    /** The Meme Finder may open in this field (also with the feature off: it then shows its switch). */
    fun mayOpen() = MynaGif.fieldAllowed()

    // ---------------------------------------------------------------- learning and the library

    private val io by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "MynaMeme").apply { isDaemon = true } } }
    @Volatile private var tasteLoaded: MynaMemeTaste? = null
    @Volatile private var libraryLoaded: MynaMemeLibrary? = null
    private var appDir: File? = null

    /** The app's files, set by the keyboard service at start ([init]). */
    @JvmStatic
    fun init(c: Context) {
        val app = c.applicationContext ?: c
        synchronized(this) {
            if (appDir != null) return
            appDir = app.filesDir
            libraryLoaded = MynaMemeLibrary(File(app.noBackupFilesDir, "myna_memes"))
        }
        io.execute {
            val t = MynaMemeTaste()
            runCatching { tasteFile()?.takeIf { it.isFile }?.let { t.load(it.readLines()) } }.onFailure { Log.w(TAG, "could not read the meme taste") }
            tasteLoaded = t
        }
    }

    private fun tasteFile() = appDir?.let { File(File(it, "myna"), "meme_taste.txt") }

    /** The taste (empty until it is read). */
    fun taste(): MynaMemeTaste = tasteLoaded ?: MynaMemeTaste()

    fun library(c: Context): MynaMemeLibrary = libraryLoaded ?: synchronized(this) {
        libraryLoaded ?: MynaMemeLibrary(File(c.applicationContext.noBackupFilesDir, "myna_memes")).also { libraryLoaded = it }
    }

    /** Learning is allowed in this field: not incognito, not a password, not a no-learning box, personalisation on. */
    fun mayLearn(): Boolean {
        val sv = Settings.getValues() ?: return false
        val ia = sv.mInputAttributes ?: return false
        return mayLearn(sv.mIncognitoModeEnabled, ia.mIsPasswordField, ia.mNoLearning, sv.mUsePersonalizedDicts)
    }

    /** The rule of [mayLearn], pure (tested): never in incognito, a password or a no-learning box, nor with learning off. */
    fun mayLearn(incognito: Boolean, password: Boolean, noLearning: Boolean, personalised: Boolean) =
        !incognito && !password && !noLearning && personalised

    /** [item] was sent (found with [angle]): the library keeps it with its preview; the taste learns its kinds. */
    fun recordSent(c: Context, item: MynaGifItem, angle: MynaMemeAngles.Angle?, previewBytes: ByteArray?) {
        val app = c.applicationContext
        val learn = mayLearn()
        io.execute {
            if (!learn) return@execute // incognito / learning off: not even the Recent list (REVIEW-5 minor 8)
            runCatching { MynaGifRecents.add(app.noBackupFilesDir, item) }
            val kinds = MynaMemeAngles.kindsOf(item.title, angle?.words)
            library(app).add(item, tagsFor(kinds, angle), angle?.mood?.name, favourite = false, previewBytes = previewBytes)
            tasteLoaded?.let { it.record(kinds, angle?.mood?.name); saveTaste(it) }
        }
    }

    /** "Save to favourites". */
    fun favourite(c: Context, item: MynaGifItem, angle: MynaMemeAngles.Angle?, previewBytes: ByteArray?) {
        val app = c.applicationContext
        val learn = mayLearn()
        io.execute {
            val kinds = MynaMemeAngles.kindsOf(item.title, angle?.words)
            library(app).add(item, tagsFor(kinds, angle), angle?.mood?.name, favourite = true, previewBytes = previewBytes)
            if (learn) tasteLoaded?.let { it.record(kinds, angle?.mood?.name, 2f); saveTaste(it) }
        }
    }

    fun unfavourite(c: Context, id: String) { val app = c.applicationContext; io.execute { library(app).unfavourite(id) } }

    /**
     * "Less like this": its kinds weigh less in the taste (which searches it adds). KLIPY's results themselves are never
     * hidden, filtered or re-ordered on the phone (its integration rules, 2.6.1).
     */
    fun lessLike(item: MynaGifItem, angle: MynaMemeAngles.Angle?) {
        if (!mayLearn()) return
        io.execute { tasteLoaded?.let { it.lessLike(item.id, MynaMemeAngles.kindsOf(item.title, angle?.words)); saveTaste(it) } }
    }

    /** A chip removed from the My taste row. */
    fun forgetKind(kind: String) { io.execute { tasteLoaded?.let { it.forget(kind); saveTaste(it) } } }

    /** The tags a library entry is matched by: its kinds, the angle's words and the mood. */
    fun tagsFor(kinds: List<String>, angle: MynaMemeAngles.Angle?): List<String> =
        // a "Describe a meme" query is the user's own typing: never kept as a tag on disk (REVIEW-5 minor 8)
        (kinds + listOfNotNull(angle?.words?.takeIf { angle.source != MynaMemeAngles.Source.DESCRIBED }, angle?.mood?.name)).distinct()

    private fun saveTaste(t: MynaMemeTaste) {
        val f = tasteFile() ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(t.toLines().joinToString("\n"))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    /** "Clear learned data" and "Recent GIFs": the library (recents, favourites, their previews) and the taste go. */
    @JvmStatic
    fun clear(c: Context) {
        val app = c.applicationContext
        session = null
        io.execute {
            library(app).clear()
            tasteLoaded?.clear()
            File(File(app.filesDir, "myna"), "meme_taste.txt").delete()
        }
        helium314.keyboard.latin.suggestions.MynaMemeStrip.clearLearned(app)
    }
}
