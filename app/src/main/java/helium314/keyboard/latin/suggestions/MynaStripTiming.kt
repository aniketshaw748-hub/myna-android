// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import kotlin.math.max
import kotlin.math.min

/**
 * Myna: WHEN the suggestion strip shows an emoji and/or a meme, and in which of its four layouts (the owner's decision,
 * December 2026: "most of the time they should show words ... Gboard shows the emoji exactly where it's needed, when
 * it's needed, not randomly").
 *
 * - [Layout.WORDS]: nothing confident: three words exactly as before (most of the time);
 * - [Layout.EMOJI]: two words + the emoji at the right;
 * - [Layout.MEME]: the meme thumbnail at the left + two words;
 * - [Layout.BOTH]: meme left, ONE word in the middle (the best one: the autocorrection or the top prediction), emoji right.
 *
 * [decide] is a pure function of the moment ([Moment]) and what happened before ([History]); [History.commit] records
 * what was shown, [History.picked] / [History.pickUndone] what the user did with it. Every number is a named constant
 * below with its source: `design/gboard-parity/research/emoji-gif-timing.md` (section 5, "rules without a neural
 * model"; [JUDGE] there means the researcher's judgement, not a published number) or the owner's brief.
 */
object MynaStripTiming {
    // ---- thresholds (one place; source in each comment)

    /**
     * Mood emoji: only at a pause with at least this confidence. 2.7: 0.70 -> 0.60, measured on the 306 gold messages of
     * meme-intel: right mood 81% (0.70: 85%), shown on a neutral message 5 times (4), emotional messages reached 66% (62%).
     */
    const val MOOD_EMOJI_MIN_CONFIDENCE = 0.60f
    /** Keyword emoji: the keyword table's score needed (MynaEmojiIndex.CONFIDENT, 0..100). Existing table rule. */
    const val KEYWORD_MIN_SCORE = 60
    /** A keyword shorter than this triggers only when the table flags it. research 5.B ("length >= 4", [JUDGE]). */
    const val KEYWORD_MIN_LENGTH = 4
    /** Words from one shown emoji to the next. 2.7: 3 -> 2. */
    const val MIN_WORDS_BETWEEN_EMOJI = 2
    /** An emoji not picked is offered again at a pause this many words later at most. */
    const val LINGER_WORDS = 2
    /** Emoji shown per sentence. 2.7: 1 -> 3: a chat message without full stops is one "sentence" however long it is. */
    const val MAX_EMOJI_PER_SENTENCE = 3
    /** Mood emoji need a sentence this long. Owner's brief ("after 3+ words and a pause point"). */
    const val MOOD_MIN_SENTENCE_WORDS = 3

    /** Meme: mood confidence needed (else an exact stock phrase). research 5.D ("0.85 OR exact stock-phrase", [JUDGE]),
     *  kept by the owner ("keep memes rare"). */
    const val MEME_MIN_CONFIDENCE = 0.85f
    /** Meme, when the mood model read the sentence ([MynaMood]): its p(meme welcome) needed. meme-intel `ship/config.json`
     *  `offer_threshold` (the lowest with <= 10% false offers on DEV; TEST: offer F1 0.85, 18% false offers). */
    const val MODEL_MEME_MIN_CONFIDENCE = MynaMood.OFFER_THRESHOLD
    /** A meme needs this many words in the sentence, or a known reaction phrase. Owner's brief. */
    const val MEME_MIN_SENTENCE_WORDS = 3
    /** A shown meme typed past this many words without a pick is dismissed for the sentence. Owner's brief. */
    const val MEME_DISMISS_AFTER_WORDS = 2
    /** New meme offers per sentence. Owner's brief ("at most one new meme offer per sentence"). */
    const val MAX_MEME_PER_SENTENCE = 1
    // research 5.D says "no GIF chip in the last 5 sent messages": a keyboard can't count sent messages; the owner's
    // replacement is "not in two consecutive sentences" (see decide).

    /**
     * The back-off (2.7). Before, five emoji not tapped in a row silenced the next 20, every ignored probe doubled that
     * and raised the bar, and only a tap ever lowered it. Typing on is what everybody does with nearly every offer, so
     * after a day or two the bar stood above any score and no emoji or meme was offered again (the owner: "i never had
     * a single gif/emoji suggestion"). Now ignoring only thins the offers out, by a fixed small amount, and never
     * changes the bar: MynaStripTimingTest.neverGoesSilentHoweverLongItIsIgnored.
     */
    const val EMOJI_IGNORES_TO_SUPPRESS = 6
    const val MEME_IGNORES_TO_SUPPRESS = 4
    /** Offers skipped once that many were ignored in a row; then offers go on as before. */
    const val SUPPRESS_OPPORTUNITIES = 3
    /** No state read from disk may hold more than this. */
    const val SUPPRESS_MAX = SUPPRESS_OPPORTUNITIES
    /** A pick undone (deleted / Undo) within this counts as an ignore. research 5.E ("backspace within 2 s", [JUDGE]). */
    const val PICK_UNDO_MS = 2000L
    /** LIVE: the pause before the one request of a sentence is sent. Owner's brief ("~700 ms"). */
    const val LIVE_PAUSE_MS = 700L

    /** Words that never trigger anything. research 5.A.2 (no emoji after function words; the paper's truncation). */
    val FUNCTION_WORDS: Set<String> = setOf(
        "the", "a", "an", "to", "and", "of", "in", "on", "at", "for", "with", "but", "or", "so", "that", "this", "is",
        "are", "was", "were", "be", "been", "it", "its", "as", "by", "from", "if", "then", "than", "i", "you", "he", "she",
        "we", "they", "me", "my", "your", "our", "their", "his", "her", "them", "us", "do", "does", "did", "not", "no",
        "will", "would", "can", "could", "should", "has", "have", "had", "am", "just", "very", "too", "also", "into",
        "about", "up", "down", "out", "off", "over", "what", "which", "who", "when", "where", "how", "why",
        // Hinglish function words
        "ka", "ki", "ke", "ko", "se", "me", "mein", "hai", "hain", "tha", "thi", "the", "ho", "hu", "hun", "main", "tu",
        "tum", "aap", "ye", "yeh", "wo", "woh", "aur", "par", "pe", "bhi", "to", "toh", "na", "ne", "kya", "ki", "ek",
    )

    /** Markers that make a pause point even without punctuation. Owner's brief + research 5.B. */
    val MARKERS: Set<String> = setOf("lol", "lmao", "lmfao", "rofl", "haha", "hahaha", "hehe", "omg", "yaar", "thanks",
        "sorry", "congrats", "bro", "bhai", "yr", "re")

    enum class Layout { WORDS, EMOJI, MEME, BOTH }
    enum class Kind { KEYWORD_EMOJI, MOOD_EMOJI, MEME }

    /**
     * The moment the strip is updated for. [typing]: a word is being typed at the cursor: only an emoji for exactly that
     * word shows then ("lol", "pizza": chat messages are sent without a space after the last word). [lastWord] is that
     * word, and [clauseEnd] is also true when the typing paused (MynaEmojiSuggest.PAUSE_MS): few chat messages have
     * punctuation. [lastWord]: the word just completed (lower case), null at the start of
     * the field. [clauseEnd]: `, . ! ?` was typed after it, or it is a marker ([MARKERS]). [sentenceWords]: words in the
     * sentence so far. [wordsTyped]: words completed in this field so far (grows by one per word). [sentence]: an id of
     * the sentence at the cursor. The offers: [keywordEmoji] (with the table's [keywordScore] and [keywordShortOk] when
     * the table allows a short word), [moodEmoji] with [moodConfidence], and a meme for [memeKey] (mood or topic), with
     * [memeConfidence] or [stockPhrase] (an exact reaction phrase such as "happy birthday").
     */
    data class Moment(
        val typing: Boolean,
        val lastWord: String?,
        val clauseEnd: Boolean,
        val sentenceWords: Int,
        val wordsTyped: Int,
        val sentence: Long,
        val keywordEmoji: String? = null,
        val keywordScore: Int = 0,
        val keywordShortOk: Boolean = false,
        val moodEmoji: String? = null,
        val moodConfidence: Float = 0f,
        val memeKey: String? = null,
        val memeConfidence: Float = 0f,
        val stockPhrase: Boolean = false,
        /** The stock phrase's own word count (it may stand alone as the sentence, a pause point). */
        val stockPhraseWords: Int = 0,
        /** The id of the sentence before this one (-1: none): "not in two consecutive sentences". */
        val previousSentence: Long = sentence - 1,
        /** [memeConfidence] is the mood model's p(meme welcome): its own bar ([MODEL_MEME_MIN_CONFIDENCE]). */
        val memeModel: Boolean = false,
        /** [keywordEmoji] is for a phrase of two words or more ("happy birthday"): it says more than its last word did. */
        val keywordPhrase: Boolean = false,
    )

    /** [suppressed]: kinds whose every gate passed but the user's back-off held them (a skipped opportunity). */
    data class Decision(val layout: Layout, val emoji: String?, val emojiKind: Kind?, val memeKey: String?,
                        val suppressed: Set<Kind> = emptySet()) {
        companion object { val WORDS = Decision(Layout.WORDS, null, null, null) }
    }

    /** The layout for an emoji and a meme being shown. Pure. */
    fun layoutOf(emoji: Boolean, meme: Boolean) = when {
        emoji && meme -> Layout.BOTH
        emoji -> Layout.EMOJI
        meme -> Layout.MEME
        else -> Layout.WORDS
    }

    /** Is [word] a function word (nothing is offered after it)? */
    fun isFunctionWord(word: String?) = word == null || word.lowercase() in FUNCTION_WORDS

    /** Which of the four layouts the strip shows now, and with what. Pure: reads [h], changes nothing. */
    fun decide(m: Moment, h: History): Decision {
        if (m.lastWord == null) return Decision.WORDS
        val suppressed = HashSet<Kind>()
        val emoji = chooseEmoji(m, h, suppressed)
        val meme = if (!m.typing && memeAllowed(m, h, suppressed)) m.memeKey else null
        return Decision(layoutOf(emoji != null, meme != null), emoji?.first, emoji?.second, meme, suppressed)
    }

    private fun Backoff.allows(k: Kind, suppressed: MutableSet<Kind>): Boolean = mayOffer().also { if (!it) suppressed.add(k) }

    private fun chooseEmoji(m: Moment, h: History, suppressed: MutableSet<Kind>): Pair<String, Kind>? {
        h.stickyEmoji(m)?.let { return it } // the same moment updated again: the emoji shown stays (no flicker)
        val word = m.lastWord ?: return null
        // mood at a pause wins over a keyword (research 5.B "mood-at-pause wins"), however near the last keyword emoji was:
        // "bahut funny" had its emoji, "bahut funny hai" is what is sent. The last word may be any word: most Hinglish
        // messages end in "hai", "tha", "na", which used to rule every emoji out
        if (!m.typing && m.moodEmoji != null && m.clauseEnd && m.sentenceWords >= MOOD_MIN_SENTENCE_WORDS &&
            m.moodConfidence >= MOOD_EMOJI_MIN_CONFIDENCE && h.state(Kind.MOOD_EMOJI).allows(Kind.MOOD_EMOJI, suppressed)) return m.moodEmoji to Kind.MOOD_EMOJI
        if (!h.sameWordAsLastEmoji(m)) { // another keyword on the way ("car", "carrot") takes the place of the first
            if (h.emojiInSentence(m.sentence) >= MAX_EMOJI_PER_SENTENCE) return null
            if (h.lastEmojiAt >= 0 && m.wordsTyped - h.lastEmojiAt < MIN_WORDS_BETWEEN_EMOJI && !m.keywordPhrase)
                return h.lingering(m) // "bahut funny hai": the emoji of "funny" is still the one for the message
        }
        if (isFunctionWord(word)) return h.lingering(m)                                             // research 5.A.2
        if (m.keywordEmoji != null && m.keywordScore >= KEYWORD_MIN_SCORE &&
            (word.length >= KEYWORD_MIN_LENGTH || m.keywordShortOk) && h.state(Kind.KEYWORD_EMOJI).allows(Kind.KEYWORD_EMOJI, suppressed))
            return m.keywordEmoji to Kind.KEYWORD_EMOJI
        return null
    }

    private fun memeAllowed(m: Moment, h: History, suppressed: MutableSet<Kind>): Boolean {
        val key = m.memeKey ?: return false
        // the offer of this sentence stays put (no flicker) until its key changes or it was typed past
        h.memeOffer?.let { o ->
            if (o.sentence == m.sentence) {
                return o.key == key && !o.dismissed && m.wordsTyped - o.shownAt < MEME_DISMISS_AFTER_WORDS
            }
        }
        if ((m.previousSentence >= 0 && h.memeSentences.contains(m.previousSentence)) || h.memeSentences.contains(m.sentence)) return false // owner: not in two consecutive sentences, one per sentence
        val bar = if (m.memeModel) MODEL_MEME_MIN_CONFIDENCE else MEME_MIN_CONFIDENCE
        // a stock phrase skips the mood bar but not the pause point: it ends a clause or is the whole sentence (REVIEW-5 M6)
        val stockAtPause = m.stockPhrase && (m.clauseEnd || m.sentenceWords <= m.stockPhraseWords)
        val confident = stockAtPause || (m.memeConfidence >= bar && m.sentenceWords >= MEME_MIN_SENTENCE_WORDS && m.clauseEnd)
        return confident && h.state(Kind.MEME).allows(Kind.MEME, suppressed)
    }

    /** Thins out one kind of offer while it is ignored; it can never switch the offers off (see [SUPPRESS_OPPORTUNITIES]). */
    class Backoff(private val ignoresToSuppress: Int) {
        var ignoredInRow = 0; internal set
        /** Opportunities still skipped (0: offers may show). */
        var suppressedFor = 0; internal set

        fun mayOffer() = suppressedFor == 0

        internal fun opportunitySkipped() { if (suppressedFor > 0) suppressedFor-- }

        internal fun ignored() {
            if (++ignoredInRow < ignoresToSuppress) return
            ignoredInRow = 0
            suppressedFor = SUPPRESS_OPPORTUNITIES
        }

        /** Picked: offers go on at once. */
        internal fun picked() { ignoredInRow = 0; suppressedFor = 0 }

        fun toLine() = "$ignoredInRow,$suppressedFor"
        internal fun read(line: String) {
            val p = line.split(',').mapNotNull { it.trim().toIntOrNull() }
            if (p.size < 2) return
            ignoredInRow = p[0].coerceIn(0, ignoresToSuppress - 1); suppressedFor = p[1].coerceIn(0, SUPPRESS_MAX)
        }
    }

    /** One meme offer: for which sentence and key, when (word count), and whether it was typed past. */
    data class MemeOffer(val sentence: Long, val key: String, val shownAt: Int, val dismissed: Boolean = false)

    /**
     * What was shown and what the user did with it. The per-kind back-off ([Backoff]) is kept across sessions
     * ([toLines] / [read]: counters only, never a word); the rest lasts for the field.
     */
    class History {
        private val backoff = mapOf(Kind.KEYWORD_EMOJI to Backoff(EMOJI_IGNORES_TO_SUPPRESS),
            Kind.MOOD_EMOJI to Backoff(EMOJI_IGNORES_TO_SUPPRESS), Kind.MEME to Backoff(MEME_IGNORES_TO_SUPPRESS))
        fun state(k: Kind) = backoff.getValue(k)

        /** The word count when an emoji was last shown (-1: none in this field). */
        var lastEmojiAt = -1; private set
        private var lastEmojiKind: Kind? = null
        private var lastEmojiPending = false
        private var lastEmoji: String? = null
        private var lastEmojiPicked = false
        private var lastEmojiSentence = -1L
        private var lastSkipAt = -1
        private val emojiPerSentence = HashMap<Long, Int>()
        var memeOffer: MemeOffer? = null; private set
        private var memePending = false
        /** Sentences that had a meme offer (the last few). */
        val memeSentences = ArrayDeque<Long>()
        private var lastPick: Pair<Kind, Long>? = null

        fun emojiInSentence(s: Long) = emojiPerSentence[s] ?: 0

        /** An emoji was offered for the very word [m] is about, and not picked. */
        fun sameWordAsLastEmoji(m: Moment) = lastEmojiPending && lastEmojiAt == m.wordsTyped && lastEmojiSentence == m.sentence

        /**
         * The emoji shown at this very moment, still not picked. A keyword's emoji stays only for its own keyword (the
         * word may still grow: "car", "cart"), a mood's until typing goes on.
         */
        fun stickyEmoji(m: Moment): Pair<String, Kind>? {
            val e = lastEmoji ?: return null
            val k = lastEmojiKind ?: return null
            if (!sameWordAsLastEmoji(m)) return null
            return if (if (k == Kind.KEYWORD_EMOJI) m.keywordEmoji == e else !m.typing) e to k else null
        }

        /**
         * At a pause with nothing better to offer: the keyword emoji of this sentence, offered up to [LINGER_WORDS] words
         * ago and not picked (the message is about to be sent, now is when an emoji is wanted).
         */
        fun lingering(m: Moment): Pair<String, Kind>? {
            val e = lastEmoji ?: return null
            if (m.typing || !m.clauseEnd || lastEmojiPicked || lastEmojiKind != Kind.KEYWORD_EMOJI || lastEmojiSentence != m.sentence) return null
            return if (m.wordsTyped - lastEmojiAt in 0..LINGER_WORDS) e to Kind.KEYWORD_EMOJI else null
        }

        /**
         * After [decide]: what is shown now. A new offer counts; an earlier offer that was typed past without a pick
         * counts as ignored (emoji: one word later; meme: [MEME_DISMISS_AFTER_WORDS] words later or a new sentence).
         * Offers a suppressed kind would have made count as skipped opportunities.
         */
        fun commit(m: Moment, d: Decision) {
            if (lastEmojiPending && m.wordsTyped > lastEmojiAt && d.emoji == null) {
                lastEmojiPending = false
                lastEmojiKind?.let { state(it).ignored() }
            }
            memeOffer?.let { o ->
                val past = m.sentence != o.sentence || m.wordsTyped - o.shownAt >= MEME_DISMISS_AFTER_WORDS
                if (memePending && past) {
                    memePending = false
                    state(Kind.MEME).ignored()
                    memeOffer = o.copy(dismissed = true)
                }
            }
            if (lastSkipAt != m.wordsTyped) { // one opportunity per completed word, however often the strip updates
                lastSkipAt = m.wordsTyped
                for (k in d.suppressed) state(k).opportunitySkipped()
            }
            if (d.emoji != null && d.emoji == lastEmoji && lastEmojiSentence == m.sentence && lastEmojiAt < m.wordsTyped && !lastEmojiPicked) {
                lastEmojiPending = true // shown again at a pause ([lingering]): the same offer, not a new one
            } else if (d.emoji != null && d.emojiKind != null && !(lastEmojiPending && lastEmojiAt == m.wordsTyped)) {
                lastEmojiPicked = false
                lastEmojiAt = m.wordsTyped
                lastEmojiKind = d.emojiKind
                lastEmoji = d.emoji
                lastEmojiSentence = m.sentence
                lastEmojiPending = true
                emojiPerSentence[m.sentence] = emojiInSentence(m.sentence) + 1
            } else if (d.emoji != null && d.emojiKind != null) { // the same word, another emoji
                lastEmoji = d.emoji
                lastEmojiKind = d.emojiKind
            }
            val key = d.memeKey
            if (key != null && memeOffer?.let { it.sentence == m.sentence && it.key == key } != true) {
                memeOffer = MemeOffer(m.sentence, key, m.wordsTyped)
                memePending = true
                memeSentences.addLast(m.sentence)
                while (memeSentences.size > 4) memeSentences.removeFirst()
            }
            if (emojiPerSentence.size > 16) emojiPerSentence.keys.sorted().take(8).forEach { emojiPerSentence.remove(it) }
        }

        /** The user picked the shown offer of [kind] at [now] ms. */
        fun picked(kind: Kind, now: Long) {
            state(kind).picked()
            if (kind == Kind.MEME) { memePending = false; memeOffer = memeOffer?.copy(dismissed = true) }
            else { lastEmojiPending = false; lastEmojiPicked = true }
            lastPick = kind to now
        }

        /** The last pick was deleted or undone at [now]: within [PICK_UNDO_MS] it counts as ignored. */
        fun pickUndone(now: Long) {
            val (kind, at) = lastPick ?: return
            lastPick = null
            if (now - at <= PICK_UNDO_MS) state(kind).ignored()
        }

        /** A new text field: the per-field memory goes, the back-off stays. */
        fun newField() {
            lastEmojiAt = -1; lastEmojiKind = null; lastEmojiPending = false; emojiPerSentence.clear()
            lastEmoji = null; lastEmojiSentence = -1L; lastSkipAt = -1
            memeOffer = null; memePending = false; memeSentences.clear(); lastPick = null
        }

        fun toLines(): List<String> = Kind.entries.map { "${it.name}=${state(it).toLine()}" }
        fun read(lines: List<String>) {
            for (l in lines) {
                val k = runCatching { Kind.valueOf(l.substringBefore('=')) }.getOrNull() ?: continue
                state(k).read(l.substringAfter('='))
            }
        }

        /** "Clear learned data": the back-off starts over. */
        fun clear() { newField(); Kind.entries.forEach { state(it).picked() } }
    }
}

/**
 * Myna: the widths of the strip's slots in each layout, and how many words fit (the owner: "we shouldn't try to cram
 * three words in the same space ... words never shrink below their normal size and are never clipped at 360dp").
 * Pure, tested at 411 and 360 dp.
 *
 * Positions are 0 (left), 1 (centre), 2 (right). The meme cell (left) and the emoji cell (right) have fixed widths;
 * the words share the rest equally. With two words, a word that does not fit its half at full size makes way: the best
 * word (the centre one: the autocorrection or the top prediction) takes the whole space and the other leaves the strip.
 * [Layout.WORDS] is left to HeliBoard's own 3-slot layout, unchanged.
 */
object MynaStripSlots {
    const val MEME_CELL_DP = 52
    const val EMOJI_CELL_DP = 48

    /** [widthPx] each position, 0 = not shown; [words] = how many word slots show. */
    data class Plan(val widthPx: IntArray, val words: Int)

    /**
     * [stripPx]: the space between the menu key and the bird; [wordPx]: the text width at full size (plus padding) of the
     * words for position 0, 1, 2 (0 when that position holds no word); [memePx]: the meme cell (a thumbnail is
     * [MEME_CELL_DP], the GIF chip with its search words is wider: MynaMemeStrip.cellWidthDp).
     */
    fun plan(layout: MynaStripTiming.Layout, stripPx: Int, density: Float, wordPx: IntArray,
             memePx: Int = (MEME_CELL_DP * density).toInt()): Plan {
        val meme = memePx
        val emoji = (EMOJI_CELL_DP * density).toInt()
        return when (layout) {
            MynaStripTiming.Layout.WORDS -> Plan(intArrayOf(stripPx * 3 / 10, stripPx - 2 * (stripPx * 3 / 10), stripPx * 3 / 10), 3)
            MynaStripTiming.Layout.BOTH -> Plan(intArrayOf(meme, stripPx - meme - emoji, emoji), 1)
            MynaStripTiming.Layout.EMOJI -> twoWords(stripPx - emoji, wordPx[0], wordPx[1]).let { (l, c) -> Plan(intArrayOf(l, c, emoji), if (l > 0) 2 else 1) }
            MynaStripTiming.Layout.MEME -> twoWords(stripPx - meme, wordPx[2], wordPx[1]).let { (r, c) -> Plan(intArrayOf(meme, c, r), if (r > 0) 2 else 1) }
        }
    }

    /** Two words in [room]: halves when both fit, else the best word alone. Returns (other, best). */
    private fun twoWords(room: Int, other: Int, best: Int): Pair<Int, Int> {
        val half = room / 2
        return if (other > 0 && other <= half && best <= room - half) half to (room - half) else 0 to room
    }
}

/**
 * Myna: reads the sentence state for [MynaStripTiming.Moment] from the committed text before the cursor (the input
 * connection's cache, in memory only) and the word being typed. Pure, tested.
 */
object MynaStripMoment {
    data class State(val typing: Boolean, val lastWord: String?, val clauseEnd: Boolean, val sentenceWords: Int,
                     val wordsTyped: Int, val sentence: Long, val previousSentence: Long)

    private fun isEnder(c: Char) = c == '.' || c == '!' || c == '?' || c == '…' || c == '\n'
    private fun isClausePunct(c: Char) = c == ',' || c == '.' || c == '!' || c == '?' || c == '…'

    /**
     * [before]: the committed text before the cursor (at most a few hundred characters); [windowStart]: where it starts
     * in the field (its offset, 0 when it is the whole text, -1 when unknown); [typedWord]: the composing word.
     */
    fun read(before: CharSequence, windowStart: Int, typedWord: String): State {
        val start = maxOf(windowStart, 0)
        val end = before.length
        val typing = typedWord.isNotEmpty() || (end > 0 && before[end - 1].isLetterOrDigit())
        // the tail: spaces and the clause / sentence punctuation just typed
        var j = end - 1
        while (j >= 0 && before[j].isWhitespace() && before[j] != '\n') j--
        var punct = false
        while (j >= 0 && isClausePunct(before[j])) { punct = true; j-- }
        // the last word
        var k = j
        while (k >= 0 && (before[k].isLetterOrDigit() || before[k] == '\'')) k--
        val lastWord = if (k < j) before.subSequence(k + 1, j + 1).toString().lowercase() else null
        // the sentence: back to the last ender that is followed by a space (before the tail), or a line break
        fun boundaryBefore(pos: Int): Int {
            var p = pos
            while (p >= 0) {
                if (before[p] == '\n') return p + 1
                if (isEnder(before[p]) && p + 1 < end && before[p + 1].isWhitespace()) return p + 1
                p--
            }
            return 0
        }
        val s = boundaryBefore(j)
        val prev = if (s > 0) boundaryBefore(s - 2) else -1
        val sentenceWords = words(before, s, end)
        val clauseEnd = punct || (lastWord != null && lastWord in MynaStripTiming.MARKERS)
        val wordsTyped = words(before, 0, end) + if (windowStart > 0) windowStart / AVERAGE_WORD_CHARS else 0
        return State(typing, if (typing) null else lastWord, clauseEnd, sentenceWords, wordsTyped,
            (start + s).toLong(), if (prev >= 0) (start + prev).toLong() else -1L)
    }

    /** Nothing is committed before the word being typed: the box is empty, a new message starts. Pure. */
    fun startsMessage(before: CharSequence, typedWord: String): Boolean =
        before.toString().removeSuffix(typedWord).isBlank()

    /** A window that does not start at the field's beginning counts the words before it as about this many chars each. */
    private const val AVERAGE_WORD_CHARS = 6

    private fun words(t: CharSequence, from: Int, to: Int): Int {
        var n = 0
        var inWord = false
        for (i in from until to) {
            val w = t[i].isLetterOrDigit()
            if (w && !inWord) n++
            inWord = w
        }
        return n
    }
}
