// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import com.aniket.voicebubble.MoodUpdate
import helium314.keyboard.keyboard.emoji.MynaMemeAngles
import helium314.keyboard.latin.suggestions.MynaTone.Tone
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.math.exp

/**
 * Myna: the mood model's wrapper (MynaMood) without the native library: a fake engine stands in for it. Model ready vs
 * not, the rules as the fallback, the calibrated thresholds (pinned to the bundled config.json), the sensitive-topic
 * guard, the class table (pinned to class_phrases.json), search words from the tables only, caching and unloading,
 * and the 50 golden answers of the model (their logits) through the Kotlin side. Robolectric for org.json.
 */
@RunWith(RobolectricTestRunner::class)
class MynaMoodTest {
    private fun file(path: String): File = listOf(File(path), File("app/$path"), File("../$path"), File(path.removePrefix("../")))
        .first { it.isFile }
    private val moodDir = "../myna/src/main/assets/mood-v1"
    private val lex by lazy { MynaTone.Lexicon.parse(file("src/main/assets/myna/tone_lexicon.txt").readLines().asSequence()) }
    private val config by lazy { JSONObject(file("$moodDir/config.json").readText()) }
    private val guardList by lazy { MynaMood.parseGuard(file("$moodDir/sensitive_guard.txt").readLines().asSequence()) }

    /** A stand-in for the native model: answers from [answers] (by text), counts the calls. */
    private class FakeEngine(val installed: Boolean = true, val answers: (String) -> FloatArray?) : MynaMood.Engine {
        var opens = 0; var reads = 0; var closes = 0
        override var loaded = false
        override fun installed() = installed
        override fun open(): Boolean { opens++; loaded = true; return true }
        override fun read(text: String): FloatArray? { reads++; return answers(text) }
        override fun close() { closes++; loaded = false }
    }

    private fun probs(mood: Tone, p: Float, meme: Float): FloatArray {
        val rest = (1f - p) / 9f
        return FloatArray(11) { i -> when { i == 10 -> meme; i == mood.ordinal -> p; else -> rest } }
    }

    private fun use(engine: FakeEngine?) {
        MynaMood.resetForTest(engine)
        MynaMood.runner = { it.run() }
        MynaMood.autoUnload = false
    }

    @Before fun setUp() { use(null) }
    @After fun tearDown() { MynaMood.resetForTest(null) }

    // ---------------------------------------------------------------- thresholds and tables match the shipped files

    @Test fun thresholdsAreTheShippedOnes() {
        assertEquals(config.getDouble("sarcasm_min_prob").toFloat(), MynaMood.SARCASM_MIN_PROB)
        assertEquals(config.getDouble("offer_threshold").toFloat(), MynaMood.OFFER_THRESHOLD)
        assertEquals(MynaMood.OFFER_THRESHOLD, MynaStripTiming.MODEL_MEME_MIN_CONFIDENCE)
        val classes = config.getJSONArray("classes")
        assertEquals(Tone.entries.map { it.name.lowercase() }, (0 until classes.length()).map { classes.getString(it) })
    }

    @Test fun classTableIsTheShippedOne() {
        val json = JSONObject(file("$moodDir/class_phrases.json").readText())
        for (t in Tone.entries) {
            val a = json.getJSONArray(t.name.lowercase())
            assertEquals(t.name, (0 until a.length()).map { a.getString(it) }, MynaMemeAngles.CLASS_PHRASES.getValue(t))
        }
    }

    // ---------------------------------------------------------------- model ready vs not

    @Test fun withoutTheModelTheRulesAnswerExactlyAsBefore() {
        val s = "oh great, another monday meeting. "
        val rules = MynaTone.classify(s, lex)
        for (r in listOf(MynaMood.classify(s, lex, useModel = true), MynaMood.classify(s, lex, useModel = false))) {
            assertEquals(rules.tone, r.tone); assertEquals(rules.confidence, r.confidence); assertFalse(r.fromModel)
        }
        use(FakeEngine(installed = false) { probs(Tone.JOKING, 0.9f, 0.9f) })
        assertFalse(MynaMood.classify(s, lex, true).fromModel)
        // switched off: the rules, no reading, no guard
        val e = FakeEngine { probs(Tone.JOKING, 0.9f, 0.9f) }
        use(e)
        assertFalse(MynaMood.classify("my dad is in hospital lol ", lex, useModel = false).let { it.fromModel || it.sensitive })
        assertEquals(0, e.reads)
    }

    @Test fun theModelReadsTheSentenceAsPeopleTypeIt() {
        assertEquals("the fest was epic, best night of the year", MynaMood.forModel("The fest was epic, best night of the year, "))
        assertEquals("proud of you mom", MynaMood.forModel("Proud of you mom. "))
        assertEquals("the train is 9 hours late?!", MynaMood.forModel("The train is 9 hours late?! "))
        assertEquals("just when you think it can't get worse...", MynaMood.forModel("Just when you think it can't get worse... "))
        assertEquals("OMG the results are out", MynaMood.forModel("OMG the results are out, "))
        assertEquals("i am so happy", MynaMood.forModel("I am so happy; "))
        assertEquals("wah bhai, late again", MynaMood.forModel("wah bhai, late again"))
        assertEquals("", MynaMood.forModel(" , "))
        // what the engine is given
        val seen = mutableListOf<String>()
        use(FakeEngine { seen.add(it); probs(Tone.CELEBRATING, 0.9f, 0.6f) })
        MynaMood.classify("The fest was epic, best night of the year, ", lex, true)
        assertEquals(listOf("the fest was epic, best night of the year"), seen)
    }

    @Test fun theModelAnswersAtAPauseAndTheRulesMeanwhile() {
        val e = FakeEngine { probs(Tone.JOKING, 0.92f, 0.8f) }
        use(e)
        var answered: String? = null
        MynaMood.onAnswer = { answered = it }
        // a half-typed word: no reading yet
        assertFalse(MynaMood.classify("bhai tu toh pagal ha", lex, true).fromModel)
        assertEquals(0, e.reads)
        // after the word: read once (here at once; on the phone on the mood thread), then the model's answer
        val s = "bhai tu toh pagal hai "
        val first = MynaMood.classify(s, lex, true)
        assertFalse("the update that asked still shows the rules' answer", first.fromModel)
        assertEquals(s, answered)
        val second = MynaMood.classify(s, lex, true)
        assertTrue(second.fromModel)
        assertEquals(Tone.JOKING, second.tone)
        assertEquals(0.92f, second.confidence, 1e-6f)
        assertEquals(0.8f, second.meme, 1e-6f)
        MynaMood.classify(s, lex, true)
        assertEquals("cached per sentence: read once", 1, e.reads)
    }

    @Test fun messagesTheModelWasNotTrainedForGetTheRules() {
        val e = FakeEngine { probs(Tone.SAD, 0.9f, 0.5f) }
        use(e)
        for (s in listOf("ok ", "नमस्ते दोस्त कैसे हो ", "😂😂😂 ", "")) assertFalse(s, MynaMood.classify(s, lex, true).fromModel)
        assertEquals(0, e.reads)
        assertTrue(MynaMood.eligible("kal milte hai"))
        assertTrue(MynaMood.eligible("Café déjà vu, lol"))
        assertFalse(MynaMood.eligible("नमस्ते दोस्त kaise"))
    }

    @Test fun sarcasmOnlyWhenQuiteSure() {
        val rules = MynaTone.classify("just when you think it can't get worse... ", lex)
        val p = FloatArray(11).also { it[Tone.SARCASTIC.ordinal] = 0.51f; it[Tone.SAD.ordinal] = 0.3f; it[Tone.NEUTRAL.ordinal] = 0.19f; it[10] = 0.39f }
        val r = MynaMood.result(p, rules, false)
        assertEquals("under 0.6 the second mood", Tone.SAD, r.tone)
        assertEquals(0.3f, r.confidence, 1e-6f)
        p[Tone.SARCASTIC.ordinal] = 0.6f; p[Tone.SAD.ordinal] = 0.21f
        assertEquals(Tone.SARCASTIC, MynaMood.result(p, rules, false).tone)
        assertEquals("evidence and words come from the rules", rules.words, r.words)
    }

    // ---------------------------------------------------------------- the guard

    @Test fun everyGuardLineBlocksMemeAndMoodEmoji() {
        assertTrue(guardList.size >= 60)
        for (line in guardList) {
            val s = "yaar $line, kya karein "
            assertTrue(line, MynaMood.sensitive(s, guardList))
            val model = MynaMood.result(probs(Tone.SAD, 0.9f, 0.95f), MynaTone.classify(s, lex), MynaMood.sensitive(s, guardList))
            assertNull("no meme for \"$line\"", MynaMemeStrip.candidate(listOf("happy birthday"), model, MynaMemeAngles.tokens(s), emptyList()))
            assertTrue(model.sensitive) // MynaEmojiSuggest shows no mood emoji, no GIF chip and no panel row for it
        }
        for (s in listOf("happy diwali bhai!! ", "the exam went great ", "kal party hai, aana zaroor ", "riposte", "illegal parking lol "))
            assertFalse(s, MynaMood.sensitive(s, guardList))
    }

    @Test fun everydayFirAndPassedAreNotSensitive() {
        // "fir" is Hinglish for "again" and a bare "passed" is mostly exams: both were taken off the list (2026-12-18).
        assertFalse("fir" in guardList)
        assertFalse("passed" in guardList)
        for (s in listOf("fir se late ho gaya, great ", "finally passed the driving test ", "passed the ball, he missed "))
            assertFalse(s, MynaMood.sensitive(s, guardList))
        assertTrue(MynaMood.sensitive("my grandmother passed away this morning ", guardList))
        assertTrue(MynaMood.sensitive("papa ki job chali gayi, ghar mein tension hai ", guardList))
    }

    @Test fun theGuardAlsoHoldsTheRulesAnswerWhileTheModelIsOn() {
        val e = FakeEngine { null } // the model is on but has not answered
        use(e)
        MynaMood.setGuardForTest(guardList)
        val s = "my grandmother passed away, cant stop crying "
        assertTrue(MynaMood.classify(s, lex, true).sensitive)
        assertFalse("the switch off: exactly as before", MynaMood.classify(s, lex, false).sensitive)
    }

    // ---------------------------------------------------------------- memes from the model

    @Test fun theModelsMemeNeedsItsOfferThresholdAndUsesTheClassTable() {
        val s = "wah bhai, 2 ghante late aur phir bhi sabse pehle khana chahiye "
        val rules = MynaTone.classify(s, lex)
        val tokens = MynaMemeAngles.tokens(s)
        assertNull(MynaMemeStrip.candidate(emptyList(), MynaMood.result(probs(Tone.SARCASTIC, 0.89f, 0.38f), rules, false), tokens, emptyList()))
        val c = MynaMemeStrip.candidate(emptyList(), MynaMood.result(probs(Tone.SARCASTIC, 0.89f, 0.71f), rules, false), tokens, emptyList())
        assertNotNull(c); c!!
        assertTrue(c.model)
        assertEquals(0.71f, c.confidence, 1e-6f)
        // topics in message order ("wah" is the "kya baat hai" topic); (2.6.1) the best meme mood, Sarcasm > Wow great, has
        // the same desi search "kya baat hai" for this Hinglish message, so it is not repeated; the class table's phrase last
        assertEquals(listOf("kya baat hai", "late", "slow clap"), (listOf(c.angle) + c.alternatives).map { it.words })
        // NEUTRAL with a high p(meme): the neutral row of the table
        val n = MynaMemeStrip.candidate(emptyList(), MynaMood.result(probs(Tone.NEUTRAL, 0.9f, 0.6f), rules, false),
            MynaMemeAngles.tokens("good morning everyone "), emptyList())
        assertEquals(listOf("good morning", "ok", "thumbs up"), (listOf(n!!.angle) + n.alternatives).map { it.words })
        // the strip's bar for the model: 0.39 (the rules' bar, 0.85, would refuse it)
        val m = MynaStripTiming.Moment(false, "chahiye", true, 12, 12, 3, memeKey = c.key, memeConfidence = 0.45f, memeModel = true)
        assertEquals(c.key, MynaStripTiming.decide(m, MynaStripTiming.History()).memeKey)
        assertNull(MynaStripTiming.decide(m.copy(memeModel = false), MynaStripTiming.History()).memeKey)
    }

    /** The privacy rule on the model's path: only table words, never a name, a number or a UPI id. */
    @Test fun theModelsSearchWordsAreOnlyTableWords() {
        val vocab = MynaMemeAngles.vocabulary()
        val secrets = listOf("rohan", "9876543210", "priya", "kabir", "4521", "sharma", "kavya", "98", "okbank", "zxqv")
        val messages = listOf("Rohan bhai 9876543210 pe call kar, late ho gaya lol", "Priya's birthday party at 7, happy birthday!",
            "kabir@okbank paisa bhej de yaar, broke hu", "My PIN is 4521 and the code is broken again lol",
            "Sharma ji ka beta exam me 98 laya", "kya baat hai Kavya, congrats!!", "zxqv zxqv zxqv")
        for (msg in messages) for (t in Tone.entries) {
            val tokens = MynaMemeAngles.tokens(msg)
            val triggers = tokens.takeLast(3).indices.map { tokens.takeLast(3).drop(it).joinToString(" ") }
            val tone = MynaMood.result(probs(t, 0.9f, 0.9f), MynaTone.classify(msg, lex), false)
            val c = MynaMemeStrip.candidate(triggers, tone, tokens, listOf("bollywood", "cricket")) ?: continue
            for (a in listOf(c.angle) + c.alternatives) {
                for (w in a.words.split(' ')) assertTrue("'$w' from \"$msg\" is not a table word", w in vocab)
                for (s in secrets) assertFalse("\"${a.words}\" holds '$s'", a.words.split(' ').contains(s))
            }
        }
    }

    // ---------------------------------------------------------------- memory

    @Test fun answersAreCachedBoundedAndGoWithTheModel() {
        val e = FakeEngine { probs(Tone.JOKING, 0.9f, 0.5f) }
        use(e)
        for (i in 0 until 40) MynaMood.request("sentence number $i lol ")
        assertEquals(40, e.reads)
        assertNull("the oldest went", MynaMood.cached("sentence number 0 lol "))
        assertNotNull(MynaMood.cached("sentence number 39 lol "))
        assertTrue(e.loaded)
        MynaMood.trim()
        assertEquals(1, e.closes)
        assertFalse(e.loaded)
        assertNull(MynaMood.cached("sentence number 39 lol "))
    }

    // ---------------------------------------------------------------- the 50 golden answers through the Kotlin side

    /** The model's logits for the 50 golden messages (the Rust port matches them, `cargo test`): class and offer here. */
    @Test fun goldenAnswersComeOutRight() {
        val lines = file("../myna/polish/tests/data/golden_50_w8.jsonl").readLines().filter { it.isNotBlank() }
        assertEquals(50, lines.size)
        val temperature = config.getDouble("temperature")
        var gated = 0
        for (line in lines) {
            val g = JSONObject(line)
            val z: JSONArray = g.getJSONArray("logits")
            val logits = DoubleArray(11) { z.getDouble(it) }
            val max = logits.take(10).max()
            val e = DoubleArray(10) { exp((logits[it] - max) / temperature) }
            val p = FloatArray(11) { if (it < 10) (e[it] / e.sum()).toFloat() else (1 / (1 + exp(-logits[10]))).toFloat() }
            val text = g.getString("text")
            val r = MynaMood.result(p, MynaTone.classify(text, lex), false)
            val top = Tone.entries[(0 until 10).maxBy { p[it] }]
            assertEquals(text, g.getString("class"), top.name.lowercase())
            assertEquals(text, g.getDouble("class_prob").toFloat(), p[top.ordinal], 2e-4f)
            if (r.tone != top) { gated++; assertEquals(Tone.SARCASTIC, top); assertTrue(p[top.ordinal] < MynaMood.SARCASM_MIN_PROB) }
            val offer = MynaMemeStrip.candidate(emptyList(), r, MynaMemeAngles.tokens(text), emptyList()) != null
            // golden "offer" is p(meme) >= 0.39; with a topic-less NEUTRAL, the class table still gives words
            assertEquals(text, g.getInt("offer") == 1, offer)
        }
        assertEquals("one golden message is sarcastic under 0.6", 1, gated)
    }

    // ---------------------------------------------------------------- the dormant over-the-air path

    @Test fun moodUpdatePlanFromAFakeManifest() {
        fun spec(name: String) = JSONObject().put("file", "mood/v2/$name").put("sha256", "a".repeat(64))
        val all = listOf("meme_mood_e5s_w8.npz", "tokenizer.json", "config.json", "class_phrases.json", "sensitive_guard.txt")
        fun manifest(version: Int, names: List<String>) =
            JSONObject().put("mood_version", version).put("mood_files", JSONObject().also { o -> names.forEach { o.put(it, spec(it)) } })
        assertFalse("dormant until the owner publishes", MoodUpdate.ENABLED)
        assertNull("no mood keys: nothing", MoodUpdate.plan(JSONObject().put("model_version", 6), 0))
        assertNull("not newer than the bundled model", MoodUpdate.plan(manifest(1, all), 0))
        assertNull("not newer than the downloaded one", MoodUpdate.plan(manifest(2, all), 2))
        assertNull("a partial set is never installed", MoodUpdate.plan(manifest(2, all.drop(1)), 0))
        val plan = MoodUpdate.plan(manifest(2, all), 1)!!
        assertEquals(2, plan.version)
        assertEquals(all.toSet(), plan.files.map { it.name }.toSet())
        assertEquals("mood/v2/tokenizer.json", plan.files.first { it.name == "tokenizer.json" }.path)
        val bad = manifest(2, all).also { it.getJSONObject("mood_files").put("../evil.so", spec("x")) }
        assertNull("a file name with a folder is refused", MoodUpdate.plan(bad, 1))
        val noSha = manifest(2, all).also { it.getJSONObject("mood_files").getJSONObject("config.json").remove("sha256") }
        assertNull("an unchecked file is refused", MoodUpdate.plan(noSha, 1))
    }
}
