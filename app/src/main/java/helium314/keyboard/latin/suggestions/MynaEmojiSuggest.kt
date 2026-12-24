// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import helium314.keyboard.keyboard.emoji.MynaEmojiTones
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.keyboard.emoji.MynaGif
import helium314.keyboard.keyboard.emoji.MynaMemeAngles
import helium314.keyboard.keyboard.emoji.MynaMemeFinder
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.utils.Log
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Myna: emoji in the suggestion strip, and the keyword table for the emoji panel's search.
 *
 * - **Where**: one emoji, in the strip's right-most slot; the word slots keep their words (the emoji takes the place
 *   of the third word, which moves to "more suggestions"). [addToSuggestions] is the one call in
 *   `Suggest.getSuggestedWordsForNonBatchInput`.
 * - **When**: for the word being typed and, after a space, for the last words ("happy birthday " offers 🎂, "lol " 😂),
 *   phrases first ([MynaEmojiRanking]). Only in normal text fields with suggestions and "Emoji suggestions"
 *   ([Settings.PREF_SUGGEST_EMOJIS]) on: never in password, email, URL, number, phone or date fields.
 * - **Picking** it adds the emoji after the word ("pizza 🍕 "), it never replaces the word and is not learned as a
 *   word (`LatinIME.pickSuggestionManually` sends it here, see [isMynaEmoji]).
 * - **Learning**, on the phone only: the emoji picked from the strip, and from the panel right after typing a word,
 *   are counted per word and overall ([MynaEmojiLearner]) in `files/myna/emoji_picks.txt` (bounded; not backed up,
 *   as `files/myna` is not in the backup rules; never in analytics). Nothing is counted in incognito or password
 *   fields or with "Personalized suggestions" off, and turning that off clears the file.
 * - **Data**: `assets/myna/emoji_keywords.txt` and `assets/myna/emoji_chat.txt` ([MynaEmojiIndex]), loaded once
 *   in the background; nothing is downloaded.
 * - **Mood** ([MynaTone], "Match the mood of the message", [Settings.PREF_MYNA_EMOJI_MOOD]): the sentence being typed
 *   (from the text before the cursor the input connection already caches, read in memory only, never stored or
 *   logged) is classified per suggestion update (cached per sentence). A confident tone puts its emoji (🙄 for
 *   "oh great, another monday meeting") in the same slot at the end of a sentence-like stretch ([MynaTone.toneWins]);
 *   the emoji the panel shows "For this message" come from it too ([messageEmojis]). Picks are counted per tone
 *   (tone name and emoji only, [MynaEmojiLearner.recordTone]) under the same rules as the other picks.
 * - **When** (2.6.0, the owner's decision and `research/emoji-gif-timing.md`): [MynaStripTiming] decides per moment:
 *   (2.7) a keyword emoji as soon as its word is complete, before the space; a mood emoji only at a pause (`, . ! ?`, a
 *   marker, or no key for [PAUSE_MS]); thinned out a little while ignored, never silenced. The same decision places the strip's meme ([MynaMemeStrip]) in the left slot.
 * - **Mood model** ([MynaMood], "Smarter mood reading", [Settings.PREF_MYNA_MOOD_MODEL]): when it is on and its answer
 *   for the sentence is ready, the tone comes from the on-device model instead of the rules (rules meanwhile and as the
 *   fallback); the answer arrives on its own thread and the strip is updated once more ([setRefresher]). A sentence on a
 *   sensitive topic then gets no mood emoji, no meme and no GIF chip.
 */
object MynaEmojiSuggest {
    private const val TAG = "MynaEmojiSuggest"
    const val DICTIONARY_TYPE = "myna_emoji"
    @JvmField val DICTIONARY: Dictionary = Dictionary.PhonyDictionary(DICTIONARY_TYPE)

    /** A panel pick counts for the words typed before it only this long after they were typed. */
    private const val PANEL_CONTEXT_MS = 2 * 60 * 1000L

    @Volatile private var index: MynaEmojiIndex? = null
    private val indexLoading = AtomicBoolean(false)
    private val waiting = ArrayList<(MynaEmojiIndex) -> Unit>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private val learner = MynaEmojiLearner()
    @Volatile private var learnerLoaded = false
    private var picksFile: File? = null
    private var saveQueued = false
    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "MynaEmoji").apply { isDaemon = true } }

    /** The emoji the strip shows now and the trigger it came from. */
    @Volatile private var offered: MynaEmojiRanking.Choice? = null
    /**
     * The words at the cursor at the last suggestion update, for a pick from the panel: only where learning is
     * allowed, and only within the same input field ([onStartInput] forgets them).
     */
    private val lastTriggers = MynaEmojiTriggerMemory(PANEL_CONTEXT_MS)
    /** The trigger whose emoji was just picked: not offered again until a new word is typed. */
    @Volatile private var justPicked: String? = null

    /** The text before the cursor (the input connection's cache), set per input field by LatinIME. */
    fun interface TextBeforeCursor { fun get(maxChars: Int): CharSequence? }
    @Volatile private var textSource: TextBeforeCursor? = null
    @Volatile private var toneLexicon: MynaTone.Lexicon? = null
    /** The last sentence classified and its tone: classifying again is skipped while the sentence is the same. */
    private var lastSentence: String? = null
    private var lastTone: MynaTone.Result? = null
    /** The tone emoji in the strip now (null: the emoji there, if any, is a keyword's). */
    @Volatile private var offeredTone: MynaTone.Tone? = null
    /** Which kind of offer the emoji in the strip is (for the back-off, MynaStripTiming). */
    @Volatile private var offeredKind: MynaStripTiming.Kind? = null
    /** The cursor's position in the field (RichInputConnection's expected selection start), for the moment's ids. */
    @Volatile private var cursorSource: (() -> Int)? = null
    /** The tone of the sentence at the cursor at the last update (not NEUTRAL), when, and whether it may be learned. */
    private class RecentTone(val tone: MynaTone.Tone, val at: Long, val learnable: Boolean)
    @Volatile private var recentTone: RecentTone? = null
    /** Asks LatinIME for one more suggestion update (the mood model's answer arrived); set per input field. */
    @Volatile private var refresher: Runnable? = null
    /** The model mood's GIF chip label for the sentence at the cursor ([MynaGifSuggest.toneSource]). */
    @Volatile private var modelGifLabel: String? = null

    /** Starts loading the keyword table (and the picks) in the background, if not yet done. */
    @JvmStatic
    fun preload(context: Context?) {
        if (index != null || context == null) return
        if (!indexLoading.compareAndSet(false, true)) return
        val app = context.applicationContext ?: context
        MynaMood.init(app)
        MynaMood.onAnswer = { sentence -> main.post { onMoodAnswer(sentence) } }
        MynaGifSuggest.toneSource = { modelGifLabel }
        io.execute {
            val loaded = runCatching {
                app.assets.open("myna/emoji_keywords.txt").bufferedReader().useLines { keywords ->
                    app.assets.open("myna/emoji_chat.txt").bufferedReader().useLines { chat ->
                        MynaEmojiIndex.parse(keywords, chat)
                    }
                }
            }.onFailure { Log.w(TAG, "could not load the emoji keywords", it) }.getOrNull()
            if (loaded == null) { // the waiting callbacks (panel, keyboard) are dropped; the next call tries again
                synchronized(waiting) { waiting.clear() }
                indexLoading.set(false)
                return@execute
            }
            toneLexicon = runCatching {
                app.assets.open("myna/tone_lexicon.txt").bufferedReader().useLines { MynaTone.Lexicon.parse(it) }
            }.onFailure { Log.w(TAG, "could not load the tone lexicon") }.getOrNull()
            index = loaded
            loadPicks(app)
            val callbacks = synchronized(waiting) { ArrayList(waiting).also { waiting.clear() } }
            if (callbacks.isNotEmpty()) main.post { callbacks.forEach { it(loaded) } }
        }
    }

    /** The keyword table, or null while it loads (loading starts). */
    @JvmStatic
    fun indexOrNull(context: Context?): MynaEmojiIndex? = index ?: run { preload(context); null }

    /** Runs [callback] on the main thread with the keyword table, at once when it is loaded. */
    fun whenReady(context: Context, callback: (MynaEmojiIndex) -> Unit) {
        index?.let { callback(it); return }
        synchronized(waiting) { waiting.add(callback) }
        preload(context)
        index?.let { idx -> // loaded between the check and the queueing
            val callbacks = synchronized(waiting) { ArrayList(waiting).also { waiting.clear() } }
            callbacks.forEach { it(idx) }
        }
    }

    /** True for an emoji that this class put in the strip. */
    @JvmStatic
    fun isMynaEmoji(info: SuggestedWordInfo?): Boolean = info != null && info.sourceDict === DICTIONARY

    /**
     * Myna's one insertion in `Suggest`: puts one emoji for the words at the cursor into [suggestions] so that it
     * shows in the strip's right-most slot, when a confident match exists and the field allows it. [phraseIndex]: where
     * Suggest put a phrase (-1: none); the phrase keeps its slot ([MynaStripOrder]). [autoCorrection]: the word a space
     * would commit instead of [typedWord] when [willAutoCorrect]; the emoji is for that word, as picking the emoji
     * commits it ("I love piza" offers the pizza emoji and gives "pizza 🍕").
     */
    @JvmStatic
    @JvmOverloads
    fun addToSuggestions(suggestions: MutableList<SuggestedWordInfo>, typedWord: String, ngramContext: NgramContext,
                         inputStyle: InputStyle, willAutoCorrect: Boolean, phraseIndex: Int = -1,
                         autoCorrection: String? = null) {
        try {
            offered = null
            offeredTone = null
            offeredKind = null
            recentTone = null
            MynaGifSuggest.clear() // the GIF chip follows these words too (MynaGifSuggest)
            val sv = Settings.getValues() ?: return
            if (!allowedIn(sv)) return
            if (!sv.mUsePersonalizedDicts && !learner.isEmpty()) clearPicksNow()
            val idx = indexOrNull(Settings.getCurrentContext()) ?: return
            val previous = listOf(ngramContext.getNthPrevWord(1), ngramContext.getNthPrevWord(2), ngramContext.getNthPrevWord(3))
            // Myna: the word that will be committed (the pending autocorrection, else what was typed)
            val word = if (willAutoCorrect && typedWord.isNotEmpty() && !autoCorrection.isNullOrEmpty()) autoCorrection else typedWord
            val triggers = MynaEmojiRanking.triggers(word, previous)
            // never kept from an incognito / no-learning field or with personalisation off (they could be counted later)
            val learnable = !sv.mIncognitoModeEnabled && sv.mUsePersonalizedDicts
            val now = SystemClock.uptimeMillis()
            lastTriggers.remember(triggers, learnable, now)
            if (typedWord.isNotEmpty()) justPicked = null
            // Myna 2.7: what is in the box up to the cursor, the word being typed included; the typing paused on it when no
            // key came for PAUSE_MS (planPause updates the strip once more then)
            val before = textSource?.get(TONE_CHARS) ?: ""
            val here = before.toString() + typedWord
            val paused = here.isNotBlank() && here == pausedText
            if (!paused) planPause(here)
            // the mood is read from finished words; at a pause the last one counts as finished (few chat messages end in a
            // space or a full stop: they are just sent)
            val moodText = if (paused && typedWord.isNotEmpty()) before.toString() + word + " " else before
            lastMoodText = moodText.toString()
            val tone = if (sv.mMynaEmojiMood) toneOf(moodText, sv) else null
            modelGifLabel = tone?.takeIf { it.fromModel && !it.sensitive }?.let { MynaMood.gifLabel(it.tone) }
            // only a keyword for the chip; nothing is sent. The stricter gate (on, a key, the field allows GIFs) here too;
            // none on a sensitive topic (MynaMood)
            MynaGifSuggest.onTriggers(triggers, allowed = tone?.sensitive != true &&
                Settings.getCurrentContext()?.let { MynaGif.mayOfferChip(it, "x") } == true)
            if (tone != null && tone.isConfident && !tone.sensitive) recentTone = RecentTone(tone.tone, now, learnable)
            val keyword = if (triggers.isEmpty()) null
                else MynaEmojiRanking.choose(triggers, idx, if (learnerUsable(sv)) learner else null)
            // Myna (2.6.0): the moment, and the one decision for the emoji (right slot) and the meme (left slot)
            val cursor = cursorSource?.invoke() ?: -1
            val windowStart = if (cursor >= 0) maxOf(cursor - typedWord.length - before.length, 0) else -1
            // the word being typed counts as completed ("lol" gets its emoji before the space); only its own keyword emoji
            // may show until the typing pauses (MynaStripTiming.Moment.typing)
            val state = (if (typedWord.isEmpty()) MynaStripMoment.read(before, windowStart, "")
                else MynaStripMoment.read(before.toString() + word + " ", windowStart, "").copy(typing = true))
                .let { if (paused && it.lastWord != null) it.copy(typing = false, clauseEnd = true) else it }
            // Myna: an emptied box (a chat app clears it after Send, same field) starts a new message: sentence ids are
            // offsets in the box, so without this the next message's first sentence kept the last one's meme/emoji
            // memory and never got an offer again (QA-device-4)
            if (cursor <= typedWord.length && MynaStripMoment.startsMessage(before, typedWord)) MynaMemeStrip.newMessage()
            if (state.typing) MynaMemeStrip.onTyping()
            val moodEmoji = tone?.takeIf { it.isConfident && !it.sensitive }?.let { t ->
                MynaTone.stripEmoji(t.tone, if (learnerUsable(sv)) learner.picksForTone(t.tone) else emptyList(), ::drawable)
            }
            val keywordScore = keyword?.let { k -> idx.candidates(k.trigger).firstOrNull { it.emoji == k.emoji }?.score ?: 100 } ?: 0
            // a keyword emoji is for the word just completed (the trigger ends with it), never for one further back
            val keywordHere = keyword?.takeIf { k -> state.lastWord != null && k.trigger.substringAfterLast(' ') == MynaEmojiIndex.normalize(state.lastWord) }
            val memeAllowed = Settings.getCurrentContext()?.let { MynaGif.mayOfferChip(it, "x") } == true
            // the candidate only at a pause: while typing the decision is WORDS anyway (REVIEW-5 minor 5, typing path)
            val meme = if (memeAllowed && !state.typing) MynaMemeStrip.candidate(triggers, tone, MynaMemeAngles.tokens(MynaTone.sentenceWindow(moodText, TONE_CHARS)),
                MynaMemeFinder.taste().topKinds(tone?.tone?.name)) else null
            val moment = MynaStripTiming.Moment(typing = state.typing, lastWord = state.lastWord, clauseEnd = state.clauseEnd,
                sentenceWords = state.sentenceWords, wordsTyped = state.wordsTyped, sentence = state.sentence,
                keywordEmoji = keywordHere?.emoji, keywordScore = keywordScore, keywordShortOk = keywordScore >= 90,
                moodEmoji = moodEmoji, moodConfidence = tone?.confidence ?: 0f,
                memeKey = meme?.key, memeConfidence = meme?.confidence ?: 0f, stockPhrase = meme?.stockPhrase == true,
                stockPhraseWords = meme?.phraseWords ?: 0,
                previousSentence = state.previousSentence, memeModel = meme?.model == true, keywordPhrase = keywordHere?.trigger?.contains(' ') == true)
            val decision = MynaMemeStrip.decide(moment)
            val omitTypedWord = SuggestionStripLayoutHelper.shouldOmitTypedWord(inputStyle,
                sv.mGestureFloatingPreviewTextEnabled, true)
            // the meme first (left slot), then the emoji (right slot): see MynaMemeStrip.leftSlotIndex
            var memeShown = false
            // 2.7.1: a learned phrase in the left slot makes way for a meme at the pause ("congratulations bhai")
            var phraseAt = phraseIndex
            if (decision.memeKey != null && phraseAt in suggestions.indices) { suggestions.removeAt(phraseAt); phraseAt = -1 }
            val left = MynaMemeStrip.leftSlotIndex(willAutoCorrect, omitTypedWord).coerceAtMost(suggestions.size)
            val slotFree = MynaStripOrder.emojiFits(left, phraseAt) && suggestions.size >= left
            if (decision.memeKey != null && meme != null && meme.key == decision.memeKey && slotFree) {
                MynaMemeStrip.setOffer(Settings.getCurrentContext(), meme, state.sentence)
                suggestions.add(left, MynaMemeStrip.phonyInfo(meme.angle.words))
                memeShown = true
            } else {
                MynaMemeStrip.setOffer(null, null, 0)
                // "Sent · Undo" stays in its cell for its few seconds although the offer is spent (REVIEW-5 M4)
                if (!state.typing && slotFree && MynaMemeStrip.sentLive()) suggestions.add(left, MynaMemeStrip.phonyInfo("Sent"))
            }
            // the history records what was really inserted (REVIEW-5 M5: an offer dropped here counted as ignored)
            val emojiShown = insertEmoji(decision, tone, keywordHere, typedWord, suggestions, willAutoCorrect, omitTypedWord, phraseAt)
            MynaMemeStrip.commit(moment, MynaStripTiming.Decision(MynaStripTiming.layoutOf(emojiShown, memeShown),
                if (emojiShown) decision.emoji else null, if (emojiShown) decision.emojiKind else null,
                if (memeShown) decision.memeKey else null, decision.suppressed))
        } catch (e: Exception) {
            Log.w(TAG, "emoji suggestion skipped: ${e.javaClass.simpleName}") // never the words themselves
        }
    }

    /** The emoji of [decision] into the strip's right slot; true when it went in. */
    private fun insertEmoji(decision: MynaStripTiming.Decision, tone: MynaTone.Result?, keywordHere: MynaEmojiRanking.Choice?,
                            typedWord: String, suggestions: MutableList<SuggestedWordInfo>, willAutoCorrect: Boolean,
                            omitTypedWord: Boolean, phraseIndex: Int): Boolean {
        val shownEmoji = decision.emoji ?: return false
        val c = if (decision.emojiKind == MynaStripTiming.Kind.MOOD_EMOJI && tone != null)
            MynaEmojiRanking.Choice(shownEmoji, TONE_TRIGGER + tone.tone.name)
            else keywordHere?.takeIf { it.emoji == shownEmoji } ?: MynaEmojiRanking.Choice(shownEmoji, lingerTrigger ?: return false)
        if (decision.emojiKind == MynaStripTiming.Kind.KEYWORD_EMOJI) lingerTrigger = c.trigger
        val choiceTone = if (decision.emojiKind == MynaStripTiming.Kind.MOOD_EMOJI) tone?.tone else null
        if (typedWord.isEmpty() && c.trigger == justPicked) return false
        val emoji = MynaEmojiTones.shown(c.emoji)
        if (!drawable(c.emoji)) return false
        if (suggestions.any { it.word == emoji }) return false
        val info = SuggestedWordInfo(emoji, "", 0, SuggestedWordInfo.KIND_COMPLETION, DICTIONARY,
            SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
        val at = rightSlotIndex(willAutoCorrect, omitTypedWord).coerceAtMost(suggestions.size)
        if (!MynaStripOrder.emojiFits(at, phraseIndex)) return false // the phrase has the last slot
        suggestions.add(at, info)
        offered = MynaEmojiRanking.Choice(emoji, c.trigger)
        offeredTone = choiceTone
        offeredKind = decision.emojiKind
        return true
    }

    /** The word the last keyword emoji was for: it may be offered again at a pause (MynaStripTiming.History.lingering). */
    @Volatile private var lingerTrigger: String? = null

    /** The trigger name of a tone emoji in [offered] and [justPicked] (never a word: words have no "@"). */
    private const val TONE_TRIGGER = "@"

    /** The phone's emoji font can draw [emoji] (as shown with the remembered skin tone). */
    private fun drawable(emoji: String): Boolean =
        !SupportedEmojis.isUnsupported(emoji) && !SupportedEmojis.isUnsupported(MynaEmojiTones.shown(emoji))

    /**
     * The tone of the last sentence of [before]: the committed text from the input connection's cache (never a blocking
     * read of the app's text), plus the word being typed once the typing pauses. The sentence changes only when a word
     * is committed or at a pause, so it is classified once per word, not on every key.
     */
    private fun toneOf(before: CharSequence, sv: SettingsValues): MynaTone.Result? {
        if (before.isBlank()) return null
        val lex = toneLexicon ?: return null
        val sentence = MynaTone.sentenceWindow(before, TONE_CHARS)
        val model = useModel(sv)
        synchronized(this) {
            // the same sentence: the same answer, unless the model's answer for it has arrived since
            if (sentence == lastSentence && (!model || lastTone?.fromModel == true || MynaMood.cached(sentence) == null)) return lastTone
        }
        val result = MynaMood.classify(sentence, lex, model)
        synchronized(this) {
            lastSentence = sentence
            lastTone = result
        }
        return result
    }
    private const val TONE_CHARS = 400

    /** The mood model may read this field: its switch on, and not a password, incognito or no-learning field. */
    private fun useModel(sv: SettingsValues): Boolean {
        val ia = sv.mInputAttributes ?: return false
        return sv.mMynaMoodModel && !sv.mIncognitoModeEnabled && !ia.mIsPasswordField && !ia.mNoLearning
    }

    /** The mood model's answer for [sentence] arrived (main thread): one more update if it is still the sentence typed. */
    private fun onMoodAnswer(sentence: String) {
        if (MynaTone.sentenceWindow(lastMoodText, TONE_CHARS) == sentence) refresher?.run()
    }

    // ---- Myna 2.7: the pause. Without it a mood or a meme showed only after typed punctuation, which chats rarely have

    /** No key for this long: the message may be finished, so its mood is read and an emoji or meme may be offered. */
    const val PAUSE_MS = 550L
    /** The text the typing paused on (in memory only, like the text itself); the strip shows its offers for exactly it. */
    @Volatile private var pausedText: String? = null
    /** The text the mood was last read for. */
    @Volatile private var lastMoodText: String = ""
    @Volatile private var pauseGeneration = 0

    /** One more suggestion update when [text] is still what is in the box after [PAUSE_MS]. */
    private fun planPause(text: String) {
        val gen = ++pauseGeneration
        pausedText = null
        if (text.isBlank() || refresher == null) return
        main.postDelayed({
            if (gen != pauseGeneration) return@postDelayed
            pausedText = text
            refresher?.run()
        }, PAUSE_MS)
    }

    private fun forgetPause() { pauseGeneration++; pausedText = null; lastMoodText = "" }

    /** Myna: LatinIME's "update the suggestions" (set with [onStartInput]); null when the service goes. */
    @JvmStatic
    fun setRefresher(r: Runnable?) { refresher = r }

    /**
     * The emoji for the panel's "For this message" row: the tone of the sentence typed just before opening it (not
     * NEUTRAL, within the last two minutes, in this field), 5 to 7 emoji, his favourite for the tone first. Empty when
     * there is none, mood matching is off, or the field gets no emoji suggestions.
     */
    @JvmStatic
    fun messageEmojis(): List<String> {
        val sv = Settings.getValues() ?: return emptyList()
        if (!allowedIn(sv) || !sv.mMynaEmojiMood) return emptyList()
        val recent = recentTone ?: return emptyList()
        if (SystemClock.uptimeMillis() - recent.at > PANEL_CONTEXT_MS) return emptyList()
        val learned = if (learnerUsable(sv)) learner.picksForTone(recent.tone) else emptyList()
        return MynaTone.panelEmojis(recent.tone, learned, ::drawable)
    }

    /** The index in the suggestion list that the strip (3 slots) shows in its right-most slot. */
    @JvmStatic
    fun rightSlotIndex(willAutoCorrect: Boolean, omitTypedWord: Boolean): Int {
        for (i in 0 until SuggestedWords.MAX_SUGGESTIONS) {
            if (SuggestionStripLayoutHelper.getPositionInSuggestionStrip(i, willAutoCorrect, omitTypedWord,
                    CENTER_SLOT, CENTER_SLOT - 1) == RIGHT_SLOT) return i
        }
        return 2
    }
    private const val CENTER_SLOT = 1
    private const val RIGHT_SLOT = 2

    /** The emoji from the strip was picked (LatinIME has typed it): count it for the trigger it was offered for. */
    @JvmStatic
    fun onStripEmojiPicked(info: SuggestedWordInfo) {
        offeredKind?.let { MynaMemeStrip.picked(it) } // Myna: the back-off recovers (MynaStripTiming)
        offeredKind = null
        val offer = offered
        val tone = offeredTone
        offered = null
        offeredTone = null
        if (tone != null && offer != null && offer.emoji == info.word) { // the tone's emoji: counted for the tone
            justPicked = offer.trigger
            recordTone(tone, info.word, recentTone?.learnable == true)
            record(listOf(null), info.word)
            return
        }
        val trigger = if (offer != null && offer.emoji == info.word) offer.trigger else lastTriggers.lastInField()
        justPicked = trigger
        record(listOfNotNull(trigger), info.word)
    }

    /**
     * An emoji was typed from the panel: count it overall, and for the word typed just before (and a known phrase
     * ending there), if that was within the last two minutes.
     */
    @JvmStatic
    fun onPanelEmojiPicked(emoji: String) {
        val triggers = lastTriggers.recent(SystemClock.uptimeMillis()) // same field, last two minutes
        val nearest = triggers.lastOrNull()
        val phrase = index?.let { idx -> triggers.firstOrNull { ' ' in it && idx.hasTrigger(it) } }
        justPicked = nearest
        record(listOfNotNull(phrase, nearest).distinct().ifEmpty { listOf(null) }, emoji)
        // Myna: and for the tone of the sentence typed just before (same field, last two minutes)
        recentTone?.let { if (SystemClock.uptimeMillis() - it.at <= PANEL_CONTEXT_MS) recordTone(it.tone, emoji, it.learnable) }
    }

    /**
     * A new input field (`LatinIME.onStartInput`): nothing remembered from the previous one carries over. [source]
     * gives the text before the cursor of this field (RichInputConnection's cache) for the tone of the sentence.
     */
    /** Memory is short (MynaMemory): the last sentence's tone goes (classified again at the next word). */
    @JvmStatic
    fun trimMemory() {
        synchronized(this) { lastSentence = null; lastTone = null }
        MynaMood.trim() // the mood model and its answers
    }

    /** The keyboard service ends: the text source (it holds the service) is dropped. */
    @JvmStatic
    fun release() {
        textSource = null
        refresher = null
        forgetPause()
        MynaMood.trim()
        MynaMemeStrip.release() // Myna: no strip view, IME or input connection kept by a static (REVIEW-5 minor 4)
        synchronized(this) { lastSentence = null; lastTone = null }
    }

    /** Myna: the cursor position source (set with [onStartInput] by LatinIME). */
    @JvmStatic
    fun setCursorSource(source: java.util.function.IntSupplier?) { cursorSource = source?.let { s -> { s.asInt } } }

    /**
     * Myna: the sentence at the cursor as table-lookup tokens and its tone, for the Meme Finder's angles (read now from
     * the input connection's cache, in memory only; never stored). Null when the box is empty or can't be read.
     */
    @JvmStatic
    /**
     * Myna 2.6.1: the sentence at the cursor as its word tokens and the whole mood reading (the model's probabilities
     * when its answer is ready, else the rules'), for the Meme Finder's mood ranking ([MynaMemeMoods]). Nothing is kept.
     */
    fun messageReading(): Pair<List<String>, MynaTone.Result?>? {
        val before = textSource?.get(TONE_CHARS)?.toString() ?: return null
        if (before.isBlank()) return null
        val sentence = MynaTone.sentenceWindow(before, TONE_CHARS)
        val sv = Settings.getValues()
        val reading = toneLexicon?.let { MynaMood.classify(sentence, it, sv != null && useModel(sv)) }
        return MynaMemeAngles.tokens(sentence) to reading
    }

    fun messageContext(): Pair<List<String>, MynaTone.Tone?>? {
        val before = textSource?.get(TONE_CHARS)?.toString() ?: return null
        if (before.isBlank()) return null
        val sentence = MynaTone.sentenceWindow(before, TONE_CHARS)
        val sv = Settings.getValues()
        val tone = toneLexicon?.let { MynaMood.classify(sentence, it, sv != null && useModel(sv)) }?.takeIf { it.isConfident }?.tone
        return MynaMemeAngles.tokens(sentence) to tone
    }

    @JvmStatic
    @JvmOverloads
    fun onStartInput(source: TextBeforeCursor? = null) {
        MynaMemeStrip.newField()
        forgetPause()
        offeredKind = null
        lastTriggers.newField()
        offered = null
        offeredTone = null
        MynaGifSuggest.clear()
        justPicked = null
        recentTone = null
        textSource = source
        synchronized(this) { lastSentence = null; lastTone = null }
    }

    private fun record(triggers: List<String?>, emoji: String) {
        val sv = Settings.getValues() ?: return
        if (sv.mIncognitoModeEnabled || sv.mInputAttributes.mIsPasswordField || !sv.mUsePersonalizedDicts) return
        if (!learnerLoaded) return // the file is not read yet: counting now would be overwritten
        val now = System.currentTimeMillis()
        triggers.forEachIndexed { i, t -> learner.record(t, emoji, now, countOverall = i == 0) } // overall once
        queueSave()
    }

    /** Counts [emoji] for [tone] (tone name and emoji only), under the same rules as [record]. */
    private fun recordTone(tone: MynaTone.Tone, emoji: String, learnable: Boolean) {
        val sv = Settings.getValues() ?: return
        if (!learnable || sv.mIncognitoModeEnabled || sv.mInputAttributes.mIsPasswordField || !sv.mUsePersonalizedDicts) return
        if (!learnerLoaded || !allowedIn(sv)) return
        learner.recordTone(tone, emoji, System.currentTimeMillis())
        queueSave()
    }

    private fun learnerUsable(sv: SettingsValues) = learnerLoaded && sv.mUsePersonalizedDicts

    /** Emoji suggestions are wanted here: the switch, suggestions on, and a normal text field. */
    private fun allowedIn(sv: SettingsValues): Boolean {
        if (!sv.mSuggestEmojis || !sv.mSuggestionsEnabled) return false
        val ia = sv.mInputAttributes ?: return false
        if (ia.mIsPasswordField || !ia.mShouldShowSuggestions) return false
        val type = ia.mInputType
        if ((type and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> false
            else -> true
        }
    }

    private fun loadPicks(context: Context) {
        val f = File(File(context.filesDir, "myna"), "emoji_picks.txt")
        synchronized(this) { picksFile = f }
        runCatching { if (f.isFile) learner.load(f.readLines()) }
            .onFailure { Log.w(TAG, "could not read the emoji picks") }
        learnerLoaded = true
    }

    private fun queueSave() {
        synchronized(this) {
            if (saveQueued) return
            saveQueued = true
        }
        io.schedule({
            synchronized(this) { saveQueued = false }
            savePicks()
        }, 3, TimeUnit.SECONDS)
    }

    private fun savePicks() {
        val f = synchronized(this) { picksFile } ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(learner.toLines().joinToString("\n", postfix = "\n"))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }.onFailure { Log.w(TAG, "could not save the emoji picks") }
    }

    /**
     * "Personalized suggestions" is off or learned data was cleared (MynaLearnedWords.clearLearning): what was learned
     * goes, in memory at once and on disk in the background (also when the picks were never loaded in this process).
     */
    @JvmStatic
    fun clearPicks(context: Context? = null) {
        lastTriggers.clear()
        recentTone = null
        clearPicksNow()
        val file = context?.let { File(File(it.filesDir, "myna"), "emoji_picks.txt") } ?: return
        io.execute { file.delete() } // after any save queued before (one thread, in order)
    }

    private fun clearPicksNow() {
        learner.clear()
        io.execute { synchronized(this) { picksFile }?.delete() }
    }
}
