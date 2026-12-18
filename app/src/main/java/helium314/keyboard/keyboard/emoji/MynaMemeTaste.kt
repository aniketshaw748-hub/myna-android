// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import kotlin.math.max

/**
 * Myna: "My taste", learned ON THE PHONE ONLY: which KINDS of memes the user sends ([MynaMemeAngles.kindsOf]: from the
 * sent meme's title and the search angle that produced it: bollywood, the office, anime, cricket, cats ...), counted
 * per mood; "Less like this" pushes a kind down and hides that one meme; a kind removed from the editable My taste row
 * is forgotten. The taste seeds and re-ranks the derived searches ("sarcastic" + bollywood -> "bollywood sarcastic").
 *
 * Bounded by construction: only the known kinds ([MynaMemeAngles.KIND_WORDS] + reaction) times the moods (~10 x 10
 * numbers), and at most [MAX_HIDDEN] hidden meme ids. Stored in `files/myna/meme_taste.txt` by [MynaMemeStore]
 * (not in backups: `files/myna` is excluded, like the emoji picks), cleared by "clear learned data", never sent and never
 * in analytics; not updated in incognito, password or no-learning fields (the caller checks [MynaMemeStore.mayLearn]).
 * Pure Kotlin, unit tested.
 */
class MynaMemeTaste {
    /** mood name ("" = any mood) -> kind -> weight. */
    private val counts = HashMap<String, HashMap<String, Float>>()
    /** kind -> multiplier below 1 after "less like this". */
    private val damp = HashMap<String, Float>()
    /** meme ids the user said "less like this" to (never shown again in lanes). */
    private val hidden = LinkedHashSet<String>()

    val knownKinds: Set<String> = MynaMemeAngles.KIND_WORDS.keys + MynaMemeAngles.REACTION_KIND

    /** A meme with [kinds] was sent (weight 1) or saved to favourites (weight 2) for [mood] (null: no mood). */
    fun record(kinds: List<String>, mood: String?, weight: Float = 1f) {
        for (k in kinds) {
            if (k !in knownKinds) continue
            for (m in listOfNotNull("", mood)) {
                val row = counts.getOrPut(m) { HashMap() }
                row[k] = ((row[k] ?: 0f) + weight).coerceAtMost(MAX_COUNT)
            }
            // a send also lifts a damped kind back a little
            damp[k]?.let { d -> val up = (d + 0.1f).coerceAtMost(1f); if (up >= 1f) damp.remove(k) else damp[k] = up }
        }
    }

    /** "Less like this": the meme [id] is hidden, its [kinds] (but "reaction") weigh half as much from now on. */
    fun lessLike(id: String, kinds: List<String>) {
        hidden.remove(id); hidden.add(id)
        while (hidden.size > MAX_HIDDEN) hidden.remove(hidden.first())
        for (k in kinds) if (k in knownKinds && k != MynaMemeAngles.REACTION_KIND) damp[k] = max(MIN_DAMP, (damp[k] ?: 1f) * 0.5f)
    }

    fun isHidden(id: String) = id in hidden

    /** The editable My taste row's chip [kind] was removed: everything learned about it goes. */
    fun forget(kind: String) {
        counts.values.forEach { it.remove(kind) }
        damp.remove(kind)
    }

    /** How much the user likes [kind] for [mood] (0 = nothing learned). */
    fun score(kind: String, mood: String?): Float {
        val m = mood?.let { counts[it]?.get(kind) } ?: 0f
        val any = counts[""]?.get(kind) ?: 0f
        return (m + 0.3f * any) * (damp[kind] ?: 1f)
    }

    /**
     * The kinds he sends most for [mood], best first: at least [MIN_SCORE] (one send), "reaction" (no particular kind)
     * left out. These seed the derived searches.
     */
    fun topKinds(mood: String?, n: Int = 3): List<String> =
        knownKinds.filter { it != MynaMemeAngles.REACTION_KIND }.map { it to score(it, mood) }.filter { it.second >= MIN_SCORE }
            .sortedWith(compareByDescending<Pair<String, Float>> { it.second }.thenBy { it.first }).take(n).map { it.first }

    /** The My taste row: every kind with something learned, any mood, best first. */
    fun row(): List<String> = topKinds(null, knownKinds.size)

    /**
     * [items] re-ranked by taste for [mood] (a stable sort: the given order breaks ties), hidden ones out. Myna 2.6.1:
     * NEVER for a GIF service's results (KLIPY's rules: no re-ordering, filtering or hiding of Search or Trending
     * results); only for the user's own saved memes.
     */
    fun <T> rerank(items: List<T>, mood: String?, id: (T) -> String, kinds: (T) -> List<String>): List<T> =
        items.filter { !isHidden(id(it)) }.withIndex()
            .sortedWith(compareByDescending<IndexedValue<T>> { iv -> kinds(iv.value).maxOfOrNull { score(it, mood) } ?: 0f }.thenBy { it.index })
            .map { it.value }

    fun isEmpty() = counts.values.all { it.isEmpty() } && damp.isEmpty() && hidden.isEmpty()

    fun clear() { counts.clear(); damp.clear(); hidden.clear() }

    /** Lines: `c\t<mood>\t<kind>\t<weight>`, `d\t<kind>\t<multiplier>`, `h\t<id>`. Kinds and moods are table words. */
    fun toLines(): List<String> = buildList {
        for ((m, row) in counts) for ((k, v) in row) add("c\t$m\t$k\t$v")
        for ((k, v) in damp) add("d\t$k\t$v")
        for (id in hidden) add("h\t$id")
    }

    fun load(lines: List<String>) {
        clear()
        for (l in lines) {
            val p = l.split('\t')
            when (p.firstOrNull()) {
                "c" -> if (p.size == 4 && p[2] in knownKinds && p[1].length <= 20) p[3].toFloatOrNull()?.let {
                    counts.getOrPut(p[1]) { HashMap() }[p[2]] = it.coerceIn(0f, MAX_COUNT) }
                "d" -> if (p.size == 3 && p[1] in knownKinds) p[2].toFloatOrNull()?.let { damp[p[1]] = it.coerceIn(MIN_DAMP, 1f) }
                "h" -> if (p.size == 2 && p[1].length <= 80) { hidden.add(p[1]); while (hidden.size > MAX_HIDDEN) hidden.remove(hidden.first()) }
            }
        }
    }

    companion object {
        const val MAX_COUNT = 500f
        const val MIN_DAMP = 0.1f
        const val MAX_HIDDEN = 200
        const val MIN_SCORE = 1f
    }
}
