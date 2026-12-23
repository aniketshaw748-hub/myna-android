// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.Suggest
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Random
import kotlin.math.pow

/**
 * Myna, debug builds only: runs typed words through the REAL suggestion engine (native dictionaries, touch model, all of
 * Suggest's rules) and writes what a space would have committed. The older benches (design/gboard-parity/bench) model
 * the engine in Python and only know letters replaced by a neighbour.
 *
 * `files/bench_in.jsonl`, one word per line: {"p": [previous words, oldest first], "t": typed, "i": the letter meant at
 * each typed position ("_" = none)}. A tap lands on the typed key, leaning towards the key that was meant.
 * `files/bench_out.jsonl`: one line per word with the committed word for each confidence asked for.
 *
 *     adb shell am broadcast -n com.aniket.voicebubble/helium314.keyboard.latin.MynaTypingBench --es conf 0.30,0.45
 *
 * The keyboard must be on screen (its key positions are used).
 */
class MynaTypingBench : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val confs = (intent.getStringExtra("conf") ?: "0.30").split(',').map { it.toDouble() }
        Thread({
            // --ez aim false: the same taps with aim assist off (the switch is put back after)
            val prefs = app.prefs()
            val had = prefs.getBoolean(Settings.PREF_MYNA_AIM_ASSIST, true)
            val aim = intent.getBooleanExtra("aim", had)
            if (intent.hasExtra("hinglish")) android.os.Handler(app.mainLooper).post { com.aniket.voicebubble.Keyboard.link?.hinglish = intent.getBooleanExtra("hinglish", true) }
            if (intent.hasExtra("hinglish")) Thread.sleep(6000)
            try { if (aim != had) { prefs.edit().putBoolean(Settings.PREF_MYNA_AIM_ASSIST, aim).commit(); Thread.sleep(1500) }
                Log.i(TAG, "aim assist ${Settings.getValues().mMynaAimAssist}")
                run(app, confs)
                if (aim != had) prefs.edit().putBoolean(Settings.PREF_MYNA_AIM_ASSIST, had).commit() } catch (t: Throwable) { Log.e(TAG, "bench failed", t) } // no goAsync: the system ends a broadcast that runs for 10 s; the keyboard keeps the process alive
        }, "MynaBench").start()
    }

    private fun run(c: Context, confs: List<Double>) {
        val keyboard = KeyboardSwitcher.getInstance().keyboard ?: run { Log.e(TAG, "no keyboard on screen"); return }
        val ime = KeyboardSwitcher::class.java.getDeclaredField("latinIME").apply { isAccessible = true }
            .get(KeyboardSwitcher.getInstance()) as LatinIME
        val facilitator = ime.mInputLogic.javaClass.getDeclaredField("mDictionaryFacilitator").apply { isAccessible = true }
            .get(ime.mInputLogic) as DictionaryFacilitator
        val suggest = Suggest(facilitator)
        val sv = Settings.getValues()
        val learn = File(c.filesDir, "bench_learn.txt")
        if (learn.isFile) { // words typed and kept, as a user would leave them: once per line
            learn.readLines().filter { it.isNotBlank() }.forEach {
                facilitator.addToUserHistory(it.trim(), false, NgramContext.EMPTY_PREV_WORDS_INFO, System.currentTimeMillis() / 1000, false)
                Thread.sleep(20)
            }
            learn.delete()
            Log.i(TAG, "bench learned"); return
        }
        val random = Random(11)
        val out = File(c.filesDir, "bench_out.jsonl").bufferedWriter()
        var n = 0
        val start = System.currentTimeMillis()
        File(c.filesDir, "bench_in.jsonl").forEachLine { line ->
            val o = JSONObject(line)
            val typed = o.getString("t")
            val meant = o.getString("i")
            val composer = WordComposer()
            typed.forEachIndexed { i, ch -> press(composer, keyboard, ch, meant.getOrElse(i) { '_' }, random) }
            val r = JSONObject().put("id", n)
            val words = JSONArray()
            var strip: SuggestedWords? = null
            for (conf in confs) {
                suggest.setAutoCorrectionThreshold(0.5f - 0.5f * conf.pow(0.33).toFloat())
                val s = suggest.getSuggestedWords(composer.copy(), null, context(o.getJSONArray("p")), keyboard,
                    sv.mSettingsValuesForSuggestion, true, InputStyle.TYPING, 0)
                words.put(if (s.willAutoCorrect) s.getWord(SuggestedWords.INDEX_OF_AUTO_CORRECTION) else typed)
                strip = s
            }
            r.put("out", words)
            // everything the decision could look at: the engine's candidates with score, dictionary, frequency, normalized score
            val raw = facilitator.getSuggestionResults(composer.composedDataSnapshot, context(o.getJSONArray("p")), keyboard,
                sv.mSettingsValuesForSuggestion, 0, InputStyle.TYPING)
            r.put("c", JSONArray().also { a -> raw.take(6).forEach { a.put(JSONArray().put(it.word).put(it.score).put(it.sourceDict.mDictType)
                .put(it.sourceDict.mLocale?.language ?: "").put(facilitator.mynaMainFrequency(it.word)).put(it.isExactMatch)
                .put(com.android.inputmethod.latin.utils.BinaryDictionaryUtils.calcNormalizedScore(typed, it.word, it.score).toDouble())) } })
            r.put("v", facilitator.isWordInAnyLanguageAnyCase(typed))
            r.put("strip", JSONArray().also { a -> strip?.let { s -> for (i in 0 until minOf(5, s.size)) a.put(s.getWord(i) + "/" + s.getInfo(i).sourceDict.mDictType ) } })
            out.write(r.toString()); out.newLine()
            n++
        }
        out.close()
        Log.i(TAG, "bench done: $n words in ${System.currentTimeMillis() - start} ms")
    }

    private fun press(composer: WordComposer, keyboard: Keyboard, typed: Char, meant: Char, random: Random) {
        val key = keyboard.getKey(typed.lowercaseChar().code)
        var x = NO_POSITION; var y = NO_POSITION
        if (key != null) {
            val cx = key.x + key.width / 2f; val cy = key.y + key.height / 2f
            val m = if (meant == '_') null else keyboard.getKey(meant.lowercaseChar().code)
            // a slip lands just past the border (0.55 to 0.75 of the way back from the wrong key's centre)
            val lean = if (m == null || m === key) 0f else 0.30f + 0.15f * random.nextFloat()
            val mx = m?.let { it.x + it.width / 2f } ?: cx; val my = m?.let { it.y + it.height / 2f } ?: cy
            x = (cx + (mx - cx) * lean + random.nextGaussian().toFloat() * key.width * 0.14f).coerceIn(key.x + 1f, key.x + key.width - 1f).toInt()
            y = (cy + (my - cy) * lean + random.nextGaussian().toFloat() * key.height * 0.14f).coerceIn(key.y + 1f, key.y + key.height - 1f).toInt()
        }
        composer.applyProcessedEvent(composer.processEvent(Event.createSoftwareKeypressEvent(typed.code, 0, 0, x, y, false)))
    }

    private fun context(previous: JSONArray): NgramContext {
        if (previous.length() == 0) return NgramContext.BEGINNING_OF_SENTENCE
        val infos = (previous.length() - 1 downTo 0).map { NgramContext.WordInfo(previous.getString(it)) }
        return NgramContext(*infos.toTypedArray())
    }

    private companion object {
        const val TAG = "MynaTypingBench"
        const val NO_POSITION = -1
    }
}
