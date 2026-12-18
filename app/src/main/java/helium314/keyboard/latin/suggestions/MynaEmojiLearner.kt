// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

/**
 * Myna: which emoji the user picks, per trigger word (or phrase) and overall, so the emoji in the strip follows his
 * habits. Pure Kotlin (tested in [MynaEmojiSuggestTest]); [MynaEmojiSuggest] keeps it in
 * `files/myna/emoji_picks.txt`, on the phone only. Bounded: at most [maxTriggers] triggers (the least recently used go
 * first), [maxPerTrigger] emoji per trigger and [maxOverall] emoji overall.
 *
 * Text form, one pick count per line: `trigger<TAB>emoji<TAB>count<TAB>last use (ms)`; the overall counts use the
 * trigger [OVERALL]. Lines that do not parse are skipped.
 *
 * Myna: also per tone of the sentence ([MynaTone]): which emoji he picks when what he typed was sarcastic, joking, ...
 * Only the tone's name and the emoji with their counts are kept for this (no words), as lines
 * `@TONE<TAB>emoji<TAB>count<TAB>last use` (older versions skip them). At most [maxPerTrigger] emoji per tone.
 */
class MynaEmojiLearner(
    private val maxTriggers: Int = 400,
    private val maxPerTrigger: Int = 6,
    private val maxOverall: Int = 200,
) {
    private class Pick(var count: Int, var last: Long)

    /** trigger -> emoji -> pick; [OVERALL] holds the overall counts. Access order: least recently used first. */
    private val picks = LinkedHashMap<String, LinkedHashMap<String, Pick>>(64, 0.75f, true)

    /** tone name -> emoji -> pick ([MynaTone.Tone] names only, never words). */
    private val tonePicks = LinkedHashMap<String, LinkedHashMap<String, Pick>>()

    @Synchronized
    fun isEmpty(): Boolean = picks.isEmpty() && tonePicks.isEmpty()

    /** One pick of [emoji] right after a sentence of [tone] (not NEUTRAL). */
    @Synchronized
    fun recordTone(tone: MynaTone.Tone, emoji: String, now: Long) {
        if (tone == MynaTone.Tone.NEUTRAL || emoji.isEmpty() || '\t' in emoji || '\n' in emoji) return
        addTo(tonePicks.getOrPut(tone.name) { LinkedHashMap() }, emoji, now, maxPerTrigger)
    }

    /** Emoji picked after sentences of [tone], most picked first (ties: the latest first). */
    @Synchronized
    fun picksForTone(tone: MynaTone.Tone): List<Pair<String, Int>> = tonePicks[tone.name]?.entries
        ?.sortedWith(compareByDescending<Map.Entry<String, Pick>> { it.value.count }.thenByDescending { it.value.last })
        ?.map { it.key to it.value.count }.orEmpty()

    /**
     * One pick of [emoji], after [trigger] (null: no word before it), at time [now]. [countOverall] false records it
     * for the trigger only (a second trigger for the same pick).
     */
    @Synchronized
    fun record(trigger: String?, emoji: String, now: Long, countOverall: Boolean = true) {
        if (emoji.isEmpty() || '\t' in emoji || '\n' in emoji) return
        if (countOverall) add(OVERALL, emoji, now, maxOverall)
        val t = trigger?.let { MynaEmojiIndex.normalize(it) }
        if (t != null && isLearnableTrigger(t)) {
            add(t, emoji, now, maxPerTrigger)
            while (picks.size > maxTriggers + 1) { // + 1: the overall counts are not a trigger
                val eldest = picks.keys.firstOrNull { it != OVERALL } ?: break
                picks.remove(eldest)
            }
        }
    }

    private fun add(trigger: String, emoji: String, now: Long, max: Int) =
        addTo(picks.getOrPut(trigger) { LinkedHashMap() }, emoji, now, max)

    private fun addTo(map: LinkedHashMap<String, Pick>, emoji: String, now: Long, max: Int) {
        val pick = map.getOrPut(emoji) { Pick(0, now) }
        pick.count = (pick.count + 1).coerceAtMost(MAX_COUNT)
        pick.last = now
        while (map.size > max) {
            val weakest = map.entries.minWithOrNull(compareBy<Map.Entry<String, Pick>> { it.value.count }.thenBy { it.value.last })
                ?: break
            map.remove(weakest.key)
        }
    }

    /** Emoji picked after [trigger] with their counts, most picked first (ties: the latest first). */
    @Synchronized
    fun picksFor(trigger: String): List<Pair<String, Int>> {
        val t = MynaEmojiIndex.normalize(trigger)
        if (t.isEmpty()) return emptyList()
        val map = picks[t] ?: return emptyList()
        return map.entries
            .sortedWith(compareByDescending<Map.Entry<String, Pick>> { it.value.count }.thenByDescending { it.value.last })
            .map { it.key to it.value.count }
    }

    @Synchronized
    fun overall(emoji: String): Int = picks[OVERALL]?.get(emoji)?.count ?: 0

    @Synchronized
    fun clear() { picks.clear(); tonePicks.clear() }

    @Synchronized
    fun toLines(): List<String> {
        val out = ArrayList<String>()
        for ((trigger, map) in picks) for ((emoji, pick) in map) out.add("$trigger\t$emoji\t${pick.count}\t${pick.last}")
        for ((tone, map) in tonePicks) for ((emoji, pick) in map) out.add("$TONE_PREFIX$tone\t$emoji\t${pick.count}\t${pick.last}")
        return out
    }

    /** Replaces what is known with [lines] (as written by [toLines]), within the same bounds. */
    @Synchronized
    fun load(lines: List<String>) {
        picks.clear()
        for (line in lines) {
            val p = line.split('\t')
            if (p.size != 4) continue
            val trigger = p[0]
            val emoji = p[1]
            val count = p[2].toIntOrNull() ?: continue
            val last = p[3].toLongOrNull() ?: continue
            if (emoji.isEmpty() || count <= 0) continue
            if (trigger.startsWith(TONE_PREFIX)) { // a per-tone count: the tone's name only
                val tone = MynaTone.Tone.entries.firstOrNull { it.name == trigger.substring(1) && it != MynaTone.Tone.NEUTRAL }
                    ?: continue
                val map = tonePicks.getOrPut(tone.name) { LinkedHashMap() }
                map[emoji] = Pick(count.coerceAtMost(MAX_COUNT), last)
                trim(map, maxPerTrigger)
                continue
            }
            if (trigger != OVERALL && (MynaEmojiIndex.normalize(trigger) != trigger || !isLearnableTrigger(trigger))) continue
            val map = picks.getOrPut(trigger) { LinkedHashMap() }
            map[emoji] = Pick(count.coerceAtMost(MAX_COUNT), last)
            val max = if (trigger == OVERALL) maxOverall else maxPerTrigger
            while (map.size > max) {
                val weakest = map.entries.minWithOrNull(compareBy<Map.Entry<String, Pick>> { it.value.count }.thenBy { it.value.last })
                    ?: break
                map.remove(weakest.key)
            }
        }
        while (picks.size > maxTriggers + 1) {
            val eldest = picks.keys.firstOrNull { it != OVERALL } ?: break
            picks.remove(eldest)
        }
    }

    companion object {
        const val OVERALL = "*"
        private const val TONE_PREFIX = "@"

        private fun trim(map: LinkedHashMap<String, Pick>, max: Int) {
            while (map.size > max) {
                val weakest = map.entries.minWithOrNull(compareBy<Map.Entry<String, Pick>> { it.value.count }.thenBy { it.value.last })
                    ?: break
                map.remove(weakest.key)
            }
        }
        private const val MAX_COUNT = 10_000

        /** A trigger worth remembering: one to three words, not an everyday word on its own, not too long. */
        fun isLearnableTrigger(normalized: String): Boolean {
            if (normalized.isEmpty() || normalized.length > 40 || normalized == OVERALL) return false
            val words = normalized.split(' ')
            if (words.size > 3 || words.any { it.length > 20 }) return false
            if (words.size == 1 && (normalized in MynaEmojiIndex.STOPWORDS || normalized.length < 2)) return false
            return normalized.any { it.isLetter() } || normalized == "100"
        }
    }
}

/**
 * Myna: chooses the one emoji for the strip from what is being typed. Pure Kotlin (tested in [MynaEmojiSuggestTest]).
 *
 * The triggers are the words at the cursor: while a word is being typed, that word with up to two words before it;
 * after a space, the last one to three words. The longest phrase with an answer wins ("happy birthday" over
 * "birthday"). For a trigger, the emoji the user picked most after it wins: at once when the trigger is a known emoji
 * word, after [LEARNED_ALONE] picks for a word only he uses. Otherwise the table's best match, when confident,
 * with his overall favourites first among near equals.
 */
object MynaEmojiRanking {
    /** Picks it takes before a word that is in no table brings an emoji on its own. */
    const val LEARNED_ALONE = 2

    data class Choice(val emoji: String, val trigger: String)

    /**
     * The triggers to try, most specific first. [typedWord] is the word being typed (empty after a space);
     * [previousWords] are the words before it, the nearest first (nulls and empties are skipped).
     */
    fun triggers(typedWord: String, previousWords: List<CharSequence?>): List<String> {
        val words = ArrayList<String>(3) // nearest first
        val typed = MynaEmojiIndex.normalize(typedWord)
        if (typed.isNotEmpty()) words.add(typed)
        for (w in previousWords) {
            if (words.size == 3) break
            val n = w?.let { MynaEmojiIndex.normalize(it.toString()) } ?: break
            if (n.isEmpty() || ' ' in n) break // a sentence start or a separator ends the phrase
            words.add(n)
        }
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<String>(3)
        for (n in words.size downTo 1) out.add(words.subList(0, n).reversed().joinToString(" "))
        return out
    }

    fun choose(triggers: List<String>, index: MynaEmojiIndex, learner: MynaEmojiLearner?): Choice? {
        for (t in triggers) {
            val candidates = index.candidates(t)
            val learned = learner?.picksFor(t).orEmpty()
            val top = learned.firstOrNull()
            if (top != null && (candidates.isNotEmpty() || top.second >= LEARNED_ALONE)) return Choice(top.first, t)
            val best = candidates.firstOrNull() ?: continue
            if (best.score < MynaEmojiIndex.CONFIDENT) continue
            val near = candidates.filter { it.score >= best.score - 10 }
            val pick = near.maxWithOrNull(compareBy { it.score + 4 * minOf(learner?.overall(it.emoji) ?: 0, 5) }) ?: best
            return Choice(pick.emoji, t)
        }
        return null
    }
}
