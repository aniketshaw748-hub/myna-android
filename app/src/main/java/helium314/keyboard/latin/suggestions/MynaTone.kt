// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import java.util.Locale

/**
 * Myna: the tone of the sentence being typed (sarcastic, joking, annoyed, ...), so the emoji in the strip matches the
 * mood of the message and not just one word ("oh great, another monday meeting" gets 🙄, not 👍). Pure Kotlin, on the
 * phone only, no model and no network: a pass over at most [MAX_WORDS] words with hash lookups in a small hand-written
 * lexicon (`assets/myna/tone_lexicon.txt`, English and Hinglish). Tested in `MynaToneTest`.
 *
 * ## What it can and cannot do
 * It catches *marked* sarcasm ("yeah right", "riiight", "/s", an eye-roll emoji, "Great." on its own) and *contrast*
 * sarcasm (a positive evaluation next to a clearly bad situation: "love waiting in traffic"). Deadpan sarcasm with no
 * cue ("what a lovely day" said in the rain, with no rain in the text) cannot be seen by any lexicon. A wrong eye-roll
 * on a sincere message is far worse than a missing one, so [Tone.NEUTRAL] is the default and with any doubt the answer
 * stays NEUTRAL: then the keyword emoji ([MynaEmojiIndex]) is used as before.
 *
 * ## Words
 * Contractions: "can't" stays "cant" (a negation) and "it's" "its", but "I'll" "we're" "I've" "he'd" "I'm" lose the
 * suffix ("I'll" is never "ill", "we're" never "were", "he'll" never "hell"). Repeated letters are squeezed.
 *
 * ## Signals and weights (scores add up per tone)
 * - **Sarcasm markers** (lexicon `sarc`): 2 or more is enough alone ("yeah right", "as if" opening a clause, "what a
 *   surprise", "just what I needed"); a light one ("great job", "well done", "thanks a lot", "kya baat hai", "shabash",
 *   "sahi hai", "mast", "haan haan", "sure sure", "bilkul bilkul") adds nothing by itself: only with a real contrast
 *   in the sentence (a clearly bad situation, or a repeat word next to an everyday thing), at most 1 in all.
 * - **Bad situations** (`neg`): weight 1 = clearly bad on its own ("stuck", "late", "cancelled", "crashed", "died",
 *   "delayed", "traffic jam", "no signal", "failed"); under 1 = an everyday thing ("monday", "exam", "meeting",
 *   "salary", "work", "class", "office") that counts only in a clause that also has a clearly bad one or a repeat word
 *   right next to it ("another monday meeting", "phir se exam", "meeting again"; not "one more exam and then
 *   holidays"). W = the summed weights (+0.5 per such repeat word).
 * - **Praise with an object**: "thanks for staying late", "great job on the presentation": what follows the "for" /
 *   "on" in that clause is what is praised, so its bad words do not count at all.
 * - **Polarity contrast**, the main generic signal: a positive evaluation (`pos`, not negated, not in a question) in
 *   the same sentence as bad situations: `0.5 + 0.5 * min(W, 3)`, then +0.5 when the positive word comes before a bad
 *   thing, +0.5 for a sarcastic frame (the next clause opens with a repeat word or a clearly bad thing "great, another
 *   ...", a lone positive interjection before a clause with a clearly bad thing "Perfect, my phone fell and the screen
 *   broke", a repeat word right after it, a love-verb before an -ing or a chore "love waiting", or a short verdict
 *   after the complaint "phir se late, sahi hai"), x0.5 when it simply describes the noun ("a great monday") or reports
 *   on it ("the exam went great"), x0.5 when the sentence apologises ("Great, sorry I'm late"). The best positive word
 *   counts; a light marker with no positive word in it ("achha ji") counts as one at x0.75. Phrases in `notneg` ("kaam
 *   kiya", "no traffic", "late night") and `notpos` ("all the best") cancel the words inside them.
 * - **Stretched words** (`elong`): a stretch inside the word ("riiight", "suuure") adds the listed weight (2); one only
 *   at the end ("sureee", "okayyy", usually a warm yes) at most 0.75.
 * - **"Great." alone**: a sentence of one or two words with a positive word ending in a flat full stop, or a positive
 *   word followed by "..." adds 1. **Scare quotes**: around any word next to a bad situation ("the 'fast' internet is
 *   buffering again") add 2; around a positive word with nothing bad in the sentence 1.5.
 * - **"/s"** adds 3. A typed 🙄 😒 🙃 😏 🤡 adds 2 (the user already said it).
 * - **"lol" after a complaint** ("stuck in traffic again lol"): sarcasm `1 + 0.5 * min(W before it, 2)`, and the
 *   "lol" counts 0.5 (not 1) for JOKING.
 * - **Sincerity guards**: with no bad situation at all, sarcasm is halved when the sentence also thanks, congratulates
 *   or loves, and it loses 0.75 when the sentence ends with "!" ("This is just what I needed!").
 * - **Tone words** (`joke anger sad love celeb thanks shock awk`): their weight to their tone; typed emoji count too
 *   (😂 joking, 😭 0.75 sad, ...). Celebration words in a question do not count ("is the party still on tonight?").
 *   A riddle start ("why did") with a question then an answer adds 1.25 to JOKING.
 * - **Capitals**: a run of two or more words in capitals adds 0.5 to the leading happy or shocked tone, 1 to
 *   CELEBRATING when it holds a positive word and nothing bad ("I AM SO HAPPY" is excited, not angry), 1 to ANNOYED
 *   only with angry words or a bad situation, else nothing. A complaint with no positive word adds `0.4 * min(W, 3)`
 *   to ANNOYED.
 * - **"!!"** adds 0.5 to every tone already above zero (but sarcasm). **"?!"** after a word ("what?!", "kya?!") adds
 *   1.5 to SHOCKED.
 * - **Negation** ("not great", "accha nahi"): the positive word is no evaluation and adds 0.5 to SAD. A negated bad
 *   situation ("wasnt stuck") does not count. **Questions** ("is it great?", "exam mast gaya?"): a positive word or a
 *   light marker in a clause ending in "?" or starting with a question word is no evaluation (a strong marker still is).
 *
 * ## Decision
 * SARCASTIC needs [SARCASM_MIN] (2.0), every other tone [TONE_MIN] (1.0). Among the tones that pass, the highest wins
 * if it leads the next passing one by [MARGIN]; else NEUTRAL. A near-sarcastic sentence (sarcasm 1.5 or more) never
 * gets a happy tone (affection, celebration, gratitude): NEUTRAL instead. Confidence = `score / (score + 1)`.
 */
object MynaTone {
    const val MAX_WORDS = 30
    const val SARCASM_MIN = 2.0f
    const val TONE_MIN = 1.0f
    const val MARGIN = 0.25f

    /** Each tone with its emoji: [strip] best first (the strip shows the first the phone can draw), [panel] for the panel. */
    enum class Tone(val strip: List<String>, val panel: List<String>) {
        SARCASTIC(listOf("🙄", "😏", "🙃", "😒", "👏", "💀", "🤡"), listOf("🙄", "😏", "🙃", "😒", "👏", "💀", "🤡")),
        JOKING(listOf("😂", "🤣", "😜", "💀"), listOf("😂", "🤣", "😜", "💀", "😆", "🤭")),
        ANNOYED(listOf("😤", "😑", "🤦"), listOf("😤", "😑", "🤦", "😠", "😩", "🙄")),
        SAD(listOf("😔", "🥲", "💔"), listOf("😔", "🥲", "💔", "😢", "🥺", "😞")),
        AFFECTIONATE(listOf("❤️", "🥰", "🤗"), listOf("❤️", "🥰", "🤗", "😘", "💕", "🫶")),
        CELEBRATING(listOf("🎉", "🥳", "🙌"), listOf("🎉", "🥳", "🙌", "🎊", "👏", "🔥")),
        GRATEFUL(listOf("🙏", "🫶"), listOf("🙏", "🫶", "❤️", "😊", "🤗")),
        SHOCKED(listOf("😳", "🤯", "😱"), listOf("😳", "🤯", "😱", "😮", "😲")),
        AWKWARD(listOf("😅", "🙈"), listOf("😅", "🙈", "😬", "🫣", "🤭")),
        NEUTRAL(emptyList(), emptyList());
    }

    /**
     * The result: the [tone] (NEUTRAL when unsure), its [confidence] (0..1), how many [words] the sentence has, and the
     * [evidence]: the words that carried a tone signal (so a keyword emoji for one of them, "great" -> 👍, gives way).
     */
    class Result(val tone: Tone, val confidence: Float, val words: Int, val evidence: Set<String>, val scores: FloatArray,
                 /** From the mood model ([MynaMood]): p(a meme is welcome); -1 for the rules' answer. */
                 val meme: Float = -1f,
                 /** The sentence touches a sensitive topic ([MynaMood.sensitive]): no mood emoji, no meme. */
                 val sensitive: Boolean = false) {
        val isConfident: Boolean get() = tone != Tone.NEUTRAL
        /** The answer is the mood model's (its [scores] are probabilities and [confidence] the chosen one's). */
        val fromModel: Boolean get() = meme >= 0f
        fun score(t: Tone): Float = scores[t.ordinal]
        override fun toString(): String = "$tone(${"%.2f".format(Locale.ROOT, confidence)}) " +
            Tone.entries.filter { scores[it.ordinal] != 0f }.joinToString { "${it.name}=${"%.2f".format(Locale.ROOT, scores[it.ordinal])}" }
    }

    val NEUTRAL_RESULT = Result(Tone.NEUTRAL, 0f, 0, emptySet(), FloatArray(Tone.entries.size))

    // ------------------------------------------------------------------------------------------------ lexicon

    enum class Cat { POS, NEG, NOTNEG, NOTPOS, SARC, ELONG, REPEAT, LOVEV, NEGATOR, QSTART, JOKEQ,
        JOKE, ANGER, SAD, LOVE, CELEB, THANKS, SHOCK, AWK }

    private val TONE_OF = mapOf(Cat.JOKE to Tone.JOKING, Cat.ANGER to Tone.ANNOYED, Cat.SAD to Tone.SAD,
        Cat.LOVE to Tone.AFFECTIONATE, Cat.CELEB to Tone.CELEBRATING, Cat.THANKS to Tone.GRATEFUL,
        Cat.SHOCK to Tone.SHOCKED, Cat.AWK to Tone.AWKWARD, Cat.SARC to Tone.SARCASTIC, Cat.JOKEQ to Tone.JOKING)

    class Entry(val cat: Cat, val weight: Float)

    /** The parsed lexicon: phrase (words joined by one space) -> its entries; per first word the longest phrase. */
    class Lexicon(private val phrases: HashMap<String, Array<Entry>>, private val longest: HashMap<String, Int>) {
        val vocabulary: HashSet<String> = HashSet<String>().also { v -> phrases.keys.forEach { p -> p.split(' ').forEach { v.add(it) } } }
        val size: Int get() = phrases.size
        fun entries(phrase: String): Array<Entry>? = phrases[phrase]
        fun longestFrom(word: String): Int = longest[word] ?: 0
        fun has(phrase: String, cat: Cat): Boolean = phrases[phrase]?.any { it.cat == cat } == true

        companion object {
            /** Reads `category|weight|phrase, phrase, ...` lines; bad lines and `#` comments are skipped. */
            fun parse(lines: Sequence<String>): Lexicon {
                val map = HashMap<String, ArrayList<Entry>>()
                for (line in lines) {
                    val t = line.trim()
                    if (t.isEmpty() || t.startsWith("#")) continue
                    val p = t.split('|', limit = 3)
                    if (p.size != 3) continue
                    val cat = runCatching { Cat.valueOf(p[0].trim().uppercase(Locale.ROOT)) }.getOrNull() ?: continue
                    val weight = p[1].trim().toFloatOrNull() ?: continue
                    for (raw in p[2].split(',')) {
                        val phrase = canonicalPhrase(raw)
                        if (phrase.isEmpty()) continue
                        val list = map.getOrPut(phrase) { ArrayList(2) }
                        if (list.none { it.cat == cat }) list.add(Entry(cat, weight))
                    }
                }
                val longest = HashMap<String, Int>()
                for (phrase in map.keys) {
                    val words = phrase.split(' ')
                    longest[words[0]] = maxOf(longest[words[0]] ?: 0, words.size)
                }
                return Lexicon(HashMap(map.mapValues { it.value.toTypedArray() }), longest)
            }

            private fun canonicalPhrase(raw: String): String =
                raw.trim().lowercase(Locale.ROOT).replace("'", "").replace("’", "").split(' ').filter { it.isNotEmpty() }
                    .joinToString(" ") { if (it == "im") "i" else it } // "im dead" is read as "i dead" (see canonicalWord)
        }
    }

    // ------------------------------------------------------------------------------------------------ the sentence

    private fun isEnder(c: Char) = c == '.' || c == '!' || c == '?' || c == '…'

    /**
     * The sentence being typed: from the last sentence end (". ", "! ", "? ", a new line) to the end of [before],
     * the text before the cursor. When that is under three words (the user just typed "Great. Another"), the sentence
     * before it is included too. Only the last [maxChars] characters are looked at.
     */
    fun sentenceWindow(before: CharSequence, maxChars: Int = 400): String {
        val end = before.length
        val from = maxOf(0, end - maxChars)
        var start = from
        for (i in end - 1 downTo from) if (before[i] == '\n') { start = i + 1; break }
        var j = end - 1
        while (j >= start && before[j].isWhitespace()) j--
        while (j >= start && isEnder(before[j])) j--
        fun boundaryBefore(pos: Int): Int {
            var k = pos
            while (k >= start) {
                if (isEnder(before[k]) && k + 1 < end && before[k + 1].isWhitespace()) return k + 1
                k--
            }
            return start
        }
        var s = boundaryBefore(j)
        // a short sentence takes the one before it along ("Great. Another"), and a one or two word sentence before it
        // is the reaction to what follows ("Great. Another bug in production.")
        if (s > start) {
            val prev = boundaryBefore(s - 2)
            if (wordCount(before, s, end) < 3 || wordCount(before, prev, s) <= 2) s = prev
        }
        return before.subSequence(s, end).toString().trimStart()
    }

    private fun wordCount(text: CharSequence, from: Int, to: Int): Int {
        var n = 0
        var inWord = false
        for (i in from until to) {
            val w = text[i].isLetterOrDigit()
            if (w && !inWord) n++
            inWord = w
        }
        return n
    }

    // ------------------------------------------------------------------------------------------------ tokens

    private class Tok(
        val word: String,          // canonical: lower case, no apostrophes, repeats squeezed (lexicon spelling if known)
        val stretched: Boolean,    // a letter repeated 3+ times ("riiight")
        val caps: Boolean,         // two or more letters, all capitals
        val clause: Int,
        val quoted: Boolean,       // 'great' or "great"
        val stretchedMid: Boolean, // the stretch is inside the word ("riiight", "suuure"), not only at its end ("sureee")
    ) {
        var after: String = ""     // the punctuation right after it, up to the next word
    }

    private class Analysis(val toks: List<Tok>, val emojiScores: FloatArray, val slashS: Boolean,
                           val clauseEnds: Map<Int, String>)

    private fun isEmojiCodePoint(cp: Int) = cp >= 0x2600 && !Character.isLetterOrDigit(cp)

    private val EMOJI_TONES: Map<Int, Pair<Tone, Float>> = HashMap<Int, Pair<Tone, Float>>().apply {
        for (cp in intArrayOf(0x1F602, 0x1F923, 0x1F606, 0x1F61C, 0x1F61D, 0x1F92A, 0x1F480)) put(cp, Tone.JOKING to 1f)
        for (cp in intArrayOf(0x2764, 0x1F60D, 0x1F970, 0x1F618, 0x1F495, 0x1F496, 0x1F497, 0x1FAF6, 0x1F917)) put(cp, Tone.AFFECTIONATE to 1f)
        put(0x1F62D, Tone.SAD to 0.75f)
        for (cp in intArrayOf(0x1F622, 0x1F61E, 0x1F614, 0x1F494, 0x1F972, 0x1F97A)) put(cp, Tone.SAD to 1f)
        for (cp in intArrayOf(0x1F621, 0x1F620, 0x1F92C, 0x1F624)) put(cp, Tone.ANNOYED to 1f)
        put(0x1F926, Tone.ANNOYED to 0.75f)
        for (cp in intArrayOf(0x1F389, 0x1F973, 0x1F38A, 0x1F64C)) put(cp, Tone.CELEBRATING to 1f)
        put(0x1F64F, Tone.GRATEFUL to 1f)
        for (cp in intArrayOf(0x1F631, 0x1F633, 0x1F92F, 0x1F62E, 0x1F632)) put(cp, Tone.SHOCKED to 1f)
        for (cp in intArrayOf(0x1F605, 0x1F648, 0x1F62C, 0x1FAE3)) put(cp, Tone.AWKWARD to 1f)
        for (cp in intArrayOf(0x1F644, 0x1F612, 0x1F643, 0x1F60F, 0x1F921)) put(cp, Tone.SARCASTIC to 2f)
    }

    private fun isQuote(c: Char) = c == '"' || c == '\'' || c == '“' || c == '”' || c == '‘' || c == '’'

    private fun tokenize(text: String, lex: Lexicon): Analysis {
        val toks = ArrayList<Tok>(16)
        val emoji = FloatArray(Tone.entries.size)
        val clauseEnds = HashMap<Int, String>()
        var clause = 0
        var slashS = false
        val raw = StringBuilder()
        var i = 0
        var pendingQuote = false
        fun finishWord(nextChar: Char?) {
            if (raw.isEmpty()) return
            val r = raw.toString()
            raw.setLength(0)
            var letters = 0
            var upper = 0
            var stretched = false
            var stretchedMid = false
            var run = 0
            for (k in r.indices) {
                val c = r[k]
                if (c.isLetter()) { letters++; if (c.isUpperCase()) upper++ }
                run = if (k > 0 && r[k].lowercaseChar() == r[k - 1].lowercaseChar()) run + 1 else 1
                if (run >= 3 && c.isLetter()) {
                    stretched = true
                    if (k + 1 < r.length && r[k + 1].lowercaseChar() != c.lowercaseChar()) stretchedMid = true
                }
            }
            val lower = r.lowercase(Locale.ROOT)
            val word = canonicalWord(lower, lex)
            val quoted = pendingQuote && nextChar != null && isQuote(nextChar)
            toks.add(Tok(word, stretched, letters >= 2 && upper == letters, clause, quoted, stretchedMid))
        }
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val n = Character.charCount(cp)
            val c = text[i]
            if (Character.isLetterOrDigit(cp)) {
                if (raw.isEmpty()) pendingQuote = i > 0 && isQuote(text[i - 1]) && (i < 2 || !text[i - 2].isLetterOrDigit())
                raw.appendCodePoint(cp)
            } else if ((c == '\'' || c == '’') && raw.isNotEmpty() && i + 1 < text.length && text[i + 1].isLetter()) {
                // "can't" -> "cant" (n't stays on: it is a negation), "it's" -> "its". "I'll" "we're" "I've" "he'd" "I'm":
                // the word ends at the apostrophe and the suffix (a function word) is dropped, so "I'll" is never "ill",
                // "we're" never "were", "he'll" never "hell"
                val sfx = contractionSuffix(text, i + 1)
                if (sfx > 0) {
                    finishWord(null)
                    i += 1 + sfx
                    continue
                }
            } else {
                finishWord(c)
                if (c == '/' && i + 1 < text.length && (text[i + 1] == 's' || text[i + 1] == 'S')
                        && (i + 2 >= text.length || !text[i + 2].isLetterOrDigit())) {
                    slashS = true
                    i += 2
                    continue
                }
                if (isEmojiCodePoint(cp)) {
                    EMOJI_TONES[cp]?.let { (tone, w) -> emoji[tone.ordinal] += w }
                } else if (isPunct(c)) {
                    toks.lastOrNull()?.let { if (it.clause == clause) it.after += c }
                    if (c == ',' || c == ';' || c == ':' || c == '-' || c == '(' || c == ')' || isEnder(c)) {
                        if (toks.isNotEmpty() && toks.last().clause == clause) {
                            clauseEnds[clause] = (clauseEnds[clause] ?: "") + c
                        }
                        // several punctuation marks in a row end one clause
                        if (i + 1 >= text.length || !isPunct(text[i + 1])) {
                            if (toks.isNotEmpty() && toks.last().clause == clause) clause++
                        }
                    }
                }
            }
            i += n
        }
        finishWord(null)
        val last = if (toks.size > MAX_WORDS) toks.subList(toks.size - MAX_WORDS, toks.size) else toks
        return Analysis(last, emoji, slashS, clauseEnds)
    }

    private fun isPunct(c: Char) = c == ',' || c == ';' || c == ':' || c == '-' || c == '(' || c == ')' || isEnder(c)

    private val DROPPED_SUFFIXES = hashSetOf("ll", "re", "ve", "d", "m")

    /** The length of a contraction suffix to drop at [from] ("ll" in "I'll"), 0 to keep the word joined ("can't", "it's"). */
    internal fun contractionSuffix(text: String, from: Int): Int {
        var e = from
        while (e < text.length && text[e].isLetter()) e++
        val sfx = text.substring(from, e).lowercase(Locale.ROOT)
        return if (sfx in DROPPED_SUFFIXES) sfx.length else 0
    }

    private fun isLaugh(w: String): Boolean {
        if (w.length < 4) return false
        if (w.all { it == 'h' || it == 'a' } && w.count { it == 'h' } >= 2 && w.count { it == 'a' } >= 2) return true
        if (w.all { it == 'h' || it == 'e' } && w.count { it == 'h' } >= 2 && w.count { it == 'e' } >= 2) return true
        return false
    }

    private fun canonicalWord(lower: String, lex: Lexicon): String {
        if (isLaugh(lower)) return if ('a' in lower) "haha" else "hehe"
        if (lower == "im") return "i" // "Im" typed without the apostrophe is "I'm": the same as "I" + a dropped "'m"
        val two = MynaEmojiIndex.squeeze(lower, 2)
        if (two in lex.vocabulary) return two
        val one = MynaEmojiIndex.squeeze(lower, 1)
        return if (one in lex.vocabulary) one else two
    }

    // ------------------------------------------------------------------------------------------------ matching

    private class Match(val start: Int, val end: Int, val cat: Cat, val weight: Float) {
        val len get() = end - start
        fun within(o: Match) = start >= o.start && end <= o.end
    }

    private val TONE_CATS = setOf(Cat.SARC, Cat.JOKE, Cat.JOKEQ, Cat.ANGER, Cat.SAD, Cat.LOVE, Cat.CELEB, Cat.THANKS,
        Cat.SHOCK, Cat.AWK)
    private val HARD = charArrayOf('.', '!', '?', '…')
    private val FILLERS = hashSetOf("hai", "he", "h", "na", "yaar", "yar", "yr", "ji", "re", "boss", "bro", "man", "dude", "then", "toh", "to")
    private val LAUGHS = hashSetOf("lol", "lmao", "lmfao", "haha", "hehe", "rofl", "lolol", "lmaoo", "xd")

    private fun findMatches(toks: List<Tok>, lex: Lexicon): List<Match> {
        val out = ArrayList<Match>()
        val sb = StringBuilder()
        for (i in toks.indices) {
            val maxLen = lex.longestFrom(toks[i].word)
            if (maxLen == 0) continue
            sb.setLength(0)
            for (len in 1..minOf(maxLen, toks.size - i)) {
                val t = toks[i + len - 1]
                if (len > 1) {
                    if (t.clause != toks[i].clause && toks[i + len - 2].after.any { it in HARD }) break
                    sb.append(' ')
                }
                sb.append(t.word)
                lex.entries(sb.toString())?.forEach { out.add(Match(i, i + len, it.cat, it.weight)) }
            }
        }
        // what survives (see the class comment): the longest tone phrase wins over the ones inside it, bad situations
        // inside a positive / "not negative" / tone phrase do not count, positive words inside "notpos"/"notneg" neither
        return out.filter { m ->
            when (m.cat) {
                in TONE_CATS -> out.none { o -> o !== m && o.cat in TONE_CATS && m.within(o) && o.len > m.len }
                Cat.NEG -> out.none { o -> o !== m && m.within(o) && (o.len > m.len ||
                        o.cat == Cat.POS || o.cat == Cat.NOTNEG || o.cat in TONE_CATS && o.cat != Cat.SAD && o.cat != Cat.ANGER) }
                Cat.POS -> out.none { o -> m.within(o) && (o.cat == Cat.NOTPOS || o.cat == Cat.NOTNEG) }
                Cat.NEGATOR -> out.none { o -> o !== m && m.within(o) && o.len > m.len && o.cat != Cat.NEGATOR }
                else -> true
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ classify

    /** A sarcasm marker of this weight or more is enough on its own ("yeah right"); a lighter one needs a real contrast. */
    const val STRONG_MARKER = 2f
    /** What a repeat word next to an everyday thing ("another monday", "phir se meeting") adds to the bad situation. */
    private const val REPEAT_WEIGHT = 0.5f

    /** Words of thanks or praise: when "for" / "on" follows ("thanks for staying late"), what follows is praised. */
    private val PRAISE_WORDS = hashSetOf("thanks", "thank", "thanku", "thankyou", "thx", "ty", "tysm", "shukriya",
        "shukria", "job", "work", "done", "congrats", "congratulations", "congo", "shabash", "shaabash", "proud",
        "kudos", "appreciate", "bravo", "badhai", "mubarak")
    private val OBJECT_WORDS = hashSetOf("for", "on", "with", "about", "ke", "ki", "ka")
    /** Words between the praise and its "for": "thanks a lot for", "thank you so much for", "great job today on". */
    private val PRAISE_FILL = hashSetOf("a", "lot", "so", "much", "you", "u", "bhai", "yaar", "bro", "again", "today",
        "guys", "everyone", "all", "very", "ton", "tons")
    /** "one more exam and then holidays": a countdown, not a complaint. */
    private val COUNTDOWN = hashSetOf("then", "left", "baaki", "done", "finish", "finished", "over", "khatam", "remaining")
    private val COUNTDOWN_REPEATS = hashSetOf("one more", "more", "ek aur", "aur ek", "bas ek")
    /** "Great, the fever is gone": the trouble is over. */
    private val RESOLVED = hashSetOf("gone", "fixed", "solved", "resolved", "sorted", "over", "finally", "recovered",
        "better", "theek", "thik", "khatam", "back")

    /** The tone of [sentence] (use [sentenceWindow] for the text before the cursor). */
    fun classify(sentence: String, lex: Lexicon): Result {
        if (sentence.isBlank()) return NEUTRAL_RESULT
        val a = tokenize(sentence, lex)
        val toks = a.toks
        val s = a.emojiScores.copyOf()
        if (toks.isEmpty() && s.all { it == 0f }) return NEUTRAL_RESULT
        val evidence = HashSet<String>()
        fun add(t: Tone, w: Float) { s[t.ordinal] += w }
        fun clauseOf(i: Int) = toks[i].clause
        fun clauseEnd(c: Int) = a.clauseEnds[c] ?: ""
        fun firstOfClause(i: Int): Int { var k = i; while (k > 0 && toks[k - 1].clause == toks[i].clause) k--; return k }
        fun clauseLen(i: Int): Int = toks.count { it.clause == toks[i].clause }
        fun phrase(m: Match) = (m.start until m.end).joinToString(" ") { toks[it].word }
        // "as if" is a marker only where it opens its clause ("as if!"), not in "it felt as if I was flying"
        val matches = findMatches(toks, lex).filter { m ->
            !(m.cat == Cat.SARC && m.len == 2 && toks[m.start].word == "as" && toks[m.start + 1].word == "if" &&
                firstOfClause(m.start) != m.start)
        }

        val negators = matches.filter { it.cat == Cat.NEGATOR }
        fun negatedAt(m: Match): Boolean {
            val c = clauseOf(m.start)
            return negators.any { n -> clauseOf(n.start) == c && n.end <= m.start && m.start - n.end <= 2 } ||
                negators.any { n -> clauseOf(n.start) == c && n.start >= m.end && n.start - m.end <= 1 &&
                    toks[n.start].word.let { it == "nahi" || it == "nahin" || it == "nai" } }
        }
        val strongSpans = matches.filter { it.cat == Cat.SARC && it.weight >= STRONG_MARKER }
        fun inQuestion(m: Match): Boolean {
            if (strongSpans.any { m.within(it) }) return false // only a strong marker is sarcastic in a question too
            val c = clauseOf(m.start)
            val end = clauseEnd(c)
            if ('?' in end && '!' !in end) return true
            val first = firstOfClause(m.start)
            if (first == m.start) return false
            return matches.any { it.cat == Cat.QSTART && it.start == first && matches.none { o -> o.cat in TONE_CATS && o.start == first } }
        }

        // praise with an object: "thanks for staying late", "great job on the presentation": the rest of the clause is
        // what is praised, so a bad word there is no contrast ("thanks a lot, now I'm stuck" has no "for": it counts)
        val praised = BooleanArray(toks.size)
        for (m in matches) {
            if (m.cat != Cat.THANKS && m.cat != Cat.CELEB && m.cat != Cat.SARC && m.cat != Cat.POS && m.cat != Cat.LOVE) continue
            if ((m.start until m.end).none { toks[it].word in PRAISE_WORDS }) continue
            var k = m.end
            while (k < toks.size && k - m.end <= 3 && clauseOf(k) == clauseOf(m.start) && toks[k].word in PRAISE_FILL) k++
            if (k < toks.size && clauseOf(k) == clauseOf(m.start) && toks[k].word in OBJECT_WORDS
                    && toks[k - 1].after.isEmpty()) {
                var e = k
                while (e < toks.size && clauseOf(e) == clauseOf(m.start)) { praised[e] = true; e++ }
            }
        }

        // bad situations: clearly bad ones (weight 1: "stuck", "late", "crashed") always; everyday things (weight under 1:
        // "monday", "exam", "meeting", "salary") only in a clause that also has a clearly bad one or a repeat word next to
        // them ("another monday meeting", "phir se exam", "meeting again")
        val negAll = matches.filter { it.cat == Cat.NEG && !negatedAt(it) && !praised[it.start] }
        val clear = negAll.filter { it.weight >= 1f }
        val everyday = negAll.filter { it.weight < 1f }
        val repeatsAll = matches.filter { it.cat == Cat.REPEAT && !praised[it.start] }
        val repeats = repeatsAll.filter { r -> repeatsAll.none { o -> o !== r && r.within(o) && o.len > r.len } }
        val activeRepeats = repeats.filter { r ->
            val next = negAll.any { n -> clauseOf(n.start) == clauseOf(r.start) &&
                (n.start >= r.end && n.start - r.end <= 1 || r.start >= n.end && r.start - n.end <= 1) }
            val countdown = phrase(r) in COUNTDOWN_REPEATS && (r.end until toks.size).any { toks[it].word in COUNTDOWN }
            next && !countdown
        }
        val badClauses = HashSet<Int>()
        clear.forEach { badClauses.add(clauseOf(it.start)) }
        activeRepeats.forEach { badClauses.add(clauseOf(it.start)) }
        val negs = (clear + everyday.filter { clauseOf(it.start) in badClauses } +
            activeRepeats.map { Match(it.start, it.end, Cat.REPEAT, REPEAT_WEIGHT) }).sortedBy { it.start }
        negs.forEach { m -> for (k in m.start until m.end) evidence.add(toks[k].word) }
        val w = negs.sumOf { it.weight.toDouble() }.toFloat()

        // tone words; a light sarcasm marker ("great job", "sahi hai", "haan haan") counts only with a real contrast
        val laughIdx = ArrayList<Int>()
        var weakAdded = 0f
        for (m in matches) {
            val tone = TONE_OF[m.cat] ?: continue
            if (m.cat == Cat.JOKEQ) continue
            if (m.cat == Cat.SARC && m.weight < STRONG_MARKER) {
                if (w == 0f || inQuestion(m) || weakAdded >= 1f) continue
                val add = minOf(m.weight, 1f - weakAdded)
                weakAdded += add
                add(tone, add)
            } else {
                if (m.cat == Cat.CELEB && inQuestion(m)) continue // "is the party still on tonight?" is no celebration
                add(tone, m.weight)
            }
            for (k in m.start until m.end) evidence.add(toks[k].word)
            if (m.cat == Cat.JOKE && m.len == 1 && toks[m.start].word in LAUGHS) laughIdx.add(m.start)
        }
        // positive evaluations
        val pos = matches.filter { it.cat == Cat.POS }
        val evaluations = ArrayList<Match>()
        for (p in pos) {
            if (negatedAt(p)) { add(Tone.SAD, 0.5f); continue }
            if (inQuestion(p)) continue
            evaluations.add(p)
        }
        val loveVerbs = matches.filter { it.cat == Cat.LOVEV }
        // a light sarcasm marker with no positive word in it ("achha ji", "kya baat hai") is an evaluation too, at 0.75
        val sources = evaluations.map { it to 1f } + matches.filter { m ->
            m.cat == Cat.SARC && m.weight < STRONG_MARKER && !inQuestion(m) && evaluations.none { it.start < m.end && m.start < it.end }
        }.map { it to 0.75f }
        var contrast = 0f
        if (w > 0f) for ((p, factor) in sources) {
            if (praised[p.start]) continue
            val negAfter = negs.filter { it.start >= p.end }.sumOf { it.weight.toDouble() }.toFloat()
            val negBefore = negs.filter { it.end <= p.start }.sumOf { it.weight.toDouble() }.toFloat()
            var c = 0.5f + 0.5f * minOf(w, 3f)
            if (negAfter > 0f) c += 0.5f
            var next = p.end
            var lastOfP = p.end - 1
            while (next < toks.size && toks[next].clause == toks[lastOfP].clause && toks[lastOfP].after.isEmpty()
                    && toks[next].word in FILLERS) { lastOfP = next; next++ }
            val endsClause = toks[lastOfP].after.isNotEmpty() || next >= toks.size || toks[next].clause != toks[lastOfP].clause
            val isLoveVerb = loveVerbs.any { it.start < p.end && p.start < it.end }
            val nextIsNeg = next < toks.size && negs.any { it.start == next }
            val nextIsRepeat = next < toks.size && activeRepeats.any { it.start == next }
            val nextWord = toks.getOrNull(next)?.word ?: ""
            // "great, another ..." / "perfect, stuck in ...": the next clause opens with a repeat or a clearly bad thing
            val nextClauseBad = endsClause && next < toks.size && negs.any { n ->
                n.start >= next && n.start < next + 3 && clauseOf(n.start) == clauseOf(next) && (n.weight >= 1f || n.cat == Cat.REPEAT)
            }
            val verdict = negBefore > 0f && clauseLen(p.start) <= 3
            // a lone positive interjection, then a clause with a clearly bad thing: "Perfect, my phone fell and the screen
            // broke" (not when the sentence also apologises, celebrates or says the trouble is over: "Great, sorry I'm late")
            val interjection = endsClause && next < toks.size && clauseLen(p.start) <= (p.len + 1).coerceAtMost(3)
                && negs.any { n -> n.weight >= 1f && n.start >= next && clauseOf(n.start) == clauseOf(next) }
                && s[Tone.AWKWARD.ordinal] == 0f && s[Tone.CELEBRATING.ordinal] == 0f
                && toks.none { it.word in RESOLVED }
            val frame = nextClauseBad || nextIsRepeat || verdict || interjection ||
                (isLoveVerb && !endsClause && (nextIsNeg || nextWord == "when" || nextWord == "how" ||
                    (nextWord.length >= 5 && nextWord.endsWith("ing"))))
            if (frame) c += 0.5f
            val attributive = nextIsNeg && !endsClause && !isLoveVerb
            val report = negAfter == 0f && !verdict && negs.any { clauseOf(it.start) == clauseOf(p.start) }
            if (attributive || report) c *= 0.5f
            contrast = maxOf(contrast, c * factor)
        }
        // an apology owns the bad thing ("Great, sorry I'm late, parking was a nightmare"): no contrast sarcasm
        if (s[Tone.AWKWARD.ordinal] > 0f) contrast *= 0.5f
        if (contrast > 0f) {
            add(Tone.SARCASTIC, contrast)
            evaluations.forEach { p -> for (k in p.start until p.end) evidence.add(toks[k].word) }
        }
        // marked sarcasm that the phrases do not hold: a stretch inside the word ("riiight") counts in full, one only
        // at its end ("sureee", "okayyy": usually a warm yes) as a light hint
        for ((i, t) in toks.withIndex()) {
            if (t.stretched) matches.firstOrNull { it.cat == Cat.ELONG && it.start == i }?.let {
                add(Tone.SARCASTIC, if (t.stretchedMid) it.weight else minOf(it.weight, 0.75f)); evidence.add(t.word)
            }
        }
        for (p in evaluations) {
            val lastTok = toks[p.end - 1]
            if (toks[p.start].quoted && w == 0f) {
                add(Tone.SARCASTIC, 1.5f); evidence.add(toks[p.start].word)
            }
            if ("..." in lastTok.after || '…' in lastTok.after) { add(Tone.SARCASTIC, 1f); evidence.add(lastTok.word) }
            else if (lastTok.after == "." && clauseLen(p.start) <= 2 && toks.size <= 4) {
                add(Tone.SARCASTIC, 1f); evidence.add(lastTok.word)
            }
        }
        // scare quotes with a bad situation around: "the 'fast' internet is buffering again" (any word)
        if (w > 0f) toks.firstOrNull { it.quoted }?.let { add(Tone.SARCASTIC, 2f); evidence.add(it.word) }
        if (a.slashS) add(Tone.SARCASTIC, 3f)
        // "lol" after a complaint
        for (li in laughIdx) {
            val before = negs.filter { it.end <= li }.sumOf { it.weight.toDouble() }.toFloat()
            if (before >= 1f && evaluations.none { it.start < li }) {
                add(Tone.SARCASTIC, 1f + 0.5f * minOf(before, 2f))
                add(Tone.JOKING, -0.5f)
            }
        }
        // riddles: "why did ...? because ..."
        matches.firstOrNull { it.cat == Cat.JOKEQ && it.start == 0 }?.let { q ->
            val qClause = (0 until toks.size).firstOrNull { '?' in toks[it].after }
            if (qClause != null && qClause + 1 < toks.size) add(Tone.JOKING, q.weight + 0.75f)
        }
        // shock: "what?!" "kya?!"; capitals: excited with happy words, annoyed with angry or bad ones, else nothing
        for (t in toks) {
            if ('?' in t.after && '!' in t.after) { add(Tone.SHOCKED, 1.5f); evidence.add(t.word) }
            else if (t.after.count { it == '?' } >= 2) add(Tone.SHOCKED, 0.5f)
        }
        var capsRun = 0
        var bestRun = 0
        for (t in toks) { capsRun = if (t.caps && t.word !in LAUGHS && t.word != "omg") capsRun + 1 else 0; bestRun = maxOf(bestRun, capsRun) }
        if (bestRun >= 2) {
            val happy = listOf(Tone.CELEBRATING, Tone.SHOCKED, Tone.JOKING, Tone.AFFECTIONATE, Tone.GRATEFUL).maxBy { s[it.ordinal] }
            when {
                s[happy.ordinal] > 0f -> add(happy, 0.5f)
                evaluations.isNotEmpty() && w == 0f -> add(Tone.CELEBRATING, 1f) // "THIS IS AMAZING"
                s[Tone.ANNOYED.ordinal] > 0f || w > 0f -> add(Tone.ANNOYED, 1f)
            }
        }
        if (evaluations.isEmpty() && w > 0f) add(Tone.ANNOYED, 0.4f * minOf(w, 3f))
        // "!!" and sincerity
        val shout = toks.any { t -> t.after.count { it == '!' } >= 2 }
        if (shout) for (t in Tone.entries) if (t != Tone.SARCASTIC && t != Tone.NEUTRAL && s[t.ordinal] > 0f) add(t, 0.5f)
        if (w == 0f && !a.slashS && a.emojiScores[Tone.SARCASTIC.ordinal] == 0f) {
            if (s[Tone.CELEBRATING.ordinal] > 0f || s[Tone.GRATEFUL.ordinal] > 0f || s[Tone.AFFECTIONATE.ordinal] > 0f)
                s[Tone.SARCASTIC.ordinal] *= 0.5f
            val lastClauseEnd = toks.lastOrNull()?.after ?: ""
            // a happy "!" with nothing bad around: "This is just what I needed!" stays sincere
            if ('!' in lastClauseEnd && '?' !in lastClauseEnd) s[Tone.SARCASTIC.ordinal] -= 0.75f
        }
        return decide(s, toks.size, evidence)
    }

    private val HAPPY = setOf(Tone.AFFECTIONATE, Tone.CELEBRATING, Tone.GRATEFUL)

    private fun decide(s: FloatArray, words: Int, evidence: Set<String>): Result {
        val passing = Tone.entries.filter { t ->
            t != Tone.NEUTRAL && s[t.ordinal] >= (if (t == Tone.SARCASTIC) SARCASM_MIN else TONE_MIN)
        }.sortedByDescending { s[it.ordinal] }
        val best = passing.firstOrNull() ?: return Result(Tone.NEUTRAL, 0f, words, evidence, s)
        val second = passing.getOrNull(1)
        if (second != null && s[best.ordinal] - s[second.ordinal] < MARGIN) return Result(Tone.NEUTRAL, 0f, words, evidence, s)
        if (best in HAPPY && s[Tone.SARCASTIC.ordinal] >= 1.5f) return Result(Tone.NEUTRAL, 0f, words, evidence, s)
        val score = s[best.ordinal]
        return Result(best, score / (score + 1f), words, evidence, s)
    }

    /**
     * Whether the strip's one emoji slot goes to the tone emoji rather than the keyword emoji (whose trigger is
     * [keywordTrigger], null: none). Only for a confident tone, at the end of a sentence-like stretch: after a committed
     * word and a space ([typedWord] empty), or once the sentence has three words. A keyword emoji keeps the slot when it
     * is for a word that carries no tone ("pizza" -> 🍕); one for a word that is part of the tone ("great" -> 👍 in
     * "oh great, another meeting", "traffic" -> 🚦 in "love waiting in traffic") gives way.
     */
    fun toneWins(result: Result?, typedWord: String, keywordTrigger: String?): Boolean {
        if (result == null || !result.isConfident) return false
        if (typedWord.isNotEmpty() && result.words < 3) return false
        if (keywordTrigger == null) return true
        return keywordTrigger.split(' ').any { it in result.evidence }
    }

    /**
     * The emoji for [tone] in the strip: the user's favourite for this tone after [MynaEmojiRanking.LEARNED_ALONE] picks
     * ([learned], most picked first), else the first of the tone's set that [drawable] accepts.
     */
    fun stripEmoji(tone: Tone, learned: List<Pair<String, Int>>, drawable: (String) -> Boolean): String? {
        learned.firstOrNull()?.let { (e, n) -> if (n >= MynaEmojiRanking.LEARNED_ALONE && drawable(e)) return e }
        return tone.strip.firstOrNull(drawable)
    }

    /** The emoji for the panel's "For this message" row: the favourite first, then the tone's set, drawable ones only. */
    fun panelEmojis(tone: Tone, learned: List<Pair<String, Int>>, drawable: (String) -> Boolean): List<String> {
        val out = LinkedHashSet<String>()
        learned.filter { it.second >= MynaEmojiRanking.LEARNED_ALONE }.forEach { out.add(it.first) }
        out.addAll(tone.panel)
        return out.filter(drawable).take(7)
    }
}
