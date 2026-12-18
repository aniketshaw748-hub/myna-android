// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import helium314.keyboard.latin.suggestions.MynaMemeStrip
import helium314.keyboard.latin.suggestions.MynaTone
import helium314.keyboard.latin.suggestions.MynaTone.Tone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Myna 2.6.1: the Meme Finder's two-level mood taxonomy, its ranking and the list it gives (pure). */
class MynaMemeMoodsTest {
    private val m = MynaMemeMoods
    private fun t(s: String) = MynaMemeAngles.tokens(s)
    private fun scores(s: String, probs: Map<Tone, Float>? = null) = m.scores(t(s), probs)

    // ---------------------------------------------------------------- the taxonomy is a tree

    @Test fun everySubcategoryHasExactlyOneParent() {
        val ids = m.CATEGORIES.flatMap { c -> c.subs.map { it.id } }
        assertEquals(ids.size, ids.toSet().size, "a subcategory under two categories: ${ids.groupBy { it }.filter { it.value.size > 1 }.keys}")
        assertEquals(ids.toSet(), m.PARENT.keys)
        assertEquals(m.CATEGORIES.size, m.CATEGORIES.map { it.id }.toSet().size)
        assertEquals(12, m.CATEGORIES.size)
        assertEquals(48, m.SUBS.size)
        for (c in m.CATEGORIES) assertTrue(c.subs.size in 3..5, "${c.id} has ${c.subs.size} subcategories")
        for (s in m.SUBS) {
            assertTrue(s.phrases.size in 1..6, "${s.id}: ${s.phrases.size} phrases")
            assertTrue(s.desi.isNotEmpty() || s.global.isNotEmpty())
            assertTrue(s.words.isNotEmpty(), "${s.id} has no lexicon")
            assertTrue(s.links.isNotEmpty(), "${s.id} is linked to no classifier class")
        }
    }

    @Test fun noPhraseOrLexiconEntryBelongsToTwoSubcategories() {
        fun norm(x: String) = t(x).joinToString(" ")
        val owners = HashMap<String, MutableSet<String>>()
        for (s in m.SUBS) for (e in s.phrases + s.words + s.weak) owners.getOrPut(norm(e)) { HashSet() }.add(s.id)
        val twice = owners.filter { it.value.size > 1 && it.key !in m.SHARED }
        assertTrue(twice.isEmpty(), "entries in two subcategories: $twice")
    }

    @Test fun noPhraseIsDevanagariOrInTwoSubcategories() {
        val all = m.SUBS.flatMap { s -> s.phrases.map { it to s.id } }
        for ((p, id) in all) {
            assertTrue(p.none { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.DEVANAGARI }, "$id: '$p' is Devanagari")
            assertTrue(p == p.trim() && p.isNotEmpty() && p.length <= MynaGifFormats.MAX_QUERY_CHARS, "$id: '$p'")
        }
        val twice = all.groupBy { it.first }.filter { (_, v) -> v.map { it.second }.toSet().size > 1 }
        assertTrue(twice.isEmpty(), "phrases in two subcategories: ${twice.keys}")
        // no generic filler word on a phrase (it hijacks KLIPY's title match: research/gif-providers-2.md, section 7)
        assertTrue(all.none { (p, _) -> p.startsWith("bollywood ") && p != "bollywood reaction" })
    }

    @Test fun hinglishOrEnglishChoosesWhichLaneComesFirst() {
        assertTrue(m.hinglish(t("tu toh bhai sahi banda h")))
        assertTrue(m.hinglish(t("bhai phir se late ho gaya, great")))
        assertFalse(m.hinglish(t("you are a legend, well played")))
        assertFalse(m.hinglish(t("so proud of you")))
        val sc = scores("tu toh bhai sahi banda h")
        assertEquals(listOf("bhai ko salaam", "respect bro"), m.sections("respect", sc, desiFirst = true).first().lanes.take(2).map { it.words })
        assertEquals(listOf("respect bro", "bhai ko salaam"), m.sections("respect", sc, desiFirst = false).first().lanes.take(2).map { it.words })
        assertEquals("bhai ko salaam", m.bestPhrase(t("tu toh bhai sahi banda h"), null)?.second)
        assertEquals("absolute legend", m.bestPhrase(t("you are a legend"), null)?.second)
    }

    @Test fun aTextMemesLaneForTheBestDesiPhrase() {
        val sc = scores("tu toh bhai sahi banda h")
        val memes = m.sections("respect", sc).filter { it.kind == MynaMemeMoods.Kind.MEMES }
        assertEquals(1, memes.size)
        assertEquals(MynaMemeAngles.Source.MEMES, memes[0].lanes.single().source)
        assertEquals("bhai ko salaam", memes[0].lanes.single().words)
        // its own request key: never the GIF lane's answer
        assertTrue(MynaMemeLaneLoader.keyOf(memes[0].lanes.single()) != MynaMemeLaneLoader.keyOf(MynaMemeAngles.Angle("bhai ko salaam", MynaMemeAngles.Source.MOOD)))
        assertTrue(m.sections(m.SAVED, sc).none { it.kind == MynaMemeMoods.Kind.MEMES })
    }

    @Test fun everySearchPhraseIsTableVocabulary() {
        val vocab = MynaMemeAngles.vocabulary()
        for (s in m.SUBS) for (p in s.phrases) for (w in p.split(' ')) assertTrue(w in vocab, "'$w' of ${s.id}")
    }

    // ---------------------------------------------------------------- chat lines: top-level mood and first subcategory

    /** (line, expected top-level mood, expected first subcategory) as a native Hinglish speaker reads them. */
    private val lines = listOf(
        Triple("tu toh bhai sahi banda h", "respect", "respect"),
        Triple("i love you jaan", "love", "romantic"),
        Triple("love you mom", "love", "romantic"),
        Triple("thanks bhai", "replies", "thanks"),
        Triple("hahaha pagal hai tu", "funny", "laugh"),
        Triple("happy birthday bhai", "celebrate", "birthday"),
        Triple("congrats on the placement yaar", "celebrate", "congrats"),
        Triple("kya baat hai bhai, kya khel gaya", "respect", "well_played"),
        Triple("omg sach mein??", "shock", "wait_what"),
        Triple("yaar bahut thak gaya aaj", "daily", "tired"),
        Triple("bhook lagi hai, biryani khane chalein?", "daily", "hungry"),
        Triple("kal exam hai aur kuch nahi padha", "daily", "exam_work"),
        Triple("sorry yaar, galti ho gayi", "replies", "sorry"),
        Triple("ok done, kal milte", "replies", "yes_ok"),
        Triple("nahi yaar, rehne de", "replies", "no"),
        Triple("haan bilkul, done", "replies", "yes_ok"),
        Triple("nahi yaar, mat kar", "replies", "no"),
        Triple("thik hai, chalo", "replies", "yes_ok"),
        Triple("bro you are a legend", "respect", "legend"),
        Triple("salute hai bhai tujhe", "respect", "respect"),
        Triple("proud of you yaar", "respect", "proud"),
        Triple("miss you yaar, kab miloge", "love", "miss_you"),
        Triple("dil toot gaya yaar", "sad", "heartbreak"),
        Triple("aaj bahut sad feel ho raha hai", "sad", "crying"),
        Triple("itna gussa aa raha hai", "angry", "rage"),
        Triple("uff kitni baar bolu", "angry", "annoyed"),
        Triple("bas kar bhai, pak gaya", "angry", "fed_up"),
        Triple("kya bol raha hai, samjha nahi", "shock", "wait_what"),
        Triple("abey chup kar nautanki", "funny", "teasing"),
        Triple("this is so cringe yaar", "awkward", "cringe"),
        Triple("bhai kya savage reply tha", "funny", "savage"),
        Triple("oh great, another monday", "sarcasm", "wow_great"),
        Triple("haan haan whatever", "sarcasm", "eye_roll"),
        Triple("party tonight! lets go", "celebrate", "lets_go"),
        Triple("we won the match bhai", "celebrate", "lets_go"),
        Triple("india haar gaye yaar", "desi", "cricket"),
        Triple("kal se diet, aaj biryani", "daily", "hungry"),
        Triple("paise khatam, udhaar de de", "daily", "broke"),
        Triple("office mein meeting pe meeting", "daily", "exam_work"),
        Triple("bhai kab aayega, kab se wait kar raha", "daily", "late"),
        Triple("itna awkward tha yaar", "awkward", "cringe"),
        Triple("bahut sharam aa gayi", "awkward", "cringe"),
        Triple("babu rao wala scene ho gaya", "desi", "hera_pheri"),
        Triple("rasode mein kaun tha", "desi", "tv_drama"),
        Triple("hmm sochta hu", "shock", "confused"),
        Triple("phew bach gaya", "celebrate", "lets_go"),
        Triple("aww kitna cute hai", "love", "wholesome"),
        Triple("jhappi de de yaar", "love", "hug"),
        Triple("get well soon yaar, take care", "love", "comfort"),
        Triple("you nailed it bro", "respect", "well_played"),
        Triple("dar lag raha hai yaar", "shock", "scared"),
        Triple("neend aa rahi hai yaar", "daily", "tired"),
        Triple("pata nahi yaar", "awkward", "shrug"),
        Triple("oops galti se bhej diya", "awkward", "oops"),
    )

    @Test fun chatLinesResolveToTheirMoodAndFirstSubcategory() {
        assertTrue(lines.size >= 41)
        val wrong = lines.mapNotNull { (line, cat, sub) ->
            val sc = scores(line)
            val got = m.selectedFor(sc)
            val first = m.orderedSubs(got, sc).firstOrNull()?.id
            if (got == cat && first == sub) null else "\"$line\": $got/$first, expected $cat/$sub"
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    @Test fun sahiBandaIsRespectNotRomanticLoveEvenWhenTheModelSaysAffectionate() {
        val probs = mapOf(Tone.AFFECTIONATE to 0.7f, Tone.GRATEFUL to 0.1f, Tone.JOKING to 0.1f, Tone.NEUTRAL to 0.1f)
        for (p in listOf(null, probs)) {
            val sc = scores("tu toh bhai sahi banda h", p)
            assertEquals("respect", m.selectedFor(sc))
            assertEquals(listOf("respect", "bro_love"), m.orderedSubs("respect", sc).take(2).map { it.id })
            assertEquals("bhai ko salaam", m.bestPhrase(t("tu toh bhai sahi banda h"), p)?.second)
        }
    }

    @Test fun lateAgainWithGreatIsLateFirstAndSarcasmDetected() {
        val probs = mapOf(Tone.SARCASTIC to 0.8f, Tone.ANNOYED to 0.15f)
        val sc = scores("bhai phir se late ho gaya, great", probs)
        val det = m.detectedCategories(sc)
        assertEquals("daily", det.first())
        assertTrue("sarcasm" in det, "$det")
        assertEquals("late", m.orderedSubs("daily", sc).first().id)
        val seed = m.topicSeed(t("bhai phir se late ho gaya, great"))
        assertEquals(listOf("late again"), seed.map { it.words })
        assertEquals(listOf("late again", "late ho gaya", "waiting skeleton", "waiting"), m.sections("daily", sc, seed = seed).first().lanes.map { it.words })
    }

    @Test fun theModelAloneRanksSubcategoriesWithoutLexiconHits() {
        val sc = m.scores(t("ye dekh"), mapOf(Tone.CELEBRATING to 0.9f))
        assertEquals("celebrate", m.selectedFor(sc))
        assertEquals("party", m.orderedSubs("celebrate", sc).first().id)
        assertTrue(m.scores(t("ye dekh"), null).isEmpty())
    }

    @Test fun rulesScoresAreNormalisedAndSensitiveGivesNothing() {
        val scores = FloatArray(Tone.entries.size).also { it[Tone.SAD.ordinal] = 3f; it[Tone.ANNOYED.ordinal] = 1f }
        val rules = MynaTone.Result(Tone.SAD, 0.8f, 4, emptySet(), scores)
        val p = m.classProbs(rules)!!
        assertEquals(0.75f, p.getValue(Tone.SAD), 1e-4f)
        assertEquals(null, m.classProbs(MynaTone.Result(Tone.SAD, 0.8f, 4, emptySet(), scores, sensitive = true)))
        assertEquals(null, m.classProbs(MynaTone.NEUTRAL_RESULT))
    }

    // ---------------------------------------------------------------- the drop-down and the list

    @Test fun theDropDownPutsTheDetectedMoodsOnTop() {
        val sc = scores("bhai phir se late ho gaya, great")
        val (detected, all) = m.menu(sc)
        assertEquals("daily", detected.first())
        assertTrue(detected.size in 1..m.MAX_DETECTED)
        assertEquals(m.MENU_ORDER, all)
        assertEquals(listOf("respect", "love", "funny", "sarcasm", "angry", "sad", "shock", "celebrate", "replies", "daily",
            "awkward", "desi", m.SAVED, m.TRENDING), m.MENU_ORDER)
        val (none, _) = m.menu(emptyMap())
        assertTrue(none.isEmpty())
        assertEquals(m.SAVED, m.selectedFor(emptyMap()))
        assertEquals(5, m.count("respect"))
        assertEquals(null, m.count(m.SAVED))
    }

    @Test fun aMoodShowsAllItsSubcategoriesThenSimilarMoods() {
        val sc = scores("tu toh bhai sahi banda h")
        val sections = m.sections("respect", sc)
        val subs = sections.filter { it.kind == MynaMemeMoods.Kind.SUB }
        assertEquals(m.CATEGORY_BY_ID.getValue("respect").subs.size, subs.size)
        assertEquals(listOf("respect", "bro_love"), subs.take(2).map { it.key })
        // a desi and a global search each (desi first), the best one a third
        assertEquals(listOf("bhai ko salaam", "respect bro", "salute"), subs.first().lanes.map { it.words })
        assertTrue(subs.drop(1).all { s -> s.lanes.size == m.SUB_BY_ID.getValue(s.key).lanePhrases(true).size })
        assertEquals(listOf("bhai bhai", "bro hug"), subs[1].lanes.map { it.words })
        val similar = sections.filter { it.kind == MynaMemeMoods.Kind.SIMILAR }
        assertTrue(similar.size in 2..3)
        assertTrue(similar.all { it.opens != null && it.opens != "respect" && it.label.startsWith(m.label(it.opens!!) + " · ") })
        // every GIF lane is a distinct search (the text memes lane searches another kind of result)
        val words = sections.filter { it.kind != MynaMemeMoods.Kind.MEMES }.flatMap { it.lanes }.map { it.words }
        assertEquals(words.size, words.toSet().size)
    }

    @Test fun theEmptyBoxShowsSavedThenTrendingThenSimilar() {
        val s = m.sections(m.SAVED, emptyMap(), hasFavourites = true, hasRecent = true)
        assertEquals(listOf("fav", "recent", "trending"), s.take(3).map { it.key })
        assertTrue(s.drop(3).all { it.kind == MynaMemeMoods.Kind.SIMILAR })
        assertEquals(listOf("trending"), m.sections(m.SAVED, emptyMap()).take(1).map { it.key })
    }

    @Test fun theStripsOfferUsesTheBestSubcategory() {
        val tokens = t("tu toh bhai sahi banda h")
        val rules = MynaTone.Result(Tone.AFFECTIONATE, 0.8f, 6, emptySet(),
            FloatArray(Tone.entries.size).also { it[Tone.AFFECTIONATE.ordinal] = 2f })
        val angles = MynaMemeStrip.withMemeMood(MynaMemeAngles.derive(tokens, Tone.AFFECTIONATE, emptyList()), tokens, rules, Tone.AFFECTIONATE)
        assertEquals("bhai ko salaam", angles.first().words)
        val c = MynaMemeStrip.candidate(emptyList(), rules, tokens, emptyList())
        assertEquals("bhai ko salaam", c?.angle?.words)
        // a topic search stays first
        val late = t("bhai phir se late ho gaya, great")
        val sarc = MynaTone.Result(Tone.SARCASTIC, 0.8f, 7, emptySet(), FloatArray(Tone.entries.size).also { it[Tone.SARCASTIC.ordinal] = 2f })
        assertEquals("late again", MynaMemeStrip.withMemeMood(MynaMemeAngles.derive(late, Tone.SARCASTIC, emptyList()), late, sarc, Tone.SARCASTIC).first().words)
    }

    @Test fun typedWordsNeverReachASearch() {
        val line = "kabir mehrotra 4521 tu toh bhai sahi banda h" // an invented name and number
        val sc = scores(line)
        val vocab = MynaMemeAngles.vocabulary()
        for (sel in m.MENU_ORDER) for (s in m.sections(sel, sc, listOf("bollywood"), true, true))
            for (a in s.lanes) for (w in a.words.split(' ').filter { it.isNotEmpty() }) assertTrue(w in vocab, "'$w' in ${a.words}")
        assertTrue(sc.keys.all { it in m.SUB_BY_ID }) // the session keeps table ids only
    }
}
