// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import android.content.Context
import com.aniket.voicebubble.Mood
import helium314.keyboard.latin.utils.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Myna: "Smarter mood reading (on-device model)" ([helium314.keyboard.latin.settings.Settings.PREF_MYNA_MOOD_MODEL]).
 * The mood of the sentence being typed comes from a trained model ([Mood], meme-intel e5-small, design
 * `gboard-parity/meme-intel/`) when it is ready, and from the hand-written rules ([MynaTone]) otherwise. Measured on
 * 206 held-out messages: mood macro-F1 0.78 (rules 0.50), "offer a meme" F1 0.85 (rules 0.05).
 *
 * - **Never on the typing thread**: the model loads and reads on one background thread (`myna-mood`). A suggestion
 *   update only looks up the answer for its sentence ([cached]); without one it asks for it ([request], only at a
 *   pause: the sentence ends after a completed word, so once per word, not per key) and uses the rules meanwhile. When
 *   the answer arrives [onAnswer] lets the strip update once more (the strip's no-flicker rule keeps whatever is shown).
 * - **Memory**: loaded at the first sentence that needs it, unloaded after [IDLE_UNLOAD_MS] without a reading and when
 *   memory is short ([trim]); answers are cached per sentence ([CACHE_SIZE], in memory only, never stored or logged).
 * - **Where the model is not used** (rules instead): the switch off or the files missing; password, incognito and
 *   no-learning fields; a sentence of fewer than [MIN_WORDS] words or mostly not in Latin letters (the model card: it
 *   was trained on English and Hinglish written in Latin letters).
 * - **Thresholds** (`ship/config.json`, pinned by MynaMoodTest): sarcasm only at p >= [SARCASM_MIN_PROB] (else the
 *   second mood), a meme offer at p(meme) >= [OFFER_THRESHOLD].
 * - **Sensitive topics** (`sensitive_guard.txt`: death, illness, hospital, money trouble...): while the model feature is
 *   on, no mood emoji and no meme is offered for such a sentence, whatever the model or the rules say.
 */
object MynaMood {
    private const val TAG = "MynaMood"

    /** ship/config.json `sarcasm_min_prob`: below it a top "sarcastic" gives way to the second mood. */
    const val SARCASM_MIN_PROB = 0.6f
    /** ship/config.json `offer_threshold`: p(meme welcome) needed for a meme offer (<= 10% false offers on DEV). */
    const val OFFER_THRESHOLD = 0.39f
    /** Unloaded after this long without a reading ("a few minutes of typing"). */
    const val IDLE_UNLOAD_MS = 180_000L
    const val MIN_WORDS = 2
    /** At least this share of the letters must be Latin. */
    const val MIN_LATIN = 0.8f
    const val CACHE_SIZE = 16

    /** The model, behind an interface so the logic is unit tested without the native library. */
    interface Engine {
        fun installed(): Boolean
        fun open(): Boolean
        fun read(text: String): FloatArray?
        fun close()
        val loaded: Boolean
    }

    @Volatile var engine: Engine? = null
    /** Runs on the mood thread after an answer for [String] (a sentence) arrived. */
    @Volatile var onAnswer: ((String) -> Unit)? = null
    @Volatile private var guard: List<String> = emptyList()
    @Volatile private var installedCache: Boolean? = null

    private val cache = object : LinkedHashMap<String, FloatArray>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?) = size > CACHE_SIZE
    }
    private val pending = HashSet<String>()
    /** The tasks run in order on one thread; tests replace it with a direct runner (and turn [autoUnload] off). */
    @Volatile var runner: (Runnable) -> Unit = { r -> worker.execute(r) }
    @Volatile var autoUnload = true
    private val worker by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "myna-mood").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }
    }
    private var unloadTask: ScheduledFuture<*>? = null

    /** Once per process: the engine for this app and the guard list (read in the background). */
    @JvmStatic
    fun init(context: Context) {
        if (engine != null) return
        val app = context.applicationContext ?: context
        engine = object : Engine {
            override fun installed() = Mood.installed(app)
            override fun open() = Mood.open(app)
            override fun read(text: String) = Mood.read(text)
            override fun close() = Mood.close()
            override val loaded get() = Mood.loaded
        }
        runner { guard = parseGuard(Mood.text(app, "sensitive_guard.txt").orEmpty().lineSequence()) }
    }

    /** The model's files and library are in this build (checked once; false without an engine). */
    fun installed(): Boolean = installedCache ?: (engine?.let { e -> runCatching { e.installed() }.getOrDefault(false) } ?: false)
        .also { if (engine != null) installedCache = it }

    val loaded: Boolean get() = engine?.loaded == true

    // ------------------------------------------------------------------------------------------------ pure parts

    /** Guard lines: lower case, `#` comments and blank lines skipped. */
    fun parseGuard(lines: Sequence<String>): List<String> =
        lines.map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()

    /** Lower case words of [text] with single spaces around ("passed away" is matched as whole words). */
    private fun spaced(text: String): String =
        " " + text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.joinToString(" ") + " "

    /** [sentence] mentions a sensitive topic of [list] (whole words or phrases). */
    fun sensitive(sentence: String, list: List<String> = guard): Boolean {
        if (list.isEmpty()) return false
        val s = spaced(sentence)
        return list.any { s.contains(" " + spaced(it).trim() + " ") }
    }

    /** The model was trained for this kind of message: [MIN_WORDS] words or more, mostly Latin letters. */
    fun eligible(sentence: String): Boolean {
        var letters = 0
        var latin = 0
        var words = 0
        var inWord = false
        var i = 0
        while (i < sentence.length) {
            val cp = sentence.codePointAt(i)
            if (Character.isLetter(cp)) {
                letters++
                if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN) latin++
                if (!inWord) { words++; inWord = true }
            } else if (!Character.isDigit(cp) && cp != '\''.code) inWord = false
            i += Character.charCount(cp)
        }
        return words >= MIN_WORDS && letters > 0 && latin >= MIN_LATIN * letters
    }

    /** A completed word ends the sentence (not a half-typed one): the moment to read it. */
    fun atPause(sentence: String): Boolean = sentence.isNotEmpty() && !sentence[sentence.length - 1].isLetterOrDigit()

    /**
     * The model's 11 numbers ([probs]: 10 mood probabilities in [MynaTone.Tone] order and p(meme)) as a
     * [MynaTone.Result]: the top mood (sarcasm only at [SARCASM_MIN_PROB], else the second), its probability as the
     * confidence, the rules' word count and evidence ([rules]: which keyword emoji gives way, [MynaTone.toneWins]).
     */
    fun result(probs: FloatArray, rules: MynaTone.Result, sensitive: Boolean): MynaTone.Result {
        val moods = MynaTone.Tone.entries
        val order = moods.indices.sortedByDescending { probs[it] }
        val top = order[0]
        val pick = if (moods[top] == MynaTone.Tone.SARCASTIC && probs[top] < SARCASM_MIN_PROB) order[1] else top
        return MynaTone.Result(moods[pick], probs[pick], rules.words, rules.evidence, probs.copyOf(moods.size),
            meme = probs[moods.size].coerceIn(0f, 1f), sensitive = sensitive)
    }

    /** The rules' answer, marked sensitive when the model feature is on ([guarded]) and the sentence is. */
    private fun guardedRules(sentence: String, rules: MynaTone.Result, guarded: Boolean): MynaTone.Result =
        if (guarded && sensitive(sentence)) MynaTone.Result(rules.tone, rules.confidence, rules.words, rules.evidence,
            rules.scores, sensitive = true) else rules

    // ------------------------------------------------------------------------------------------------ the answer

    /**
     * The mood of [sentence]: the model's when [useModel] (the switch on, a field that allows it) and its answer for this
     * sentence is ready, else the rules' ([MynaTone.classify] with [lex]); a missing answer is asked for at a pause.
     */
    fun classify(sentence: String, lex: MynaTone.Lexicon, useModel: Boolean): MynaTone.Result {
        val rules = MynaTone.classify(sentence, lex)
        if (!useModel || !installed()) return rules
        if (!eligible(sentence)) return guardedRules(sentence, rules, true)
        val probs = cached(sentence)
        if (probs != null) return result(probs, rules, sensitive(sentence))
        if (atPause(sentence)) request(sentence)
        return guardedRules(sentence, rules, true)
    }

    fun cached(sentence: String): FloatArray? = synchronized(cache) { cache[sentence] }

    /**
     * [sentence] as the model was trained to read it: chat messages as people type them, mostly with no capital at the
     * start and no closing comma or full stop. The keyboard's own capital on the first word and the pause mark that
     * asked for the reading moved the answer a lot (on the 50 golden messages typed as the keyboard sends them, the top
     * mood changed for 9 and the meme offer for 10; with this form 49 and 50 agree). An all-capitals first word ("OMG")
     * and a closing ! or ? or "..." stay: they carry the mood.
     */
    fun forModel(sentence: String): String {
        var s = sentence.trimEnd()
        while (s.isNotEmpty() && (s.last() in ",;:" || (s.last() == '.' && !s.endsWith("..")))) s = s.dropLast(1).trimEnd()
        val first = s.indexOfFirst { !it.isWhitespace() }
        if (first < 0 || !s[first].isUpperCase()) return s
        var end = first
        while (end < s.length && s[end].isLetter()) end++
        val word = s.substring(first, end)
        if (word.length > 1 && word.all { it.isUpperCase() }) return s
        return s.substring(0, first) + s[first].lowercaseChar() + s.substring(first + 1)
    }

    /** Reads [sentence] on the mood thread (once: a sentence already asked for is not asked again). */
    fun request(sentence: String) {
        val e = engine ?: return
        synchronized(cache) {
            if (cache.containsKey(sentence) || !pending.add(sentence)) return
        }
        runner {
            try {
                val probs = if (e.open()) e.read(forModel(sentence)) else null
                synchronized(cache) {
                    pending.remove(sentence)
                    if (probs != null) cache[sentence] = probs
                }
                scheduleUnload()
                if (probs != null) onAnswer?.invoke(sentence)
            } catch (t: Throwable) {
                synchronized(cache) { pending.remove(sentence) }
                Log.w(TAG, "mood model skipped: ${t.javaClass.simpleName}") // never the text
            }
        }
    }

    private fun scheduleUnload() {
        if (!autoUnload) return
        synchronized(this) {
            unloadTask?.cancel(false)
            unloadTask = worker.schedule({ unloadNow() }, IDLE_UNLOAD_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun unloadNow() {
        engine?.close()
        synchronized(cache) { cache.clear() }
    }

    /** Memory is short, the keyboard went away, or the switch went off: the model and its answers go. */
    @JvmStatic
    fun trim() {
        if (engine == null) return
        synchronized(cache) { cache.clear() }
        runner { unloadNow() }
    }

    /** Tests: a clean state with [e] as the engine (null: none). */
    internal fun resetForTest(e: Engine?) {
        engine = e
        installedCache = null
        onAnswer = null
        guard = emptyList()
        synchronized(cache) { cache.clear(); pending.clear() }
    }

    internal fun setGuardForTest(list: List<String>) { guard = list }

    /** The label [MynaGifSuggest.TONES] knows for a model mood (null: no chip keyword from the mood). */
    fun gifLabel(tone: MynaTone.Tone): String? = when (tone) {
        MynaTone.Tone.JOKING -> "funny"
        MynaTone.Tone.ANNOYED -> "angry"
        MynaTone.Tone.SAD -> "sad"
        MynaTone.Tone.AFFECTIONATE -> "love"
        MynaTone.Tone.CELEBRATING -> "excited"
        MynaTone.Tone.GRATEFUL -> "grateful"
        MynaTone.Tone.SHOCKED -> "surprised"
        else -> null
    }
}
