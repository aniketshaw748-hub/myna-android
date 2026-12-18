// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.os.Handler
import android.os.Looper
import helium314.keyboard.latin.settings.Settings
import java.lang.ref.WeakReference

/**
 * Myna: text the user wrote but did not type key by key, taught to the suggestions as the word sequence it is (user
 * history: words and next words, as typing teaches it), so dictations and the user's own chat messages personalise
 * the strip too:
 * - a dictation the user kept, as the box shows it once Myna's fix-watch settled ([MynaLearn]), with the user's fixes;
 *   it also counts for whole-phrase suggestions ([MynaPhrases]);
 * - the user's own messages from a WhatsApp chat import (`ChatWords`, through `KeyboardLink.learnSentences`).
 *
 * Never with "Personalized suggestions" off or incognito (which includes password and no-learning fields): checked
 * when the text arrives and again when it is fed. Nothing is stored here: text waits in memory only until the keyboard
 * is running (at most [MAX_PENDING_WORDS] words), then goes to user history in batches on a background thread of its
 * own (never the main thread, and no coroutine per word: [DictionaryFacilitatorImpl.mynaAddRunsToUserHistory]).
 */
object MynaHistoryFeed {
    /** Most words waiting for the keyboard. */
    const val MAX_PENDING_WORDS = 20_000
    /** Most words one dictation teaches. */
    const val MAX_DICTATION_WORDS = 400
    private const val BATCH_RUNS = 40

    private val main = Handler(Looper.getMainLooper())
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "MynaHistoryFeed").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    /** Bumped by [clear]: a batch being fed stops between runs. */
    private val generation = java.util.concurrent.atomic.AtomicInteger()
    private val pending = ArrayDeque<MynaTextRuns.Run>()
    private var pendingWords = 0
    private var ime: WeakReference<LatinIME>? = null
    private var feeding = false

    /** Personalized suggestions on and not incognito, read live. */
    private fun allowed(): Boolean = runCatching {
        val sv = Settings.getValues()
        sv.mUsePersonalizedDicts && !sv.mIncognitoModeEnabled
    }.getOrDefault(false)

    /** A dictation the user kept, as tokens ([com.aniket.voicebubble.Corrections.finalTokens]). Main thread. */
    fun learnDictation(ime: LatinIME, tokens: List<String>) {
        if (!allowed()) return
        val runs = MynaTextRuns.runs(tokens.take(MAX_DICTATION_WORDS * 2))
        for (r in runs) MynaPhrases.learnRun(r.words)
        this.ime = WeakReference(ime)
        enqueue(runs)
    }

    /** Lines the user wrote (their own chat messages): each line is tokenized and fed. Any thread. */
    fun learnLines(lines: List<String>): Int {
        if (!allowed()) return 0
        val runs = ArrayList<MynaTextRuns.Run>()
        var words = 0
        for (line in lines) {
            for (r in MynaTextRuns.runs(MynaTextRuns.tokens(line))) {
                if (words + r.words.size > MAX_PENDING_WORDS) break
                runs.add(r)
                words += r.words.size
            }
        }
        main.post { enqueue(runs) }
        return words
    }

    /** The keyboard came up ([MynaLearn.onKeyboardShown]): waiting text can go in now. Main thread. */
    fun onKeyboardShown(ime: LatinIME) {
        this.ime = WeakReference(ime)
        feed()
    }

    private fun enqueue(runs: List<MynaTextRuns.Run>) {
        for (r in runs) {
            if (pendingWords + r.words.size > MAX_PENDING_WORDS) break
            pending.addLast(r)
            pendingWords += r.words.size
        }
        feed()
    }

    /** Main thread: takes a batch and feeds it on [worker]; the next batch follows when that one is done. */
    private fun feed() {
        if (feeding) return
        val target = ime?.get() ?: return
        if (pending.isEmpty()) return
        if (!allowed()) { pending.clear(); pendingWords = 0; return }
        val facilitator = target.mynaDictionaryFacilitator()
        val block = Settings.getValues().mBlockPotentiallyOffensive
        val batch = ArrayList<MynaTextRuns.Run>(BATCH_RUNS)
        while (batch.size < BATCH_RUNS && pending.isNotEmpty()) {
            val r = pending.removeFirst()
            pendingWords -= r.words.size
            batch.add(r)
        }
        feeding = true
        val gen = generation.get()
        worker.execute {
            val now = System.currentTimeMillis() / 1000
            val still = { gen == generation.get() && allowed() }
            runCatching {
                if (facilitator is DictionaryFacilitatorImpl)
                    facilitator.mynaAddRunsToUserHistory(batch.map { it.words to it.startsSentence }, now, block, still)
                else for (r in batch) {
                    if (!still()) break
                    facilitator.addToUserHistory(r.words.joinToString(" "), false,
                        if (r.startsSentence) NgramContext.BEGINNING_OF_SENTENCE else NgramContext.EMPTY_PREV_WORDS_INFO,
                        now, block)
                }
            }
            main.post { feeding = false; feed() }
        }
    }

    /** Nothing may be learned any more (personalization off): what waits is dropped, a batch being fed stops. Main thread. */
    fun clear() {
        generation.incrementAndGet()
        pending.clear()
        pendingWords = 0
    }
}

/**
 * Myna: text cut into runs of words for user history and phrases, free of Android (JVM tests). A run ends at any
 * punctuation mark (a sentence mark also starts a sentence) and at a word that must not be learned (a run of six or
 * more digits, anything with an @ or a slash: [MynaPhraseStore.isStorable]), which is dropped.
 */
object MynaTextRuns {
    class Run(val words: List<String>, val startsSentence: Boolean)

    private val LINKS = Regex("""(?i)\b(?:https?://|www\.)\S+|\S+@\S+\.\S+""")
    private val TOKEN = Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N}]*(?:['’-][\p{L}\p{M}\p{N}]+)*|[.,!?;:…]|\n""")
    private const val SENTENCE_END = ".!?…\n"

    /** Words and punctuation marks of [text], links and email addresses taken out (they end a run). */
    fun tokens(text: String): List<String> = TOKEN.findAll(LINKS.replace(text, " , ")).map { it.value }.toList()

    /** Runs of [tokens] (words and marks, as [tokens] or Corrections.finalTokens give them). */
    fun runs(tokens: List<String>): List<Run> {
        val out = ArrayList<Run>()
        var words = ArrayList<String>()
        var sentenceStart = tokens.firstOrNull { it[0].isLetterOrDigit() }?.let { it[0].isUpperCase() } ?: true
        var runStartsSentence = sentenceStart
        fun end(next: Boolean) {
            if (words.isNotEmpty()) out.add(Run(words, runStartsSentence))
            words = ArrayList()
            runStartsSentence = next
        }
        for (t in tokens) {
            if (t.isEmpty()) continue
            if (t[0].isLetterOrDigit()) {
                if (!MynaPhraseStore.isStorable(t)) { end(false); continue }
                if (words.isEmpty()) runStartsSentence = sentenceStart
                words.add(t)
                sentenceStart = false
            } else {
                sentenceStart = t[0] in SENTENCE_END
                end(sentenceStart)
            }
        }
        end(false)
        return out
    }
}
