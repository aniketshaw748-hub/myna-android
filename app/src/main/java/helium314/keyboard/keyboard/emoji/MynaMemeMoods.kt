// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import helium314.keyboard.latin.suggestions.MynaTone
import helium314.keyboard.latin.suggestions.MynaTone.Tone

/**
 * Myna (2.6.1): the Meme Finder's moods, a TWO-LEVEL taxonomy finer than the mood model's ten classes. The data is in
 * ONE file, [MynaMemeMoodTable] (12 main moods of the drop-down, 48 subcategories each under exactly one of them); this
 * object ranks them for a message and builds the list for a chosen mood.
 *
 * Ranking: each subcategory scores its lexicon hits in the message (whole words; a phrase counts more, a weak hint less)
 * plus the mood model's probabilities through its links to the ten classes (the rules' scores when the model has not
 * answered); a main mood scores its best subcategory. The drop-down opens on the best main mood, its subcategories
 * ordered with the matching ones first.
 *
 * Privacy (the rule of [MynaMemeAngles], unchanged): a search is made ONLY of [Sub.phrases] (table words). A typed
 * word only selects a mood here; it never reaches a search. [MynaMemeAngles.vocabulary] includes every phrase.
 * The ten-class model and its thresholds are unchanged ([helium314.keyboard.latin.suggestions.MynaMood]).
 */
object MynaMemeMoods {
    /**
     * A subcategory. [desi] and [global]: its searches (real meme titles, quoted lines, named characters; romanised
     * Hinglish and English); [words]: lexicon entries (whole words in the message; the phrases count as entries too);
     * [weak]: everyday words that only hint (a phrase listed here stays weak).
     */
    class Sub(
        val id: String,
        val label: String,
        val desi: List<String>,
        val global: List<String>,
        val links: Map<Tone, Float>,
        val words: List<String>,
        val weak: List<String> = emptyList(),
    ) {
        /** Every search phrase, desi first. */
        val phrases: List<String> = desi + global
        /** The searches in the order a message in that language wants them: [desiFirst] Hinglish, else English. */
        fun ordered(desiFirst: Boolean): List<String> = if (desiFirst) desi + global else global + desi
        /** One lane per kind: the first desi and the first global phrase, the preferred kind first. */
        fun lanePhrases(desiFirst: Boolean): List<String> =
            listOfNotNull((if (desiFirst) desi else global).firstOrNull(), (if (desiFirst) global else desi).firstOrNull())
        /** The class this mood is filed under for the taste (its strongest link). */
        val tone: Tone get() = links.maxByOrNull { it.value }?.key ?: Tone.NEUTRAL
        internal val strong: List<List<String>> = (words + phrases.filter { it !in weak }).map { MynaMemeAngles.tokens(it) }
            .filter { it.isNotEmpty() }.distinct()
        internal val hints: List<List<String>> = weak.map { MynaMemeAngles.tokens(it) }.filter { it.isNotEmpty() }
        override fun toString() = id
    }

    /** A main mood: [label] in the drop-down, [short] on a narrow keyboard's button, [subs] in their fixed order. */
    class Category(val id: String, val label: String, val short: String, val subs: List<Sub>)

    /** The local and trending entries of the drop-down, after the 12 moods. */
    const val SAVED = "saved"
    const val TRENDING = "trending"

    val CATEGORIES: List<Category> get() = MynaMemeMoodTable.CATEGORIES
    val SUBS: List<Sub> by lazy { CATEGORIES.flatMap { it.subs } }
    val SUB_BY_ID: Map<String, Sub> by lazy { SUBS.associateBy { it.id } }
    val CATEGORY_BY_ID: Map<String, Category> by lazy { CATEGORIES.associateBy { it.id } }
    /** The one main mood of each subcategory. */
    val PARENT: Map<String, Category> by lazy { CATEGORIES.flatMap { c -> c.subs.map { it.id to c } }.toMap() }

    /** Phrases or lexicon entries allowed in more than one subcategory (tested; the reasons are in the table). */
    val SHARED: Set<String> get() = MynaMemeMoodTable.SHARED

    /** Hinglish words that tell a Hinglish message from an English one (only to choose desi or global lanes first). */
    private val HINGLISH = setOf("hai", "h", "hain", "hu", "hoon", "tha", "thi", "toh", "to", "bhai", "yaar", "kya", "nahi",
        "nhi", "tu", "tum", "aap", "mera", "meri", "mere", "tera", "teri", "ho", "gaya", "gayi", "se", "ka", "ki", "ke", "aur",
        "kar", "raha", "rahi", "phir", "fir", "bhi", "kuch", "sab", "kal", "aaj", "mein", "ye", "yeh", "wo", "woh", "kab",
        "kaise", "kyun", "abhi", "bahut", "bohot", "accha", "acha", "haan", "ji", "na", "hi", "de", "do", "le", "lo", "chal",
        "chalo", "sahi", "banda", "matlab", "wala", "wali")

    /** The message reads as Hinglish (two Hinglish words, or one in a short message). Pure. */
    fun hinglish(tokens: List<String>): Boolean {
        val n = tokens.count { it in HINGLISH }
        return n >= 2 || (n == 1 && tokens.size <= 3)
    }

    /** The drop-down's fixed order: the 12 moods, then Favourites & recent and Trending. */
    val MENU_ORDER: List<String> by lazy { CATEGORIES.map { it.id } + listOf(SAVED, TRENDING) }

    fun label(id: String) = when (id) { SAVED -> "Favourites & recent"; TRENDING -> "Trending"; else -> CATEGORY_BY_ID[id]?.label ?: id }
    fun shortLabel(id: String) = when (id) { SAVED -> "Saved"; TRENDING -> "Trending"; else -> CATEGORY_BY_ID[id]?.short ?: id }
    /** How many lanes a drop-down entry has (the count beside it). */
    fun count(id: String) = CATEGORY_BY_ID[id]?.subs?.size

    // ---------------------------------------------------------------- ranking

    const val STRONG = 1f
    const val PHRASE = 1.5f
    const val WEAK = 0.35f
    /** How much the classifier's probability (times the link) counts. */
    const val CLASS_WEIGHT = 0.8f
    /** With a lexicon hit somewhere, subcategories the message's words do not name get this share of their classifier score. */
    const val UNNAMED_SHARE = 0.5f
    /** Below this score a mood is not "detected". */
    const val FLOOR = 0.15f
    const val MAX_DETECTED = 3

    data class Scored(val sub: Sub, val score: Float, val lexicon: Float)

    /** The lexicon score of [sub] in [tokens]: each entry counted once. Pure. */
    fun lexicon(sub: Sub, tokens: List<String>): Float {
        var s = 0f
        for (e in sub.strong) if (contains(tokens, e)) s += if (e.size > 1) PHRASE else STRONG
        for (e in sub.hints) if (contains(tokens, e)) s += WEAK
        return s
    }

    private fun contains(tokens: List<String>, entry: List<String>): Boolean {
        if (entry.size > tokens.size) return false
        outer@ for (i in 0..tokens.size - entry.size) {
            for (j in entry.indices) if (tokens[i + j] != entry[j]) continue@outer
            return true
        }
        return false
    }

    /**
     * Class probabilities to rank by: the model's ([MynaTone.Result.fromModel]: its scores are probabilities), else the
     * rules' scores normalised to one (only when the rules are confident). Null: nothing known, or a sensitive sentence.
     */
    fun classProbs(reading: MynaTone.Result?): Map<Tone, Float>? {
        if (reading == null || reading.sensitive) return null
        val tones = Tone.entries
        if (reading.fromModel) return tones.associateWith { reading.scores.getOrElse(it.ordinal) { 0f } }
        if (!reading.isConfident) return null
        val pos = tones.associateWith { reading.scores.getOrElse(it.ordinal) { 0f }.coerceAtLeast(0f) }
        val sum = pos.values.sum()
        return if (sum <= 0f) mapOf(reading.tone to 1f) else pos.mapValues { it.value / sum }
    }

    /** Every subcategory scored for the message (lexicon + classifier through the links), best first. Pure. */
    fun rank(tokens: List<String>, probs: Map<Tone, Float>?): List<Scored> {
        val lex = SUBS.map { lexicon(it, tokens) }
        // a mood word in the message ("sahi banda") outweighs the model's other moods; a topic word ("late", "exam")
        // does not: the message's mood still comes from the model
        val anyLex = SUBS.indices.any { lex[it] >= STRONG && PARENT[SUBS[it].id]?.id !in TOPIC_CATEGORIES }
        return SUBS.mapIndexed { i, sub ->
            var cls = 0f
            if (probs != null) for ((t, w) in sub.links) cls += (probs[t] ?: 0f) * w
            cls *= CLASS_WEIGHT
            if (anyLex && lex[i] < STRONG) cls *= UNNAMED_SHARE
            Scored(sub, lex[i] + cls, lex[i])
        }.withIndex().sortedWith(compareByDescending<IndexedValue<Scored>> { it.value.score }.thenBy { it.index }).map { it.value }
    }

    /** The scores by subcategory id (what a Meme Finder session keeps: table ids and numbers, never the message). */
    fun scores(tokens: List<String>, probs: Map<Tone, Float>?): Map<String, Float> =
        rank(tokens, probs).filter { it.score > 0f }.associate { it.sub.id to it.score }

    /** A main mood's score: its best subcategory's. */
    fun categoryScore(id: String, scores: Map<String, Float>): Float =
        CATEGORY_BY_ID[id]?.subs?.maxOfOrNull { scores[it.id] ?: 0f } ?: 0f

    /** The main moods detected for the message: best first, at most [MAX_DETECTED], at or above [FLOOR]. Pure. */
    fun detectedCategories(scores: Map<String, Float>): List<String> =
        CATEGORIES.withIndex().map { (i, c) -> Triple(c.id, categoryScore(c.id, scores), i) }
            .filter { it.second >= FLOOR }.sortedWith(compareByDescending<Triple<String, Float, Int>> { it.second }.thenBy { it.third })
            .take(MAX_DETECTED).map { it.first }

    /** The drop-down: "For this message" (the detected moods), then "All moods" (every entry, in its fixed order). Pure. */
    fun menu(scores: Map<String, Float>): Pair<List<String>, List<String>> = detectedCategories(scores) to MENU_ORDER

    /** The entry the drop-down opens on: the best detected mood, else Favourites & recent. Pure. */
    fun selectedFor(scores: Map<String, Float>): String = detectedCategories(scores).firstOrNull() ?: SAVED

    /** Main moods that are topics rather than feelings (their lexicon names what the message is about). */
    val TOPIC_CATEGORIES = setOf("daily")

    /**
     * The best subcategory and its first phrase (the strip's meme and its tray), or null when nothing is detected.
     * [moodOnly]: the message's topic is searched already (the strip's "late again"): the best feeling instead.
     */
    fun bestPhrase(tokens: List<String>, probs: Map<Tone, Float>?, moodOnly: Boolean = false): Pair<Sub, String>? =
        rank(tokens, probs).firstOrNull { it.score >= FLOOR && !(moodOnly && PARENT[it.sub.id]?.id in TOPIC_CATEGORIES) }
            ?.let { it.sub to it.sub.ordered(hinglish(tokens)).first() }

    /** [category]'s subcategories, those the message matches first (best first), then the rest in their order. Pure. */
    fun orderedSubs(category: String, scores: Map<String, Float>): List<Sub> {
        val subs = CATEGORY_BY_ID[category]?.subs ?: return emptyList()
        val matched = subs.filter { (scores[it.id] ?: 0f) >= FLOOR }.sortedByDescending { scores[it.id] ?: 0f }
        return matched + subs.filter { it !in matched }
    }

    /**
     * The message's own topic search, first in the list (the strip's angle: "late" said again -> "late again"); table
     * words only ([MynaMemeAngles.TOPICS]). Pure.
     */
    fun topicSeed(tokens: List<String>): List<MynaMemeAngles.Angle> {
        val t = MynaMemeAngles.topics(tokens).firstOrNull() ?: return emptyList()
        val words = if (MynaMemeAngles.repeated(tokens) && ' ' !in t) "$t ${MynaMemeAngles.REPEAT_WORD}" else t
        return listOf(MynaMemeAngles.Angle(words, MynaMemeAngles.Source.TOPIC))
    }

    // ---------------------------------------------------------------- the list for one drop-down entry

    enum class Kind { SEARCH, SUB, LOCAL, TRENDING, MEMES, SIMILAR }

    /**
     * One subcategory's lanes (or a local / Trending / similar lane): [label] is the melon label above its first lane
     * ("Respect"; for a similar lane "Love & care · Hug"), [lanes] the words searched (empty words = Trending), [local]
     * "fav" or "recent" (no request), [opens] the main mood a similar lane switches to.
     */
    data class Section(val key: String, val label: String, val kind: Kind, val lanes: List<MynaMemeAngles.Angle>,
                       val local: String? = null, val opens: String? = null)

    private fun angle(words: String, sub: Sub?, source: MynaMemeAngles.Source = MynaMemeAngles.Source.MOOD) =
        MynaMemeAngles.Angle(words, source, sub?.tone?.takeIf { it != Tone.NEUTRAL }, sub?.id)

    /**
     * The list for drop-down entry [selected]. Pure.
     *
     * - a main mood: its subcategories (their label above), those matching the message first, each with a lane for its
     *   desi phrase and one for its global phrase ([desiFirst]: the desi one first, for a Hinglish message); the best
     *   matching one gets a third; [seed] (the message's topic or the strip's offer) and the taste's search join the
     *   first; then a "Text memes" lane (KLIPY's static memes) for the best desi phrase; then "Similar moods": one lane
     *   from each of the 2-3 nearest moods (the other detected ones first), each opening that mood;
     * - Favourites & recent: Favourites and Recent when there are any, Trending, then "Similar moods";
     * - Trending: Trending, then "Similar moods";
     * - [described] (a description submitted in the Meme Finder's own field, sent as typed): its lanes, then Trending.
     */
    fun sections(selected: String, scores: Map<String, Float>, tasteKinds: List<String> = emptyList(),
                 hasFavourites: Boolean = false, hasRecent: Boolean = false, described: String = "",
                 seed: List<MynaMemeAngles.Angle> = emptyList(), desiFirst: Boolean = true): List<Section> {
        val used = HashSet<String>()
        val out = ArrayList<Section>()
        fun lanes(list: List<MynaMemeAngles.Angle>): List<MynaMemeAngles.Angle> = list.filter { it.words.isNotEmpty() && used.add(it.words) }
        val trending = Section(TRENDING, "Trending", Kind.TRENDING, listOf(MynaMemeAngles.Angle("", MynaMemeAngles.Source.TOPIC, null)))
        val q = described.trim().take(MynaGifFormats.MAX_QUERY_CHARS)
        if (q.isNotEmpty()) {
            lanes(MynaMemeAngles.describe(q, null, tasteKinds)).takeIf { it.isNotEmpty() }?.let { out.add(Section("search", "Your search", Kind.SEARCH, it)) }
            out.add(trending)
            return out
        }
        when (selected) {
            SAVED -> {
                if (hasFavourites) out.add(Section("fav", "Favourites", Kind.LOCAL, emptyList(), local = "fav"))
                if (hasRecent) out.add(Section("recent", "Recent", Kind.LOCAL, emptyList(), local = "recent"))
                out.add(trending)
            }
            TRENDING -> out.add(trending)
            else -> {
                val subs = orderedSubs(selected, scores)
                val best = subs.firstOrNull()?.takeIf { (scores[it.id] ?: 0f) >= FLOOR }
                subs.forEachIndexed { i, sub ->
                    val extra = ArrayList<MynaMemeAngles.Angle>()
                    if (i == 0) extra.addAll(seed.map { it.copy(mood = it.mood ?: sub.tone.takeIf { t -> t != Tone.NEUTRAL }, memeMood = sub.id) })
                    sub.lanePhrases(desiFirst).forEach { extra.add(angle(it, sub)) }
                    if (sub === best) sub.ordered(desiFirst).firstOrNull { p -> extra.none { it.words == p } }?.let { extra.add(angle(it, sub)) }
                    if (i == 0) tasteKinds.firstOrNull { it in MynaMemeAngles.KIND_TERMS }?.let { k ->
                        extra.add(angle("${MynaMemeAngles.KIND_TERMS.getValue(k)} ${sub.ordered(desiFirst).first()}", sub, MynaMemeAngles.Source.TASTE))
                    }
                    lanes(extra).takeIf { it.isNotEmpty() }?.let { out.add(Section(sub.id, sub.label, Kind.SUB, it)) }
                }
                // KLIPY's text memes for the best desi phrase (a lane of its own: another kind of result, never mixed)
                (subs.firstOrNull { it.desi.isNotEmpty() && (scores[it.id] ?: 0f) >= FLOOR } ?: subs.firstOrNull { it.desi.isNotEmpty() })
                    ?.let { sub -> out.add(Section("memes", "Text memes", Kind.MEMES,
                        listOf(MynaMemeAngles.Angle(sub.desi.first(), MynaMemeAngles.Source.MEMES, sub.tone.takeIf { it != Tone.NEUTRAL }, sub.id)))) }
            }
        }
        val detected = detectedCategories(scores).filter { it != selected }
        val near = (detected + MynaMemeMoodTable.NEAR[selected].orEmpty()).distinct().filter { it != selected && it in CATEGORY_BY_ID }.take(3)
        for (c in near) {
            val sub = orderedSubs(c, scores).firstOrNull() ?: continue
            lanes(listOf(angle(sub.ordered(desiFirst).first(), sub))).takeIf { it.isNotEmpty() }
                ?.let { out.add(Section("similar:$c", "${label(c)} · ${sub.label}", Kind.SIMILAR, it, opens = c)) }
        }
        return out
    }
}
