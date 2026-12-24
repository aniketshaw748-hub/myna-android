// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import android.content.Context
import android.os.SystemClock
import helium314.keyboard.keyboard.emoji.MynaGif
import helium314.keyboard.keyboard.emoji.MynaGifBusy
import helium314.keyboard.keyboard.emoji.MynaGifClient
import helium314.keyboard.keyboard.emoji.MynaGifGate
import helium314.keyboard.keyboard.emoji.MynaGifItem
import helium314.keyboard.keyboard.emoji.MynaMemeAngles
import helium314.keyboard.keyboard.emoji.MynaMemeFinder
import helium314.keyboard.keyboard.emoji.MynaMemeLibrary
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.utils.Log
import java.io.File

/**
 * Myna: the meme in the suggestion strip (the owner's decision, December 2026), its state and where it comes from.
 *
 * - **When** ([MynaStripTiming]): rare: a confident mood (>= 0.85) or an exact reaction phrase, at a pause, at most one
 *   offer per sentence and not in two sentences in a row; the user's ignores back it off.
 * - **Which memes, LOCAL (default)**: only memes already on the phone ([MynaMemeLibrary]: favourites, recents, sent
 *   before, with their stored previews) whose tags fit the mood or topic. Nothing is sent while typing. When nothing
 *   saved fits, the slot shows a small "GIF" chip with the derived search words ([MynaMemeAngles], table words only);
 *   it loads only on a tap (the Meme Finder opens with those words).
 * - **LIVE** ("Suggest new memes while I type", [MynaMemeFinder.PREF_LIVE], on with GIFs since 2.7.1): at most one request per
 *   sentence, [MynaStripTiming.LIVE_PAUSE_MS] after the offer appears at a pause, only the derived search words, through
 *   the same gate ([MynaGifGate.mayRequest] with [MynaGifGate.Cause.LIVE_SUGGESTION]: the feature on, a key, a field
 *   that allows GIFs, not incognito, and the LIVE switch); typing on before the pause ends cancels it.
 * - The slot is a phony suggestion ([DICTIONARY]) inserted where the strip's left slot is ([leftSlotIndex]), like the
 *   emoji at the right ([MynaEmojiSuggest]); [SuggestionStripView] draws the meme cell there ([MynaMemeSlotView]).
 */
object MynaMemeStrip {
    private const val TAG = "MynaMemeStrip"
    const val DICTIONARY_TYPE = "myna_meme"
    @JvmField val DICTIONARY: Dictionary = Dictionary.PhonyDictionary(DICTIONARY_TYPE)

    @JvmStatic
    fun isMeme(info: SuggestedWordInfo?): Boolean = info != null && info.sourceDict === DICTIONARY

    fun phonyInfo(label: String) = SuggestedWordInfo(label, "", 0, SuggestedWordInfo.KIND_COMPLETION, DICTIONARY,
        SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)

    /** The index in the suggestion list that the strip shows in its left-most slot (the mirror of the emoji's). */
    @JvmStatic
    fun leftSlotIndex(willAutoCorrect: Boolean, omitTypedWord: Boolean): Int {
        for (i in 0 until SuggestedWords.MAX_SUGGESTIONS) {
            if (SuggestionStripLayoutHelper.getPositionInSuggestionStrip(i, willAutoCorrect, omitTypedWord, 1, 0) == 0) return i
        }
        return 1
    }

    /** What the strip may offer for this moment: the meme's key, its search angle and the tags it is matched by. */
    /**
     * The few real stock phrases that may raise a meme without a confident mood (REVIEW-5 M6: every reaction word,
     * "haan", "nahi", "wow", "party"..., made memes pop up mid-sentence). Trigger (lower case) to the search words.
     * They still need a pause point ([MynaStripTiming]: the phrase ends a clause or is the whole sentence).
     */
    private const val STOCK_PHRASE_WINDOW = 5
    val STOCK_MEME_PHRASES: Map<String, String> = mapOf(
        "happy birthday" to "happy birthday", "hbd" to "happy birthday",
        "congratulations" to "congratulations", "congrats" to "congratulations",
        "good morning" to "good morning", "good night" to "good night",
        "thank you so much" to "thank you", "kya baat hai" to "kya baat hai",
        "shabash" to "shabash", "shabaash" to "shabash", "well done" to "well done",
    )

    /** [model]: the mood model chose it ([confidence] is then its p(meme welcome), see [MynaStripTiming.MODEL_MEME_MIN_CONFIDENCE]). */
    data class Candidate(val key: String, val angle: MynaMemeAngles.Angle, val alternatives: List<MynaMemeAngles.Angle>,
                         val tags: List<String>, val confidence: Float, val stockPhrase: Boolean, val phraseWords: Int = 0,
                         val model: Boolean = false)

    /**
     * The meme candidate for the words at the cursor: an exact reaction phrase ([MynaGifSuggest.REACTIONS], "happy
     * birthday", "lol", "kya baat hai") or the sentence's mood; its angles from the tables ([MynaMemeAngles]). Pure but
     * for the taste it reads.
     *
     * With the mood model's answer ([MynaTone.Result.fromModel], [MynaMood]): no meme at all on a sensitive topic (not
     * even a stock phrase); else a mood meme needs p(meme welcome) >= [MynaMood.OFFER_THRESHOLD], for any mood the model
     * reads (NEUTRAL too: "ok", "thumbs up"), and its search words come from the class table
     * ([MynaMemeAngles.CLASS_PHRASES]) plus the topic tables. The rules' answer works as before.
     */
    fun candidate(triggers: List<String>, tone: MynaTone.Result?, tokens: List<String>, tasteKinds: List<String>): Candidate? {
        if (tone != null && tone.sensitive) return null
        val trigger = triggers.map { it.trim().lowercase() }.sortedByDescending { it.count { c -> c == ' ' } }
            .firstOrNull { t -> STOCK_MEME_PHRASES.containsKey(t) }
            // 2.7.1: "congratulations bhai", "happy birthday yaar": the phrase, with a word or two after it
            ?: tokens.takeLast(STOCK_PHRASE_WINDOW).joinToString(" ", " ", " ").let { last ->
                STOCK_MEME_PHRASES.keys.sortedByDescending { it.length }.firstOrNull { last.contains(" $it ") } }
        val phrase = trigger?.let { STOCK_MEME_PHRASES[it] }
        val mood = tone?.tone?.takeIf { tone.isConfident }
        val angles = withMemeMood(MynaMemeAngles.derive(tokens, mood, tasteKinds), tokens, tone, mood)
        if (phrase != null) {
            val a = MynaMemeAngles.Angle(phrase, MynaMemeAngles.Source.TOPIC, mood)
            return Candidate("p:$phrase", a, angles.filter { it.words != phrase }, listOfNotNull(phrase, mood?.name) + angles.map { it.words },
                tone?.confidence ?: 0f, stockPhrase = true, phraseWords = trigger!!.split(' ').size)
        }
        if (tone != null && tone.fromModel) {
            if (tone.meme < MynaMood.OFFER_THRESHOLD) return null
            val modelAngles = withMemeMood(MynaMemeAngles.derive(tokens, tone.tone, tasteKinds, classTable = true), tokens, tone, tone.tone)
            if (modelAngles.isEmpty()) return null
            return Candidate("t:${tone.tone.name}", modelAngles.first(), modelAngles.drop(1),
                listOfNotNull(mood?.name) + modelAngles.map { it.words }, tone.meme, stockPhrase = false, model = true)
        }
        if (mood == null || angles.isEmpty()) return null
        return Candidate("t:${mood.name}", angles.first(), angles.drop(1), listOf(mood.name) + angles.map { it.words },
            tone.confidence, stockPhrase = false)
    }

    /**
     * Myna 2.6.1: the offer searches what the Meme Finder ranks first: the best meme mood's first phrase
     * ([helium314.keyboard.keyboard.emoji.MynaMemeMoods.bestPhrase]: the model's probabilities through the table's links,
     * refined by its lexicon), in the place of the mood's class phrase ("sahi banda" offers "respect bro", not a heart).
     * A topic search ("late again") stays first, and then the best feeling is searched, not a second topic. Whether a
     * meme is offered at all is decided as before. Pure.
     */
    fun withMemeMood(angles: List<MynaMemeAngles.Angle>, tokens: List<String>, tone: MynaTone.Result?, mood: MynaTone.Tone?): List<MynaMemeAngles.Angle> {
        if (tone?.sensitive == true) return angles
        val best = helium314.keyboard.keyboard.emoji.MynaMemeMoods.bestPhrase(tokens,
            helium314.keyboard.keyboard.emoji.MynaMemeMoods.classProbs(tone),
            moodOnly = angles.any { it.source == MynaMemeAngles.Source.TOPIC }) ?: return angles
        // a neutral reading names no feeling: only a word of the table's lexicon replaces the class table's phrase
        if ((tone == null || tone.tone == MynaTone.Tone.NEUTRAL) &&
            helium314.keyboard.keyboard.emoji.MynaMemeMoods.lexicon(best.first, tokens) < helium314.keyboard.keyboard.emoji.MynaMemeMoods.STRONG) return angles
        val a = MynaMemeAngles.Angle(best.second, MynaMemeAngles.Source.MOOD, mood?.takeIf { it != MynaTone.Tone.NEUTRAL }, best.first.id)
        val topics = angles.takeWhile { it.source == MynaMemeAngles.Source.TOPIC }
        val rest = angles.drop(topics.size).filter { it.source != MynaMemeAngles.Source.MOOD || it.words != a.words }
        val moodAt = rest.indexOfFirst { it.source == MynaMemeAngles.Source.MOOD }
        val without = if (moodAt >= 0) rest.filterIndexed { i, _ -> i != moodAt } else rest
        return (topics + a + without + listOfNotNull(rest.getOrNull(moodAt)).filter { it.words != a.words }).distinctBy { it.words }
    }

    // ---------------------------------------------------------------- the strip's history (timing and back-off)

    private val history = MynaStripTiming.History()
    @Volatile private var historyFile: File? = null

    /** The keyboard service starts: the back-off counters are read (counters only, never a word). */
    @JvmStatic
    fun init(c: Context) {
        if (historyFile != null) return // once per process
        val f = File(File(c.applicationContext.filesDir, "myna"), "strip_offers_2.txt") // 2.7: the old counters could hold every offer back for good
        File(File(c.applicationContext.filesDir, "myna"), "strip_offers.txt").delete()
        historyFile = f
        MynaGif.worker.execute {
            runCatching { if (f.isFile) synchronized(history) { history.read(f.readLines()) } }
            runCatching { MynaMemeFinder.library(c).all() } // the library's index into memory, off the typing path
        }
    }

    private fun saveHistory() {
        val f = historyFile ?: return
        val lines = synchronized(history) { history.toLines() }
        MynaGif.worker.execute { runCatching { f.parentFile?.mkdirs(); f.writeText(lines.joinToString("\n")) } }
    }

    /** Decides the strip's layout for [m] (one call per suggestion update, any thread); records nothing. */
    fun decide(m: MynaStripTiming.Moment): MynaStripTiming.Decision = synchronized(history) { MynaStripTiming.decide(m, history) }

    /**
     * Records what the strip really shows for [m]: [shown] is the decision with only what was inserted (REVIEW-5 M5:
     * recording the decision itself counted offers that were dropped before they showed as ignored).
     */
    fun commit(m: MynaStripTiming.Moment, shown: MynaStripTiming.Decision) {
        synchronized(history) { history.commit(m, shown) }
        if (++decisions % 20 == 0) saveHistory() // the back-off counters, now and then (counters only)
    }
    private var decisions = 0

    /** The offer [o] was used (a meme of it was sent): it is shown no more. True when it was the one shown. */
    fun spend(o: Offer): Boolean { if (offer !== o) return false; offer = null; return true }

    /** A lift counts as a tap on the cell: the finger never slipped past the slop and lifted inside it. Pure. */
    fun tapCounts(slipped: Boolean, x: Float, y: Float, w: Float, h: Float): Boolean = !slipped && x in 0f..w && y in 0f..h

    /** The box now is the one the tap or hold began in (the same EditorInfo; null: unknown, refused). Pure. */
    fun sameField(began: android.view.inputmethod.EditorInfo?, now: android.view.inputmethod.EditorInfo?): Boolean =
        began != null && now === began

    /** The "Sent" / "Sent · Undo" pill is still due (its few seconds are not over). */
    fun sentLive(now: Long = SystemClock.uptimeMillis()): Boolean = sent?.let { now < it.until } ?: false

    // a meme being sent (download, then insert): taps meanwhile are dropped (REVIEW-5 M3: a double tap sent twice)
    @Volatile private var sendingId: String? = null

    /** A send of [id] may start (false: one is in flight). */
    @Synchronized fun beginSend(id: String): Boolean { if (sendingId != null) return false; sendingId = id; return true }

    /** The send of [id] is over (sent, copied or failed). */
    @Synchronized fun endSend(id: String) { if (sendingId == id) sendingId = null }

    /** An emoji or meme shown in the strip was picked. */
    @JvmStatic
    fun picked(kind: MynaStripTiming.Kind) {
        synchronized(history) { history.picked(kind, SystemClock.uptimeMillis()) }
        saveHistory()
    }

    /** Delete or Undo right after a pick: it counts against ([MynaStripTiming.PICK_UNDO_MS]). */
    @JvmStatic
    fun onDeleteKey() { synchronized(history) { history.pickUndone(SystemClock.uptimeMillis()) } }

    // ---------------------------------------------------------------- the offer shown now

    /** The meme offered in the strip now: the [candidate], the memes on the phone that fit it ([local]). */
    class Offer(val candidate: Candidate, val local: List<MynaMemeLibrary.Entry>, val sentence: Long) {
        /** LIVE results for the candidate's angle (null: none asked, or not yet). */
        @Volatile var live: List<MynaGifItem>? = null
        /** The meme the cell shows: the first local one, else the first LIVE result; null: the GIF chip. */
        val shown: MynaGifItem? get() = local.firstOrNull()?.item ?: live?.firstOrNull()
        /** The tray: the shown meme and up to four more. */
        fun trayItems(): List<MynaGifItem> = (local.map { it.item } + (live ?: emptyList())).distinctBy { it.id }.take(5)
    }

    @Volatile var offer: Offer? = null
        private set

    /** The strip re-lays out (the cell changed: a LIVE result came, Sent, Undo gone). Set by [SuggestionStripView]. */
    @Volatile var onChanged: (() -> Unit)? = null

    /** After a meme was sent from the strip: "Sent · Undo" (with [undo]) or "Sent", until [until] (uptime ms). */
    class Sent(val item: MynaGifItem, val undo: (() -> Boolean)?, val until: Long)
    @Volatile var sent: Sent? = null

    /** Sets (or clears) the offer for this suggestion update; a new LIVE fetch is planned when allowed. */
    fun setOffer(c: Context?, candidate: Candidate?, sentence: Long) {
        val old = offer
        if (candidate == null) { offer = null; return }
        if (old != null && old.candidate.key == candidate.key && old.sentence == sentence) return // the same offer stays put
        val lib = c?.let { MynaMemeFinder.library(it) }
        // only memes whose preview is kept: a LOCAL offer never asks the internet, so one without a stored preview
        // showed an empty grey tile (QA-device-4); without any, the offer goes LIVE or stays the chip
        val local = lib?.let { l -> runCatching { l.match(candidate.tags, 5) }.getOrNull() }.orEmpty()
            .filter { !MynaMemeFinder.taste().isHidden(it.item.id) && lib?.hasPreview(it.item.previewUrl) == true }
        val o = Offer(candidate, local, sentence)
        // Myna 2.7.1: asked for the same words before: the same memes, no new request (in memory only, KLIPY's terms)
        if (c != null && MynaMemeFinder.live(c) && MynaGif.enabled(c)) o.live = synchronized(answers) { answers[candidate.angle.words] }
        offer = o
        if (local.isEmpty() && o.live == null && c != null) planLive(c, o)
    }

    // ---------------------------------------------------------------- LIVE

    @Volatile private var liveGeneration = 0 // written on the suggestion thread, read on main and the worker (REVIEW-5 minor 10)
    /**
     * The sentence and search words of the last requests. 2.7.1: a sentence may ask twice, for different words: the quick
     * rules guess first and the mood model's better answer comes a moment later ("bhaii tu sahi h yaar" got no meme,
     * its one request was spent on the guess).
     */
    private val liveAsked = ArrayDeque<Pair<Long, String>>()
    private const val LIVE_PER_SENTENCE = 2
    private fun mayAskLive(sentence: Long, words: String): Boolean = synchronized(liveAsked) {
        (sentence to words) !in liveAsked && liveAsked.count { it.first == sentence } < LIVE_PER_SENTENCE
    }
    /** The last answers by search words: chats repeat themselves, and all users share one hourly budget. */
    private val answers = object : LinkedHashMap<String, List<MynaGifItem>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MynaGifItem>>?) = size > 40
    }

    /**
     * LIVE: one request for the offer's angle, after [MynaStripTiming.LIVE_PAUSE_MS] with nothing typed, at most twice a
     * sentence. Only the angle's table words are sent. Typing on (a newer suggestion update) cancels it.
     */
    private fun planLive(c: Context, o: Offer) {
        val app = c.applicationContext
        if (!MynaMemeFinder.live(app)) return
        if (!MynaGif.mayRequest(app, MynaGifGate.Cause.LIVE_SUGGESTION)) return
        val words = o.candidate.angle.words
        if (!mayAskLive(o.sentence, words)) return
        val gen = ++liveGeneration
        MynaGif.main.postDelayed({
            if (gen != liveGeneration || offer !== o) return@postDelayed // typed on: cancelled
            if (!mayAskLive(o.sentence, words)) return@postDelayed
            synchronized(liveAsked) {
                liveAsked.addLast(o.sentence to words)
                while (liveAsked.size > 16) liveAsked.removeFirst()
            }
            if (MynaGifBusy.coolingDown()) return@postDelayed // the service said busy: leave the shared budget to taps
            MynaGif.worker.execute {
                val (provider, key) = MynaGif.services().first()
                val url = provider.searchUrl(key, words, 8, 0, MynaGif.rating(app))
                val items = runCatching {
                    provider.parse(String(MynaGifClient.get(app, url, MynaGifGate.Cause.LIVE_SUGGESTION, 2 * 1024 * 1024)))
                }.onFailure { MynaGifBusy.note(it); Log.i(TAG, "live meme request failed: ${it.javaClass.simpleName}") }.getOrNull()?.items
                if (items.isNullOrEmpty()) return@execute
                // 2.7.1: the picture first, then the tile (an empty grey one showed while it loaded, for good if it failed);
                // the first of the best few whose picture comes
                val ready = items.take(3).firstOrNull {
                    helium314.keyboard.keyboard.emoji.MynaMemePreview.bytes(app, it, MynaGifGate.Cause.LIVE_SUGGESTION) != null
                } ?: return@execute
                val shown = items.dropWhile { it !== ready }
                synchronized(answers) { answers[words] = shown }
                MynaGif.main.post {
                    // 2.7.1: once sent, a request is never dropped (it was paid from the shared budget): people pause in the
                    // middle of a sentence and type on, and the offer at its end is a new one for the same words
                    val now = offer?.takeIf { it.candidate.angle.words == words } ?: return@post
                    now.live = shown // in the service's order: KLIPY's rules forbid re-ordering its results (2.6.1)
                    onChanged?.invoke()
                }
            }
        }, MynaStripTiming.LIVE_PAUSE_MS)
    }

    /** Typing went on (a new suggestion update): a LIVE request still waiting for its pause is cancelled. */
    @JvmStatic
    fun onTyping() { liveGeneration++ }

    /** A new text field. */
    @JvmStatic
    fun newField() {
        synchronized(history) { history.newField() }
        sendingId = null
        offer = null
        sent = null
        liveGeneration++
        synchronized(liveAsked) { liveAsked.clear() }
    }

    /**
     * The box is empty again in the same field (a chat app cleared it after Send): the per-message memory goes as for a
     * new field (sentence ids restart at 0), the back-off stays, and a "Sent" pill still showing stays.
     */
    @JvmStatic
    fun newMessage() {
        synchronized(history) { history.newField() }
        offer = null
        synchronized(liveAsked) { liveAsked.clear() }
    }

    /** The keyboard service goes: the static references to its view, IME and input connection go too. */
    fun release() {
        onChanged = null
        sent = null
        offer = null
        sendingId = null
    }

    /** "Clear learned data": the back-off counters go too. */
    fun clearLearned(c: Context) {
        synchronized(history) { history.clear() }
        synchronized(answers) { answers.clear() }
        offer = null
        File(File(c.applicationContext.filesDir, "myna"), "strip_offers_2.txt").delete()
    }
}
