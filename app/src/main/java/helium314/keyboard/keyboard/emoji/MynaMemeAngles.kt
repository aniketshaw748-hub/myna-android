// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import helium314.keyboard.latin.suggestions.MynaTone

/**
 * Myna: the Meme Finder's "angles": short searches written ON THE PHONE from the message being typed (design
 * `meme-finder/NOTES.md`, "How understands my message works"). Pure Kotlin, unit tested.
 *
 * Privacy rule (binding): an angle is made ONLY of words from the tables below ([TOPICS], [MOODS], [KIND_TERMS],
 * [REPEAT_WORD]): never a word of the message itself unless that word is a key of [TOPICS] (a lexicon entry, e.g.
 * "late", "exam"), and then the table's search words are what goes out, not the typed spelling. Names, numbers and any
 * other typed word can't reach a search. [vocabulary] lists every word an angle can contain (the tests check it).
 * The angles are shown as the lanes' titles: "the chips are the exact words sent".
 */
object MynaMemeAngles {
    /** Up to this many angles for a message (lane layout B shows three). */
    const val MAX_ANGLES = 3

    /** [MEMES] (2.6.1): a search of KLIPY's text memes (static pictures), shown in a lane of its own. */
    enum class Source { TOPIC, MOOD, TASTE, DESCRIBED, MEMES }

    /**
     * One search: [words] is exactly what is sent; [source] what produced it; [mood] the mood it is for, if any;
     * [memeMood] the meme mood ([MynaMemeMoods]) it belongs to, if any.
     */
    data class Angle(val words: String, val source: Source, val mood: MynaTone.Tone? = null, val memeMood: String? = null)

    /** The moods the selector offers (MynaTone's tones but NEUTRAL), with their labels and reaction searches. */
    val MOODS: Map<MynaTone.Tone, Pair<String, String>> = linkedMapOf(
        MynaTone.Tone.SARCASTIC to ("Sarcastic" to "sarcastic clap"),
        MynaTone.Tone.JOKING to ("Funny" to "lol"),
        MynaTone.Tone.ANNOYED to ("Annoyed" to "facepalm"),
        MynaTone.Tone.SAD to ("Sad" to "sad crying"),
        MynaTone.Tone.AFFECTIONATE to ("Love" to "love you"),
        MynaTone.Tone.CELEBRATING to ("Celebrate" to "celebration dance"),
        MynaTone.Tone.GRATEFUL to ("Thankful" to "thank you"),
        MynaTone.Tone.SHOCKED to ("Shocked" to "shocked"),
        MynaTone.Tone.AWKWARD to ("Awkward" to "awkward"),
    )

    /**
     * The mood model's class table (`assets/mood-v1/class_phrases.json`, best first; MynaMoodTest checks they are the
     * same): what the strip searches for a mood when the model read it ([derive] with `classTable`). The measured method
     * (meme-intel Q2): result quality nDCG@5 0.50 vs 0.27 for the rules' angles. Table words only, like everything here.
     */
    val CLASS_PHRASES: Map<MynaTone.Tone, List<String>> = linkedMapOf(
        MynaTone.Tone.SARCASTIC to listOf("slow clap", "this is fine", "eye roll", "sure jan"),
        MynaTone.Tone.JOKING to listOf("laughing hard", "crying laughing", "lol", "roast"),
        MynaTone.Tone.ANNOYED to listOf("facepalm", "angry", "frustrated", "why"),
        MynaTone.Tone.SAD to listOf("crying", "sad", "heartbroken", "virtual hug"),
        MynaTone.Tone.AFFECTIONATE to listOf("love you", "hug", "proud of you", "cute"),
        MynaTone.Tone.CELEBRATING to listOf("celebration dance", "congratulations", "lets go", "party"),
        MynaTone.Tone.GRATEFUL to listOf("thank you", "thank you bow", "lifesaver", "grateful"),
        MynaTone.Tone.SHOCKED to listOf("shocked", "what", "omg", "mind blown"),
        MynaTone.Tone.AWKWARD to listOf("oops", "awkward", "awkward smile", "cringe"),
        MynaTone.Tone.NEUTRAL to listOf("ok", "thumbs up", "good morning"),
    )

    /** A short mood word for "taste + mood" angles ("bollywood sarcastic"). */
    private val MOOD_SHORT = mapOf(
        MynaTone.Tone.SARCASTIC to "sarcastic", MynaTone.Tone.JOKING to "funny", MynaTone.Tone.ANNOYED to "facepalm",
        MynaTone.Tone.SAD to "sad", MynaTone.Tone.AFFECTIONATE to "love", MynaTone.Tone.CELEBRATING to "celebration",
        MynaTone.Tone.GRATEFUL to "thank you", MynaTone.Tone.SHOCKED to "shocked", MynaTone.Tone.AWKWARD to "awkward",
    )

    /** The empty box's reaction chips (design B, "Empty box"): label to the search sent. */
    val REACTIONS: List<Pair<String, String>> = listOf("Agree" to "agree", "Laugh" to "laughing", "Shocked" to "shocked",
        "Sad" to "sad", "Savage" to "savage", "Wholesome" to "wholesome")

    /** Said after a topic when the message says it happened again ("phir se late" -> "late again"). */
    const val REPEAT_WORD = "again"
    private val REPEAT_CUES = setOf("again", "phir", "fir", "firse", "phirse", "dobara", "once more")

    /**
     * Topic words of the message (English and Hinglish, one or two words) to the search words sent. The message's
     * words are only ever looked up here.
     */
    val TOPICS: Map<String, String> = HashMap<String, String>().apply {
        fun add(search: String, vararg keys: String) { for (k in keys) this[k] = search }
        add("late", "late", "der", "delay", "delayed", "lateee")
        add("monday", "monday", "mondays")
        add("exam", "exam", "exams", "paper", "viva", "test")
        add("results", "result", "results", "marks", "grades")
        add("coding", "code", "coding", "bug", "bugs", "error", "deploy", "debug", "compile")
        add("it works celebration", "works", "worked", "working")
        add("finally success", "finally", "atlast")
        add("office", "office", "meeting", "meetings", "boss", "manager", "work")
        add("traffic", "traffic", "jam")
        add("food", "food", "khana", "hungry", "bhook", "pizza", "biryani", "maggi")
        add("sleep", "sleep", "sleepy", "neend", "sleeping", "tired")
        add("party", "party", "parteh")
        add("weekend", "weekend", "saturday", "sunday")
        add("cricket", "cricket", "match", "ipl", "wicket", "six", "century")
        add("rain", "rain", "baarish", "barish", "raining")
        add("money", "money", "paisa", "paise", "salary", "broke")
        add("gym", "gym", "workout")
        add("happy birthday", "happy birthday", "birthday", "bday", "hbd")
        add("good morning", "good morning", "gm")
        add("good night", "good night", "gn")
        add("congratulations", "congrats", "congratulations", "badhai", "mubarak")
        add("thank you", "thanks", "thank you", "thanku", "shukriya", "dhanyavaad")
        add("kya baat hai", "kya baat hai", "kya baat", "wah", "waah")
        add("waiting", "waiting", "wait", "intezaar")
        add("bored", "bored", "boring", "bore")
        add("hello", "hello", "hii", "hey")
        add("bye", "bye", "byee", "tata", "alvida")
        add("sorry", "sorry", "maaf", "my bad")
        add("love you", "love you", "love u", "pyaar")
        add("homework", "homework", "assignment", "assignments")
        add("holiday", "holiday", "vacation", "chutti", "trip")
        add("cat", "cat", "billi", "kitten")
        add("dog", "dog", "kutta", "puppy", "doggo")
    }

    /** The kinds the taste learns, with the words that give a sent meme that kind (title, tags, search). */
    val KIND_WORDS: Map<String, List<String>> = linkedMapOf(
        "bollywood" to listOf("bollywood", "babu rao", "hera pheri", "srk", "shah rukh", "salman", "akshay", "rajpal",
            "paresh", "amitabh", "munna bhai", "phir hera pheri", "majnu", "welcome", "golmaal", "sure jan", "majnu bhai"),
        "the office" to listOf("the office", "michael scott", "dwight", "jim halpert", "pam beesly", "theoffice"),
        "anime" to listOf("anime", "naruto", "goku", "luffy", "one piece", "pikachu", "pokemon", "demon slayer"),
        "cricket" to listOf("cricket", "virat", "kohli", "dhoni", "rohit", "ipl", "sachin"),
        "cats" to listOf("cat", "cats", "kitten", "kitty", "meow"),
        "dogs" to listOf("dog", "dogs", "puppy", "doggo", "doge"),
        "spongebob" to listOf("spongebob", "patrick star", "squidward"),
        "mr bean" to listOf("mr bean", "mr. bean"),
        "text meme" to listOf("text", "caption", "quote", "words"),
    )

    /** The search words a kind adds to an angle. */
    val KIND_TERMS: Map<String, String> = mapOf("bollywood" to "bollywood", "the office" to "the office", "anime" to "anime",
        "cricket" to "cricket", "cats" to "cat", "dogs" to "dog", "spongebob" to "spongebob", "mr bean" to "mr bean",
        "text meme" to "meme")

    /** Lower-case word tokens (letters only; digits and everything else split words and are dropped). */
    fun tokens(text: String): List<String> =
        text.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }

    /** Topic searches in the message, phrases first, in message order, without repeats. */
    fun topics(tokens: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        var i = 0
        while (i < tokens.size) {
            val two = if (i + 1 < tokens.size) tokens[i] + " " + tokens[i + 1] else null
            val three = if (i + 2 < tokens.size) two + " " + tokens[i + 2] else null
            val hit3 = three?.let { TOPICS[it] }
            val hit2 = two?.let { TOPICS[it] }
            when {
                hit3 != null -> { out.add(hit3); i += 3 }
                hit2 != null -> { out.add(hit2); i += 2 }
                else -> { TOPICS[tokens[i]]?.let { out.add(it) }; i++ }
            }
        }
        return out.toList()
    }

    /** True when the message's [tokens] say something happened again. */
    fun repeated(tokens: List<String>) = tokens.any { it in REPEAT_CUES }

    /**
     * Up to [max] angles for a message: its topic (with "again" when it repeats), the mood's reaction search, and the
     * user's taste for that mood ("bollywood sarcastic"); then a second topic. [tasteKinds]: the kinds he sends most for
     * this mood (from [MynaMemeTaste.topKinds]), best first. [classTable]: the mood was read by the mood model
     * ([helium314.keyboard.latin.suggestions.MynaMood]): its reaction searches come from [CLASS_PHRASES] (the first one
     * in the mood's place, the second last if there is room; NEUTRAL has phrases too) instead of [MOODS].
     */
    fun derive(tokens: List<String>, tone: MynaTone.Tone?, tasteKinds: List<String>, max: Int = MAX_ANGLES,
               classTable: Boolean = false): List<Angle> {
        val mood = tone?.takeIf { it != MynaTone.Tone.NEUTRAL }
        val phrases = if (classTable && tone != null) CLASS_PHRASES[tone].orEmpty() else emptyList()
        val topics = topics(tokens)
        val out = ArrayList<Angle>()
        fun add(a: Angle) { if (out.size < max && out.none { it.words == a.words }) out.add(a) }
        topics.firstOrNull()?.let { t ->
            add(Angle(if (repeated(tokens) && ' ' !in t) "$t $REPEAT_WORD" else t, Source.TOPIC, mood))
        }
        if (phrases.isNotEmpty()) add(Angle(phrases[0], Source.MOOD, mood))
        else if (mood != null) add(Angle(MOODS.getValue(mood).second, Source.MOOD, mood))
        val kind = tasteKinds.firstOrNull { it in KIND_TERMS }
        if (kind != null) {
            val second = if (mood != null) MOOD_SHORT.getValue(mood) else topics.firstOrNull()
            add(Angle(listOfNotNull(KIND_TERMS.getValue(kind), second).joinToString(" "), Source.TASTE, mood))
        }
        topics.drop(1).forEach { add(Angle(it, Source.TOPIC, mood)) }
        phrases.getOrNull(1)?.let { add(Angle(it, Source.MOOD, mood)) }
        return out
    }

    /**
     * "Describe a meme": the description the user typed and submitted in the Meme Finder's own search field is the
     * first lane (that search is sent as typed, like any submitted search); the rewrites after it come from the tables
     * only ([derive] on its words).
     */
    fun describe(query: String, tone: MynaTone.Tone?, tasteKinds: List<String>, max: Int = MAX_ANGLES): List<Angle> {
        val q = query.trim().take(MynaGifFormats.MAX_QUERY_CHARS)
        if (q.isEmpty()) return emptyList()
        val out = arrayListOf(Angle(q, Source.DESCRIBED, tone))
        derive(tokens(q), tone, tasteKinds, max).forEach { if (out.size < max && out.none { o -> o.words == it.words }) out.add(it) }
        return out
    }

    /**
     * The mood selector changed to [mood] (null: none): the topic angles stay, the mood and taste angles are written
     * again for the new mood. Works on the angles alone (the message is not kept).
     */
    fun remood(angles: List<Angle>, mood: MynaTone.Tone?, tasteKinds: List<String>, max: Int = MAX_ANGLES): List<Angle> {
        val topics = angles.filter { it.source == Source.TOPIC || it.source == Source.DESCRIBED }.map { it.copy(mood = mood) }
        val out = ArrayList<Angle>()
        fun add(a: Angle) { if (out.size < max && out.none { it.words == a.words }) out.add(a) }
        topics.firstOrNull()?.let(::add)
        if (mood != null && mood != MynaTone.Tone.NEUTRAL) add(Angle(MOODS.getValue(mood).second, Source.MOOD, mood))
        tasteKinds.firstOrNull { it in KIND_TERMS }?.let { kind ->
            val second = if (mood != null && mood != MynaTone.Tone.NEUTRAL) MOOD_SHORT.getValue(mood)
                else topics.firstOrNull { it.source == Source.TOPIC }?.words?.removeSuffix(" $REPEAT_WORD")
            add(Angle(listOfNotNull(KIND_TERMS.getValue(kind), second).joinToString(" "), Source.TASTE, mood))
        }
        topics.drop(1).forEach(::add)
        return out
    }

    /** The kinds of a meme from its title and the search that found it ("reaction" when none). */
    fun kindsOf(title: String, search: String?): List<String> {
        val text = " " + (title + " " + (search ?: "")).lowercase().replace(Regex("[^\\p{L} ]+"), " ") + " "
        val kinds = KIND_WORDS.filter { (_, words) -> words.any { w -> text.contains(" $w ") } }.keys.toList()
        return kinds.ifEmpty { listOf(REACTION_KIND) }
    }
    const val REACTION_KIND = "reaction"

    /** Every word an angle may contain (except a [Source.DESCRIBED] lane, which is what the user typed and submitted). */
    fun vocabulary(): Set<String> {
        val words = HashSet<String>()
        fun addAll(s: String) { words.addAll(s.split(' ').filter { it.isNotEmpty() }) }
        TOPICS.values.forEach(::addAll)
        MOODS.values.forEach { addAll(it.second) }
        CLASS_PHRASES.values.forEach { it.forEach(::addAll) }
        MOOD_SHORT.values.forEach(::addAll)
        KIND_TERMS.values.forEach(::addAll)
        REACTIONS.forEach { addAll(it.second) }
        // the strip's stock reaction phrases (MynaMemeStrip.candidate: "happy birthday", "kya baat hai")
        helium314.keyboard.latin.suggestions.MynaGifSuggest.REACTIONS.values.forEach(::addAll)
        addAll(REPEAT_WORD)
        MynaMemeMoods.SUBS.forEach { m -> m.phrases.forEach(::addAll) } // Myna 2.6.1: the meme moods' search phrases
        return words
    }
}
