// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

/**
 * Myna: the "GIF" chip in the suggestion strip. When the words at the cursor hold a clear reaction ("lol", "thank
 * you", "congrats", "kya baat hai"), the strip shows a small GIF chip beside the emoji suggestion; tapping it opens the
 * GIF page with ONE short keyword searched (from [REACTIONS], never the typed words themselves). Showing the chip
 * makes no request: only the tap does, and only that keyword is sent.
 *
 * [MynaEmojiSuggest.addToSuggestions] hands over the trigger words it already computed ([onTriggers]); a tone
 * classifier can be plugged in later through [toneSource] (it returns a tone label such as "happy" or "sad" for the
 * same trigger words; [TONES] maps it to a keyword). Nothing here depends on one being present.
 */
object MynaGifSuggest {
    /** Optional: a tone label for the trigger words (another branch adds a classifier); null when unsure. */
    @Volatile var toneSource: ((List<String>) -> String?)? = null

    /** The keyword the strip may offer now (null: no chip). Set with each suggestion update. */
    @Volatile var keyword: String? = null
        private set

    /** Reaction words and phrases (lower case, as [MynaEmojiRanking.triggers] gives them) to the keyword sent. */
    val REACTIONS: Map<String, String> = HashMap<String, String>().apply {
        fun add(keyword: String, vararg triggers: String) { for (t in triggers) this[t] = keyword }
        add("lol", "lol", "lmao", "lmfao", "rofl", "haha", "hahaha", "hehe", "hihi", "funny")
        add("thank you", "thanks", "thank you", "thanku", "thankyou", "thx", "ty", "dhanyavaad", "shukriya")
        add("congratulations", "congrats", "congratulations", "congratulation", "badhai", "mubarak")
        add("wow", "wow", "woah", "whoa", "omg", "amazing", "awesome")
        add("sad", "sad", "crying", "cry", "heartbroken", "upset")
        add("love", "love you", "love u", "luv u", "ily", "pyaar")
        add("yes", "yes", "yay", "yess", "yesss", "haan", "haanji")
        add("no", "nope", "nahi", "nahin", "no way")
        add("bye", "bye", "byee", "goodbye", "see ya", "tata", "alvida")
        add("facepalm", "facepalm", "smh", "ugh", "seriously")
        add("slow clap", "slow clap", "well done", "bravo")
        add("happy birthday", "happy birthday", "hbd")
        add("good morning", "good morning", "gm")
        add("good night", "good night", "gn")
        add("sorry", "sorry", "my bad", "maaf")
        add("party", "party", "celebrate")
        add("hello", "hello", "hii", "hiii", "hey")
        add("kya baat hai", "kya baat hai", "kya baat", "wah", "waah")
        add("arre", "arre", "arey", "are yaar", "arre yaar")
        add("shabash", "shabash", "shabaash")
    }

    /** Tone labels (from a plugged-in classifier) to the keyword sent. */
    val TONES: Map<String, String> = mapOf(
        "happy" to "happy", "excited" to "excited", "funny" to "lol", "sad" to "sad", "angry" to "angry",
        "love" to "love", "grateful" to "thank you", "surprised" to "wow", "sorry" to "sorry",
    )

    /**
     * The keyword for these trigger words (the longest phrase first, as the emoji ranking gives them last word last),
     * else for the [tone]; null when there is no clear reaction. Pure, unit tested.
     */
    fun keywordFor(triggers: List<String>, tone: String?): String? {
        // phrases before single words ("thank you" before "you"), the word nearest the cursor first
        val ordered = triggers.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            .sortedWith(compareByDescending<String> { it.count { c -> c == ' ' } })
        for (t in ordered) REACTIONS[t]?.let { return it }
        return tone?.trim()?.lowercase()?.let { TONES[it] }
    }

    /** From MynaEmojiSuggest at every suggestion update; [allowed]: the field and the switches allow the chip. */
    @JvmStatic
    fun onTriggers(triggers: List<String>, allowed: Boolean) {
        keyword = if (!allowed || triggers.isEmpty()) null
            else keywordFor(triggers, runCatching { toneSource?.invoke(triggers) }.getOrNull())
    }

    /** Nothing to offer (a new field, an update without words). */
    @JvmStatic
    fun clear() { keyword = null }
}
