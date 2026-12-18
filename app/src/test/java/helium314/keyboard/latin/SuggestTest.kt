// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.latin.common.ComposedData
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.InputPointers
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.dictionary.MynaNames
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion
import helium314.keyboard.latin.suggestions.MynaAimAssist
import helium314.keyboard.latin.suggestions.MynaCarefulAutocorrect
import helium314.keyboard.latin.suggestions.MynaContractions
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWordInfo.Companion.KIND_FLAG_APPROPRIATE_FOR_AUTO_CORRECTION
import helium314.keyboard.latin.suggestions.SuggestedWordInfo.Companion.KIND_SHORTCUT
import helium314.keyboard.latin.suggestions.SuggestedWordInfo.Companion.KIND_WHITELIST
import helium314.keyboard.latin.suggestions.SuggestionResults
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLog
import java.util.*
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@Suppress("NonAsciiCharacters")
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowBinaryDictionaryUtils::class,
    ShadowFacilitator::class,
])
class SuggestTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val suggest get() = latinIME.mInputLogic.mSuggest

    private val confidenceModest = 0.24f
    private val confidenceAggressive = 0.65f
    private val confidenceVeryAggressive = 0.9f

    init {
        ShadowLog.setupLogging()
        ShadowLog.stream = System.out
    }

    @BeforeTest fun reset() {
        latinIME.prefs().edit { clear() }
        currentTypingLocale = Locale.ENGLISH
        tapTypingSuggestions = suggestionResults(emptyList())
        glideTypingSuggestions = suggestionResults(emptyList())
        nextWordSuggestions = suggestionResults(emptyList())
        wordsInAnyCase = setOf()
        enabledLanguages = setOf("en")
        contextLanguage = null
        bundledHinglish = setOf()
        frequencies = mapOf()
    }

    @Test fun `'on' to 'in' if 'in' was used before in this context`() {
        val locale = Locale.ENGLISH
        val result = shouldBeAutoCorrected(
            "on",
            listOf(suggestion("on", 1800000, locale), suggestion("in", 600000, locale)),
            suggestion("in", 240, locale),
            null, // never typed "on" in this context
            locale,
            confidenceModest
        )
        assert(!result.last()) // should not be corrected
        // not corrected because first suggestion score is too low
    }

    @Test fun `'ill' to 'I'll' if 'ill' not used before in this context, and I'll is whitelisted`() {
        val locale = Locale.ENGLISH
        val result = shouldBeAutoCorrected(
            "ill",
            listOf(suggestion("I'll", Int.MAX_VALUE, locale), suggestion("ill", 1500000, locale)),
            null,
            null,
            locale,
            confidenceModest
        )
        assert(result.last()) // should be corrected
        // correction because both empty scores are 0, which should be fine (next check is comparing empty scores)
    }

    // Myna: a word the user taught (undid its autocorrect, or kept it twice) is never autocorrected away
    @Test fun `protected word is not autocorrected, and is again once forgotten`() {
        val locale = Locale.ENGLISH
        val case = {
            shouldBeAutoCorrected(
                "ill",
                listOf(suggestion("I'll", Int.MAX_VALUE, locale), suggestion("ill", 1500000, locale)),
                suggestion("I'll", 200, locale),
                suggestion("ill", 200, locale),
                locale,
                confidenceModest
            )
        }
        MynaLearnedWords.init(latinIME)
        try {
            assert(case().last()) // corrected, as in "'ill' to 'I'll' if both have same ngram score"
            MynaLearnedWords.protect("ill")
            assert(!case().last()) // the user undid it once: never again
            MynaLearnedWords.forget("ill")
            assert(case().last())
        } finally {
            MynaLearnedWords.forget("ill")
        }
    }

    @Test fun `protected new word is not autocorrected to a dictionary word`() {
        val locale = Locale.ENGLISH
        MynaLearnedWords.init(latinIME)
        try {
            // "pelicona" (a made-up place) is in no dictionary; "pelican" would win
            val before = shouldBeAutoCorrected("pelicona", listOf(suggestion("pelican", 900000, locale)),
                null, null, locale, confidenceAggressive)
            MynaLearnedWords.protect("Pelicona")
            val after = shouldBeAutoCorrected("pelicona", listOf(suggestion("pelican", 900000, locale)),
                null, null, locale, confidenceAggressive)
            assert(before.last()) { "expected the unprotected word to be corrected, else this test proves nothing" }
            assert(!after.last())
        } finally {
            MynaLearnedWords.forget("pelicona")
        }
    }

    // Myna: "dont" is in Myna's word lists, the contraction table corrects it anyway (MynaContractions)
    @Test fun `contraction typed without apostrophe is the autocorrection`() {
        enableAutocorrect(confidenceModest)
        tapTypingSuggestions = suggestionResults(listOf(suggestion("dont", 1500000), suggestion("done", 300000)))
        val results = getSuggestedWords(false, "dont", CapsMode.OFF)
        assert(results.willAutoCorrect)
        assertEquals(listOf("dont", "don't", "dont", "done"), results.suggestedWordInfoList.map { it.word })

        tapTypingSuggestions = suggestionResults(listOf(suggestion("Dont", 1500000)))
        val capital = getSuggestedWords(false, "Dont", CapsMode.AUTO, capsAtStart = true)
        assert(capital.willAutoCorrect)
        assertEquals("Don't", capital.suggestedWordInfoList[1].word)

        tapTypingSuggestions = suggestionResults(listOf(suggestion("youre", 1500000)))
        assertEquals("you're", getSuggestedWords(false, "youre", CapsMode.OFF).suggestedWordInfoList[1].word)
    }

    @Test fun `no contraction in capitals, for real words, without English or once protected`() {
        enableAutocorrect(confidenceModest)
        tapTypingSuggestions = suggestionResults(listOf(suggestion("DONT", 1500000)))
        assert(getSuggestedWords(false, "DONT", CapsMode.MANUAL_LOCKED).suggestedWordInfoList.none { it.word == "DON'T" })
        tapTypingSuggestions = suggestionResults(listOf(suggestion("lets", 1500000)))
        assert(!getSuggestedWords(false, "lets", CapsMode.OFF).willAutoCorrect)
        tapTypingSuggestions = suggestionResults(listOf(suggestion("id", 1500000)))
        assert(!getSuggestedWords(false, "id", CapsMode.OFF).willAutoCorrect)

        enabledLanguages = setOf("hi")
        tapTypingSuggestions = suggestionResults(listOf(suggestion("dont", 1500000)))
        assert(!getSuggestedWords(false, "dont", CapsMode.OFF).willAutoCorrect)
        enabledLanguages = setOf("en", "hi") // Hinglish beside English: still corrected
        assert(getSuggestedWords(false, "dont", CapsMode.OFF).willAutoCorrect)

        MynaLearnedWords.init(latinIME)
        try {
            MynaLearnedWords.protect("dont") // the user restored it once
            val kept = getSuggestedWords(false, "dont", CapsMode.OFF)
            assert(!kept.willAutoCorrect)
            assert(kept.suggestedWordInfoList.none { it.word == "don't" && MynaContractions.isContraction(it) })
        } finally {
            MynaLearnedWords.forget("dont")
        }
    }

    @Test fun `not 'ill' to 'I'll' if only 'ill' was used before in this context`() {
        val locale = Locale.ENGLISH
        val result = shouldBeAutoCorrected(
            "ill",
            listOf(suggestion("I'll", Int.MAX_VALUE, locale), suggestion("ill", 1500000, locale)),
            null,
            suggestion("ill", 200, locale),
            locale,
            confidenceModest
        )
        assert(!result.last()) // should not be corrected
        // not corrected because first empty score not high enough
    }

    @Test fun `'ill' to 'I'll' if both have same ngram score`() {
        val locale = Locale.ENGLISH
        val result = shouldBeAutoCorrected(
            "ill",
            listOf(suggestion("I'll", Int.MAX_VALUE, locale), suggestion("ill", 1500000, locale)),
            suggestion("I'll", 200, locale),
            suggestion("ill", 200, locale),
            locale,
            confidenceModest
        )
        assert(result.last()) // should be corrected
    }

    @Test fun `no 'ill' to 'I'll' if 'ill' has somewhat better ngram score`() {
        val locale = Locale.ENGLISH
        val result = shouldBeAutoCorrected(
            "ill",
            listOf(suggestion("I'll", Int.MAX_VALUE, locale), suggestion("ill", 1500000, locale)),
            suggestion("I'll", 200, locale),
            suggestion("ill", 211, locale),
            locale,
            confidenceModest
        )
        assert(!result.last()) // should not be corrected
    }

    @Test fun `no English 'I' for Polish 'i' when typing in Polish`() {
        val result = shouldBeAutoCorrected(
            "i",
            listOf(suggestion("I", Int.MAX_VALUE, Locale.ENGLISH), suggestion("i", 1500000, Locale("pl"))),
            null,
            null,
            Locale("pl"),
            confidenceVeryAggressive
        )
        assert(!result.last()) // should not be corrected
        // not even checking at modest and aggressive thresholds, this is a locale thing
        // if very aggressive, still no correction because locale matches with typed word only
    }

    @Test fun `English 'I' instead of Polish 'i' when typing in English`() {
        val result = shouldBeAutoCorrected(
            "i",
            listOf(suggestion("I", Int.MAX_VALUE, Locale.ENGLISH), suggestion("i", 1500000, Locale("pl"))),
            null,
            null,
            Locale.ENGLISH,
            confidenceModest
        )
        assert(result.last()) // should be corrected
    }

    @Test fun `no English 'in' instead of French 'un' when typing in French`() {
        val result = shouldBeAutoCorrected(
            "un",
            listOf(suggestion("in", Int.MAX_VALUE, Locale.ENGLISH), suggestion("un", 1500000, Locale.FRENCH)),
            null,
            null,
            Locale.FRENCH,
            confidenceModest
        )
        assert(!result.last()) // should not be corrected
        // not corrected because of locale matching
    }

    @Test fun `no 'né' instead of 'ne'`() {
        val result = shouldBeAutoCorrected(
            "ne",
            listOf(suggestion("ne", 1900000, Locale.FRENCH), suggestion("né", 1900000-1, Locale.FRENCH)),
            null,
            null,
            Locale.FRENCH,
            confidenceModest
        )
        assert(!result.last()) // should not be corrected
        // not corrected because score is lower
    }

    @Test fun `'né' instead of 'ne' if 'né' in ngram context`() {
        val locale = Locale.FRENCH
        val result = shouldBeAutoCorrected(
            "ne",
            listOf(suggestion("ne", 1900000, locale), suggestion("né", 1900000-1, locale)),
            suggestion("né", 200, locale),
            null,
            locale,
            confidenceModest
        )
        assert(result.last()) // should be corrected
    }

    @Test fun `'né' instead of 'ne' if 'né' has clearly better score in ngram context`() {
        val locale = Locale.FRENCH
        val result = shouldBeAutoCorrected(
            "ne",
            listOf(suggestion("ne", 1900000, locale), suggestion("né", 1900000-1, locale)),
            suggestion("né", 215, locale),
            suggestion("ne", 200, locale),
            locale,
            confidenceModest
        )
        assert(result.last()) // should be corrected
    }

    @Test fun `no 'né' instead of 'ne' if both with same score in ngram context`() {
        val locale = Locale.FRENCH
        val result = shouldBeAutoCorrected(
            "ne",
            listOf(suggestion("ne", 1900000, locale), suggestion("né", 1900000-1, locale)),
            suggestion("né", 200, locale),
            suggestion("ne", 200, locale),
            locale,
            confidenceModest
        )
        assert(!result.last()) // should not be corrected
    }

    @Test fun `no 'ne' instead of 'né'`() {
        val locale = Locale.FRENCH
        val result = shouldBeAutoCorrected(
            "né",
            listOf(suggestion("ne", 600000, locale), suggestion("né", 1600000, locale)),
            suggestion("né", 200, locale),
            suggestion("ne", 200, locale),
            locale,
            confidenceModest
        )
        assert(!result.last()) // should not be corrected
        // not even allowed to check because of low score for ne
    }

    @Test fun `shortcuts might be autocorrected by default`() {
        val locale = Locale.ENGLISH
        val result = shouldBeAutoCorrected(
            "gd",
            listOf(suggestion("good", 700000, locale, true)),
            null,
            null,
            locale,
            confidenceAggressive
        )
        assert(result.last()) // should be corrected

        val result2 = shouldBeAutoCorrected(
            "gd",
            listOf(suggestion("good", 300000, locale, true)),
            null,
            null,
            locale,
            confidenceModest
        )
        assert(!result2.last()) // should not be corrected
    }

    @Test fun `shortcuts are not autocorrected when setting is off`() {
        val prefs = latinIME.prefs()
        prefs.edit { putBoolean(Settings.PREF_AUTOCORRECT_SHORTCUTS, false) }
        val locale = Locale.ENGLISH
        val result = shouldBeAutoCorrected(
            "gd",
            listOf(suggestion("good", 12000000, locale, true)),
            null,
            null,
            locale,
            confidenceAggressive
        )
        assert(!result.last()) // should not be corrected
    }

    @Test fun `typed word is first suggestion`() { // first suggestion will not be shown to the user
        tapTypingSuggestions = suggestionResults(listOf(suggestion("hello", 123, currentTypingLocale)))
        val results = getSuggestedWords(false, "henlo", CapsMode.OFF)
        assertEquals(listOf("henlo", "hello"), results.suggestedWordInfoList.map { it.word })

        tapTypingSuggestions = suggestionResults(listOf(suggestion("hello", 123, currentTypingLocale)))
        val results2 = getSuggestedWords(false, "hello", CapsMode.OFF)
        assertEquals(listOf("hello"), results2.suggestedWordInfoList.map { it.word })
    }

    @Test fun `typed word is second suggestion if autocorrect is pending`() {
        enableAutocorrect(confidenceVeryAggressive)
        tapTypingSuggestions = suggestionResults(listOf(
            suggestion("hello", 650000, currentTypingLocale), // 600000 is the limit
            suggestion("hell", 620000, currentTypingLocale),
            suggestion("hem", 100000, currentTypingLocale),
        ))
        val results = getSuggestedWords(false, "henlo", CapsMode.OFF)
        assert(results.willAutoCorrect)
        assertEquals(5, results.suggestedWordInfoList.size)
        assertEquals("henlo", results.suggestedWordInfoList[0].word) // typed word, not shown
        assertEquals("hello", results.suggestedWordInfoList[1].word) // autocorrection is first suggestion
        assertEquals("henlo", results.suggestedWordInfoList[2].word) // if autocorrection is pending, typed word is next suggestion
        assertEquals("hell", results.suggestedWordInfoList[3].word)
        assertEquals("hem", results.suggestedWordInfoList[4].word)
    }

    @Test fun `CenterSuggestionTextToEnter has typed text or autocorrect as first suggestion`() {
        tapTypingSuggestions = suggestionResults(listOf(
            suggestion("surge", 1000),
            suggestion("sure", 935),
            suggestion("siege", 925),
        ))
        val results = getSuggestedWords(false, "suge", CapsMode.OFF)
        assertEquals(listOf("suge", "surge", "sure", "siege"), results.suggestedWordInfoList.map { it.word })

        latinIME.prefs().edit { putBoolean(Settings.PREF_CENTER_SUGGESTION_TEXT_TO_ENTER, true) }
        // first suggestion duplicated because the first element in the list is not shown to the user
        val results2 = getSuggestedWords(false, "suge", CapsMode.OFF)
        assertEquals(listOf("suge", "suge", "surge", "sure", "siege"), results2.suggestedWordInfoList.map { it.word })
    }

    @Test fun `empty typed word gives next word suggestions`() {
        nextWordSuggestions = suggestionResults(listOf(
            suggestion("another", 24, currentTypingLocale),
            suggestion("next", 123, currentTypingLocale),
        ))
        val results = getSuggestedWords(false, "", CapsMode.OFF)
        assertEquals(listOf("next", "another"), results.suggestedWordInfoList.map { it.word })
    }

    @Test fun `single letter suggestions are suppressed dependent on score of other suggestions`() {
        glideTypingSuggestions = suggestionResults(listOf(
            suggestion("a", 100),
            suggestion("next", 95), // more than 94% -> moved to top
        ))
        val results = getSuggestedWords(true, "", CapsMode.OFF)
        assertEquals(listOf("next", "a"), results.suggestedWordInfoList.map { it.word })
        assertEquals(2, results.suggestedWordInfoList.size)
        assertEquals(93, results.suggestedWordInfoList[1].score) // score is 93% of original

        glideTypingSuggestions = suggestionResults(listOf(
            suggestion("a", 100),
            suggestion("next", 90),
        ))
        val results2 = getSuggestedWords(true, "", CapsMode.OFF)
        assertEquals(listOf("a", "next"), results2.suggestedWordInfoList.map { it.word })
    }

    @Test fun `prefer next word suggestions`() {
        glideTypingSuggestions = suggestionResults(listOf(
            suggestion("ab", 1000),
            suggestion("next", 935),
            suggestion("something", 925), // not used because less than 93%
        ))
        nextWordSuggestions = suggestionResults(listOf(
            suggestion("next", 180),
            suggestion("something", 175),
            suggestion("ab", 160), // not used because less than 170
        ))
        val results = getSuggestedWords(true, "", CapsMode.OFF)
        assertEquals(listOf("next", "ab", "something"), results.suggestedWordInfoList.map { it.word })
        assertEquals(listOf(935, 1000, 925), results.suggestedWordInfoList.map { it.score })

        nextWordSuggestions = suggestionResults(listOf(
            suggestion("next", 180),
            suggestion("something", 175),
            suggestion("ab", 172), // now it's used
        ))
        assertEquals("ab", getSuggestedWords(true, "", CapsMode.OFF).suggestedWordInfoList[0].word)
    }

    @Test fun `single quotes at end are attached to suggestions`() {
        // the single quote is a word connector, so it's part of the typed word if at the end (or in the middle, but we're not interested in that)
        // the suggestions are for the normal word without ', and then the ' is attached
        // this has weird effects, because there are suggestions where the ' does not fit
        //  e.g. for emoji suggestions and languages where ' isn't used in words
        // todo: improve the situation on this!
        //  disable for shortcuts?
        //  maybe also could be removed from word connectors for a bunch of languages

        tapTypingSuggestions = suggestionResults(listOf(
            suggestion("ab", 1000),
            suggestion("next", 935),
            suggestion("something", 925),
            suggestion("🎄", 924),
        ))
        val results = getSuggestedWords(false, "someword'", CapsMode.OFF)
        assertEquals(listOf("someword'", "ab'", "next'", "something'", "🎄'"), results.suggestedWordInfoList.map { it.word })
    }

    @Test fun `tap typing suggestions depend on typed word capitalization, ignoring automatic caps modes`() {
        tapTypingSuggestions = suggestionResults(listOf(
            suggestion("but", 100),
            suggestion("buy", 95),
            suggestion("bit", 90),
            suggestion("😢", 85),
            suggestion("Butter", 80),
        ))

        listOf(CapsMode.OFF, CapsMode.AUTO, CapsMode.AUTO_LOCKED).forEach { mode ->
            // not capitalized -> original suggestions
            assertEquals(listOf("but", "buy", "bit", "😢", "Butter"),
                getSuggestedWords(false, "but", mode).suggestedWordInfoList.map { it.word })

            // capitalized -> capitalized suggestions
            assertEquals(listOf("But", "Buy", "Bit", "😢", "Butter"),
                getSuggestedWords(false, "But", mode).suggestedWordInfoList.map { it.word })

            // more than one uppercase character, but not all -> original suggestions
            assertEquals(listOf("BuT", "but", "buy", "bit", "😢", "Butter"),
                getSuggestedWords(false, "BuT", mode).suggestedWordInfoList.map { it.word })

            // full uppercase typed word -> uppercase suggestions
            assertEquals(listOf("BUT", "BUY", "BIT", "😢", "BUTTER"),
                getSuggestedWords(false, "BUT", mode).suggestedWordInfoList.map { it.word })
        }
    }

    @Test fun `next word and glide typing suggestions use automatic caps modes`() {
        glideTypingSuggestions = suggestionResults(listOf(
            suggestion("but", 100),
            suggestion("buy", 95),
            suggestion("bit", 90),
            suggestion("😢", 85),
            suggestion("Butter", 80),
        ))
        assertEquals(listOf("but", "buy", "bit", "😢", "Butter"),
            getSuggestedWords(true, "", CapsMode.OFF).suggestedWordInfoList.map { it.word })
        assertEquals(listOf("But", "Buy", "Bit", "😢", "Butter"),
            getSuggestedWords(true, "", CapsMode.AUTO).suggestedWordInfoList.map { it.word })
        assertEquals(listOf("BUT", "BUY", "BIT", "😢", "BUTTER"),
            getSuggestedWords(true, "", CapsMode.AUTO_LOCKED).suggestedWordInfoList.map { it.word })

        nextWordSuggestions = glideTypingSuggestions
        assertEquals(listOf("but", "buy", "bit", "😢", "Butter"),
            getSuggestedWords(false, "", CapsMode.OFF).suggestedWordInfoList.map { it.word })
        assertEquals(listOf("But", "Buy", "Bit", "😢", "Butter"),
            getSuggestedWords(false, "", CapsMode.AUTO).suggestedWordInfoList.map { it.word })
        assertEquals(listOf("BUT", "BUY", "BIT", "😢", "BUTTER"),
            getSuggestedWords(false, "", CapsMode.AUTO_LOCKED).suggestedWordInfoList.map { it.word })
    }

    @Test fun `no autocorrect if more than one uppercase character in typed word, but not all uppercase`() {
        // HeliBoard's rule; Myna's careful autocorrect also leaves "Bur" alone (see `hand-capitalised word ...`)
        latinIME.prefs().edit { putBoolean(Settings.PREF_MYNA_CAREFUL_AUTOCORRECT, false) }
        enableAutocorrect(confidenceVeryAggressive)
        tapTypingSuggestions = suggestionResults(listOf(
            suggestion("but", 650000),
            suggestion("bit", 620000),
            suggestion("buy", 500000),
            suggestion("😢", 100000),
            suggestion("Butter", 80000),
        ))

        val result = getSuggestedWords(false, "bur", CapsMode.OFF)
        assert(result.willAutoCorrect)
        assertEquals(listOf("bur", "but", "bur", "bit", "buy", "😢", "Butter"), result.suggestedWordInfoList.map { it.word })

        val result2 = getSuggestedWords(false, "Bur", CapsMode.OFF)
        assert(result2.willAutoCorrect)
        assertEquals(listOf("Bur", "But", "Bur", "Bit", "Buy", "😢", "Butter"), result2.suggestedWordInfoList.map { it.word })

        val result3 = getSuggestedWords(false, "BUr", CapsMode.OFF)
        assert(!result3.willAutoCorrect)
        assertEquals(listOf("BUr", "but", "bit", "buy", "😢", "Butter"), result3.suggestedWordInfoList.map { it.word })

        val result4 = getSuggestedWords(false, "BUR", CapsMode.OFF)
        assert(result4.willAutoCorrect)
        assertEquals(listOf("BUR", "BUT", "BUR", "BIT", "BUY", "😢", "BUTTER"), result4.suggestedWordInfoList.map { it.word })
    }

    @Test fun `suggestions use manual caps modes`() {
        // added in https://github.com/HeliBorg/HeliBoard/pull/1807 / cb0eae695f0cbd061e5bbcc416d6e14d18d869d8
        // manual caps mode can be set any time, even if there are already suggestions
        // on the phone this will give different suggestions because there is different proximityInfo (coming from keyboard, which is different when shifted)
        tapTypingSuggestions = suggestionResults(listOf(
            suggestion("but", 100),
            suggestion("buy", 95),
            suggestion("bit", 90),
            suggestion("😢", 85),
            suggestion("Butter", 80),
        ))

        // shift -> capitalized suggestions
        val result = getSuggestedWords(false, "but", CapsMode.MANUAL)
        assert(!result.willAutoCorrect)
        assertEquals(listOf("but", "But", "Buy", "Bit", "😢", "Butter"), result.suggestedWordInfoList.map { it.word })

        // caps lock -> uppercase suggestions
        assertEquals(listOf("but", "BUT", "BUY", "BIT", "😢", "BUTTER"),
            getSuggestedWords(false, "but", CapsMode.MANUAL_LOCKED).suggestedWordInfoList.map { it.word })

        // same for glide typing
        glideTypingSuggestions = tapTypingSuggestions
        val result2 = getSuggestedWords(true, "", CapsMode.MANUAL)
        assert(!result2.willAutoCorrect)
        assertEquals(listOf("But", "Buy", "Bit", "😢", "Butter"), result2.suggestedWordInfoList.map { it.word })
        assertEquals(listOf("BUT", "BUY", "BIT", "😢", "BUTTER"),
            getSuggestedWords(true, "", CapsMode.MANUAL_LOCKED).suggestedWordInfoList.map { it.word })

        // same for next word suggestions
        nextWordSuggestions = tapTypingSuggestions
        assertEquals(listOf("But", "Buy", "Bit", "😢", "Butter"),
            getSuggestedWords(false, "", CapsMode.MANUAL).suggestedWordInfoList.map { it.word })
        assertEquals(listOf("BUT", "BUY", "BIT", "😢", "BUTTER"),
            getSuggestedWords(false, "", CapsMode.MANUAL_LOCKED).suggestedWordInfoList.map { it.word })
    }

    @Test fun `autocorrect will "correct" capitalization with manual caps modes`() {
        enableAutocorrect(confidenceAggressive)
        tapTypingSuggestions = suggestionResults(listOf(
            suggestion("but", 100),
            suggestion("buy", 95),
            suggestion("bit", 90),
            suggestion("😢", 85),
            suggestion("Butter", 80),
        ))

        // shift -> capitalized suggestions
        val result = getSuggestedWords(false, "but", CapsMode.MANUAL)
        assert(result.willAutoCorrect)
        assertEquals(listOf("but", "But", "Buy", "Bit", "😢", "Butter"), result.suggestedWordInfoList.map { it.word })

        // caps lock -> uppercase suggestions
        val result2 = getSuggestedWords(false, "but", CapsMode.MANUAL_LOCKED)
        assert(result2.willAutoCorrect)
        assertEquals(listOf("but", "BUT", "BUY", "BIT", "😢", "BUTTER"), result2.suggestedWordInfoList.map { it.word })

        glideTypingSuggestions = tapTypingSuggestions
        val result3 = getSuggestedWords(true, "", CapsMode.MANUAL)
        // mWillAutoCorrect is true on phone, because after glide typing is done, the result is set as typed word
        // when pressing shift to capitalize it, autocorrect will only work if the typed word changes when capitalized. this does not work without typed word
        //assert(result3.mWillAutoCorrect)
        assertEquals("but", result3.typedWordInfo?.word)
        assertEquals(listOf("But", "Buy", "Bit", "😢", "Butter"), result3.suggestedWordInfoList.map { it.word })
    }

    @Test fun `no caps mode autocorrect if word has many uppercase letters`() {
        // bug report in https://github.com/HeliBorg/HeliBoard/issues/2162
        enableAutocorrect(confidenceAggressive)
        tapTypingSuggestions = suggestionResults(listOf(
            suggestion("but", 100),
            suggestion("buy", 95),
            suggestion("bit", 90),
            suggestion("😢", 85),
            suggestion("Butter", 80),
        ))

        // shift -> capitalized suggestions
        val result = getSuggestedWords(false, "buT", CapsMode.MANUAL)
        assert(!result.willAutoCorrect)
        assertEquals(listOf("buT", "BuT", "But", "Buy", "Bit", "😢", "Butter"), result.suggestedWordInfoList.map { it.word })

        // caps lock -> uppercase suggestions
        val result2 = getSuggestedWords(false, "buT", CapsMode.MANUAL_LOCKED)
        assert(!result2.willAutoCorrect)
        assertEquals(listOf("buT", "BUT", "BUY", "BIT", "😢", "BUTTER"), result2.suggestedWordInfoList.map { it.word })
    }

    @Test fun `normal autocorrect works with manual caps modes`() {
        // HeliBoard's rule; with Myna's careful autocorrect a word started with shift is the user's ("Bur" stays)
        latinIME.prefs().edit { putBoolean(Settings.PREF_MYNA_CAREFUL_AUTOCORRECT, false) }
        enableAutocorrect(confidenceAggressive)
        tapTypingSuggestions = suggestionResults(listOf(
            suggestion("but", 650000),
            suggestion("bit", 620000),
            suggestion("buy", 500000),
            suggestion("😢", 100000),
            suggestion("Butter", 80000),
        ))

        // shift -> capitalized suggestions
        val result = getSuggestedWords(false, "bur", CapsMode.MANUAL)
        assert(result.willAutoCorrect)
        assertEquals(listOf("bur", "But", "Bur", "Bit", "Buy", "😢", "Butter"), result.suggestedWordInfoList.map { it.word })

        // caps lock -> uppercase suggestions
        val result2 = getSuggestedWords(false, "bur", CapsMode.MANUAL_LOCKED)
        assert(result2.willAutoCorrect)
        assertEquals(listOf("bur", "BUT", "BUR", "BIT", "BUY", "😢", "BUTTER"), result2.suggestedWordInfoList.map { it.word })

        // score too low will correct to capitalized typed word (except if using very aggressive threshold)
        tapTypingSuggestions = suggestionResults(listOf(
            suggestion("but", 6500),
            suggestion("bit", 6200),
            suggestion("buy", 5000),
            suggestion("😢", 1000),
            suggestion("Butter", 800),
        ))
        val result3 = getSuggestedWords(false, "bur", CapsMode.MANUAL)
        assert(result3.willAutoCorrect)
        assertEquals(listOf("bur", "Bur", "But", "Bit", "Buy", "😢", "Butter"), result3.suggestedWordInfoList.map { it.word })

        val result4 = getSuggestedWords(false, "bur", CapsMode.MANUAL_LOCKED)
        assert(result4.willAutoCorrect)
        assertEquals(listOf("bur", "BUR", "BUT", "BIT", "BUY", "😢", "BUTTER"), result4.suggestedWordInfoList.map { it.word })
    }

    // Myna: aim assist. Native score of a 2-letter word: 1 - cost / 1.3214, the typed word gets +1.1 (exact match),
    // and one nat of evidence costs 0.05076. "if" (raw 0.30) against "of" a bit above or below the margin.
    private val typedIf get() = exactMatch("if", 1_400_000) // raw 0.30
    // careful autocorrect (default on) asks more of 2-3 letter words
    private val shortMargin get() = MynaCarefulAutocorrect.aimMarginNats(2, true)

    // ------- Myna: careful autocorrect (MynaCarefulAutocorrect) -------

    @Test fun `hand-capitalised word mid-sentence is not corrected, an automatic capital still is`() {
        enableAutocorrect(confidenceAggressive)
        tapTypingSuggestions = suggestionResults(listOf(suggestion("pelican", 900000)))
        // typed with shift (the capital is in the typed letters), not at a sentence start
        assert(!getSuggestedWords(false, "Pelicona", CapsMode.OFF).willAutoCorrect)
        // the keyboard's own capital at a sentence start
        assert(getSuggestedWords(false, "Pelicona", CapsMode.AUTO, capsAtStart = true).willAutoCorrect)
        // careful off: HeliBoard corrects it
        latinIME.prefs().edit { putBoolean(Settings.PREF_MYNA_CAREFUL_AUTOCORRECT, false) }
        enableAutocorrect(confidenceAggressive)
        assert(getSuggestedWords(false, "Pelicona", CapsMode.OFF).willAutoCorrect)
    }

    @Test fun `hand-capitalised word may still get its capitals fixed`() {
        assert(!MynaCarefulAutocorrect.blocksHandCapitalised("Iphone", false, "iPhone"))
        assert(MynaCarefulAutocorrect.blocksHandCapitalised("Pelicona", false, "Pelican"))
        assert(!MynaCarefulAutocorrect.blocksHandCapitalised("Pelicona", true, "Pelican"))
        assert(!MynaCarefulAutocorrect.blocksHandCapitalised("NASA", false, "NASAL")) // all caps: HeliBoard's rules
    }

    @Test fun `two-letter non-words are never corrected, three letters need more`() {
        val two = shouldBeAutoCorrected("hn", listOf(suggestion("in", 1_400_000)), null, null, Locale.ENGLISH, confidenceVeryAggressive)
        assert(!two.last())
        // a dictionary shortcut still applies ("gd" -> "good" is in `shortcuts might be autocorrected by default`)
        // 3 letters: "tge" -> "the", one letter off of three (normalized 2/3 of the score)
        val threshold = { conf: Float -> 0.5f - 0.5f * Math.pow(conf.toDouble(), 0.33).toFloat() }
        val justAbove = ((threshold(confidenceModest) + 0.01f) * 1.5f * 1_000_000).toInt() // passes the plain threshold
        assert(!shouldBeAutoCorrected("tge", listOf(suggestion("the", justAbove)), null, null, Locale.ENGLISH, confidenceModest).last())
        val clearlyAbove = ((threshold(confidenceModest) + MynaCarefulAutocorrect.SHORT_EXTRA_THRESHOLD + 0.01f) * 1.5f * 1_000_000).toInt()
        assert(shouldBeAutoCorrected("tge", listOf(suggestion("the", clearlyAbove)), null, null, Locale.ENGLISH, confidenceModest).last())
        // careful off: the plain threshold
        latinIME.prefs().edit { putBoolean(Settings.PREF_MYNA_CAREFUL_AUTOCORRECT, false) }
        assert(shouldBeAutoCorrected("tge", listOf(suggestion("the", justAbove)), null, null, Locale.ENGLISH, confidenceModest).last())
        assert(shouldBeAutoCorrected("hn", listOf(suggestion("in", 1_400_000)), null, null, Locale.ENGLISH, confidenceVeryAggressive).last())
    }

    @Test fun `no autocorrect when the top two suggestions are close`() {
        // "cst": "cat" and "cut" are equally likely
        val close = shouldBeAutoCorrected("cst", listOf(suggestion("cat", 1_400_000), suggestion("cut", 1_390_000)),
            null, null, Locale.ENGLISH, confidenceAggressive)
        assert(!close.last())
        val clear = shouldBeAutoCorrected("cst", listOf(suggestion("cat", 1_400_000), suggestion("cut", 600_000)),
            null, null, Locale.ENGLISH, confidenceAggressive)
        assert(clear.last())
    }

    @Test fun `aim assist never swaps a word for one of another language`() {
        val hindi = Locale.forLanguageTag("hi-Latn")
        val typedKi = SuggestedWordInfo("ki", "", 1_400_000,
            SuggestedWordInfo.KIND_CORRECTION or SuggestedWordInfo.KIND_FLAG_EXACT_MATCH or KIND_FLAG_APPROPRIATE_FOR_AUTO_CORRECTION,
            TestDict(hindi), 0, 0)
        val strong = scoreBeatingRawBy(0.30f, shortMargin + 1)
        assert(!MynaAimAssist.shouldReplaceTypedWord("ki", typedKi, correction("ko", strong), careful = true)) // ko: English dict here
        assert(MynaAimAssist.shouldReplaceTypedWord("ki", typedKi, correction("ko", strong), careful = false))
    }

    @Test fun `aim assist asks more of short words in careful mode`() {
        assertEquals(MynaCarefulAutocorrect.SHORT_MARGIN_NATS, MynaCarefulAutocorrect.aimMarginNats(3, true))
        assertEquals(MynaAimAssist.MARGIN_NATS, MynaCarefulAutocorrect.aimMarginNats(4, true))
        assertEquals(MynaAimAssist.MARGIN_NATS, MynaCarefulAutocorrect.aimMarginNats(2, false))
        val between = scoreBeatingRawBy(0.30f, (MynaAimAssist.MARGIN_NATS + MynaCarefulAutocorrect.SHORT_MARGIN_NATS) / 2)
        assert(!shouldBeAutoCorrected("if", listOf(typedIf, correction("of", between)), null, null, Locale.ENGLISH, 0.45f).last())
        latinIME.prefs().edit { putBoolean(Settings.PREF_MYNA_CAREFUL_AUTOCORRECT, false) }
        assert(shouldBeAutoCorrected("if", listOf(typedIf, correction("of", between)), null, null, Locale.ENGLISH, 0.45f).last())
    }

    @Test fun `a word known in other capitals is no typo, but whitelisted and capital-only fixes still apply`() {
        // "pata" is a word somewhere (in other capitals): not replaced by another word
        wordsInAnyCase = setOf("pata")
        assert(!shouldBeAutoCorrected("pata", listOf(suggestion("patan", 1_400_000)), null, null, Locale.ENGLISH, 0.45f).last())
        // the dictionary knows "I" and "IM": "i" -> "I" and "im" -> "I'm" (whitelisted) must still fire
        wordsInAnyCase = setOf("i", "im", "monday")
        assert(shouldBeAutoCorrected("i", listOf(suggestion("I", Int.MAX_VALUE)), null, null, Locale.ENGLISH, confidenceModest).last())
        assert(shouldBeAutoCorrected("im", listOf(suggestion("I'm", Int.MAX_VALUE)), null, null, Locale.ENGLISH, confidenceModest).last())
        // a capital-only fix of a word in other capitals is still made
        assert(shouldBeAutoCorrected("monday", listOf(suggestion("Monday", 1_400_000)), null, null, Locale.ENGLISH, 0.45f).last())
    }

    private val hinglish = Locale.forLanguageTag("hi-Latn")

    @Test fun `teh - English swap beats a Hinglish different-key slip without context`() {
        enableAutocorrect(0.45f)
        // Hinglish weighs more here (as on the phone): "yeh" would be first
        tapTypingSuggestions = suggestionResults(listOf(suggestion("yeh", 900000, hinglish), suggestion("the", 800000)))
        val results = getSuggestedWords(false, "teh", CapsMode.OFF)
        assertEquals("the", results.suggestedWordInfoList[1].word)
        assert(results.willAutoCorrect) // "yeh" is no rival once ruled out
    }

    @Test fun `teh - the language of the words before decides`() {
        enableAutocorrect(0.45f)
        contextLanguage = hinglish // "kya kar raha" before it
        tapTypingSuggestions = suggestionResults(listOf(suggestion("yeh", 900000, hinglish), suggestion("the", 800000)))
        val hi = getSuggestedWords(false, "teh", CapsMode.OFF)
        assertEquals("yeh", hi.suggestedWordInfoList[1].word)
        assert(hi.willAutoCorrect)
        contextLanguage = Locale.ENGLISH
        val en = getSuggestedWords(false, "teh", CapsMode.OFF)
        assertEquals("the", en.suggestedWordInfoList[1].word)
    }

    @Test fun `careful - a Hinglish word is no typo even with Hinglish off`() {
        bundledHinglish = setOf("yaar", "kuch")
        assert(!shouldBeAutoCorrected("yaar", listOf(suggestion("year", 1_400_000)), null, null, Locale.ENGLISH, 0.45f).last())
        assert(!shouldBeAutoCorrected("kuch", listOf(suggestion("much", 1_400_000)), null, null, Locale.ENGLISH, 0.45f).last())
        bundledHinglish = setOf()
        assert(shouldBeAutoCorrected("yaar", listOf(suggestion("year", 1_400_000)), null, null, Locale.ENGLISH, 0.45f).last())
    }

    @Test fun `careful - a long word one slip from a common word is corrected under the threshold`() {
        frequencies = mapOf("separate" to 133, "tomorrow" to 150, "however" to 160, "quietly" to 100, "thing" to 180)
        val conf = 0.30f // threshold 0.164; the test shadow's normalized score is score / 1e6 * (1 - distance / length)
        assert(shouldBeAutoCorrected("seperate", listOf(suggestion("separate", 100_000)), null, null, Locale.ENGLISH, conf).last())
        assert(shouldBeAutoCorrected("tommorow", listOf(suggestion("tomorrow", 150_000)), null, null, Locale.ENGLISH, conf).last())
        // not: the target is not common, the word is short, or it is not one slip away
        assert(!shouldBeAutoCorrected("quietyl", listOf(suggestion("quietly", 100_000)), null, null, Locale.ENGLISH, conf).last())
        assert(!shouldBeAutoCorrected("thign", listOf(suggestion("thing", 100_000)), null, null, Locale.ENGLISH, conf).last())
        assert(shouldBeAutoCorrected("howevre", listOf(suggestion("however", 30_000)), null, null, Locale.ENGLISH, conf).last()) // a swap
        assert(!shouldBeAutoCorrected("hwoevre", listOf(suggestion("however", 100_000)), null, null, Locale.ENGLISH, conf).last())
        // a runner-up that is no single slip is no rival...
        assert(shouldBeAutoCorrected("seperate", listOf(suggestion("separate", 100_000), suggestion("desperate", 95_000)),
            null, null, Locale.ENGLISH, conf).last())
        // ...another one-slip word about as good is: the user chooses
        frequencies = frequencies + ("carefully" to 140) + ("careful" to 150)
        assert(!shouldBeAutoCorrected("carefuly", listOf(suggestion("carefully", 100_000), suggestion("careful", 99_000)),
            null, null, Locale.ENGLISH, conf).last())
        // careful off: HeliBoard's threshold alone
        latinIME.prefs().edit { putBoolean(Settings.PREF_MYNA_CAREFUL_AUTOCORRECT, false) }
        assert(!shouldBeAutoCorrected("seperate", listOf(suggestion("separate", 100_000)), null, null, Locale.ENGLISH, conf).last())
    }

    @Test fun `careful - a lower-case word is never changed into an acronym, but i still becomes I`() {
        wordsInAnyCase = setOf("hm", "fy", "i")
        assert(!shouldBeAutoCorrected("hm", listOf(suggestion("HM", 1_400_000)), null, null, Locale.ENGLISH, 0.45f).last())
        assert(!shouldBeAutoCorrected("fy", listOf(suggestion("FY", Int.MAX_VALUE)), null, null, Locale.ENGLISH, 0.45f).last())
        assert(shouldBeAutoCorrected("i", listOf(suggestion("I", Int.MAX_VALUE)), null, null, Locale.ENGLISH, confidenceModest).last())
        // a real word in other capitals is still fine
        wordsInAnyCase = setOf("monday")
        assert(shouldBeAutoCorrected("monday", listOf(suggestion("Monday", 1_400_000)), null, null, Locale.ENGLISH, 0.45f).last())
        // careful off: HeliBoard's rule (only the capitals change) as before
        latinIME.prefs().edit { putBoolean(Settings.PREF_MYNA_CAREFUL_AUTOCORRECT, false) }
        wordsInAnyCase = setOf("hm")
        assert(shouldBeAutoCorrected("hm", listOf(suggestion("HM", Int.MAX_VALUE)), null, null, Locale.ENGLISH, 0.45f).last())
    }

    @Test fun `aim assist leaves whitelisted and capital-only fixes of a real word to HeliBoard's rules`() {
        // "i" is an exact match in some dictionary; "I" is whitelisted: aim assist (same-length slips only) must not block it
        // (as on the phone: "I" is far more likely than "i" with no context)
        assert(shouldBeAutoCorrected("i", listOf(exactMatch("i", 1_400_000), suggestion("I", Int.MAX_VALUE)),
            suggestion("I", 200), suggestion("i", 10), Locale.ENGLISH, confidenceModest).last())
    }

    @Test fun `a hand-capitalised word still gets its whitelisted fix`() {
        // "Im" typed with shift mid-sentence (the test composer is not auto-capitalised)
        assert(shouldBeAutoCorrected("Im", listOf(suggestion("I'm", Int.MAX_VALUE)), null, null, Locale.ENGLISH, confidenceModest).last())
        // but not a different word
        assert(!shouldBeAutoCorrected("Patta", listOf(suggestion("Patan", 1_400_000)), null, null, Locale.ENGLISH, 0.45f).last())
    }
    private fun scoreBeatingRawBy(raw: Float, nats: Float) =
        ((raw + nats * MynaAimAssist.COST_PER_NAT / 1.3214f) * 1_000_000).toInt()

    @Test fun `aim assist replaces a real word when another is clearly more likely`() {
        val result = shouldBeAutoCorrected("if",
            listOf(typedIf, correction("of", scoreBeatingRawBy(0.30f, shortMargin + 1))),
            null, null, Locale.ENGLISH, 0.45f)
        assert(result.last())
    }

    @Test fun `aim assist keeps a real word when the other is only a bit more likely`() {
        val result = shouldBeAutoCorrected("if",
            listOf(typedIf, correction("of", scoreBeatingRawBy(0.30f, shortMargin - 1))),
            null, null, Locale.ENGLISH, 0.45f)
        assert(!result.last())
    }

    @Test fun `aim assist off keeps HeliBoard's rule, which keeps the real word`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_MYNA_AIM_ASSIST, false) }
        val result = shouldBeAutoCorrected("if",
            listOf(typedIf, correction("of", scoreBeatingRawBy(0.30f, shortMargin + 1))),
            null, null, Locale.ENGLISH, 0.45f)
        assert(!result.last())
    }

    @Test fun `aim assist never replaces a protected word`() {
        MynaLearnedWords.init(latinIME)
        try {
            MynaLearnedWords.protect("if")
            val result = shouldBeAutoCorrected("if",
                listOf(typedIf, correction("of", scoreBeatingRawBy(0.30f, shortMargin + 1))),
                null, null, Locale.ENGLISH, 0.45f)
            assert(!result.last())
        } finally {
            MynaLearnedWords.forget("if")
        }
    }

    @Test fun `aim assist only fixes slips, not other lengths, single letters or case`() {
        val strong = scoreBeatingRawBy(0.30f, shortMargin + 1)
        // a completion or insertion is not a slip of the finger
        val longer = shouldBeAutoCorrected("if", listOf(typedIf, correction("its", strong)),
            null, null, Locale.ENGLISH, 0.45f)
        assert(!longer.last())
        // "k" is a whole word in Hinglish chat
        val single = shouldBeAutoCorrected("k", listOf(exactMatch("k", 1_400_000), correction("l", strong)),
            null, null, Locale.ENGLISH, 0.45f)
        assert(!single.last())
        // a case change is not a different word
        val case = shouldBeAutoCorrected("us", listOf(exactMatch("us", 1_400_000), correction("US", strong)),
            null, null, Locale.ENGLISH, 0.45f)
        assert(!case.last())
    }

    @Test fun `aim assist margin is in nats, on native scores without the locale weight`() {
        // typed word from a dictionary with locale weight 0.9: native 1.4, raw 1.4 - 1.1 = 0.30 (not 0.9 * 0.30)
        val typed = exactMatch("ki", 1_260_000).apply { originalScore = 1_400_000 }
        assertEquals(0.30f, MynaAimAssist.nativeScoreWithoutPromotion(typed), 0.0001f)
        val ko = correction("ko", 846_000).apply { originalScore = 940_000 } // native 0.94, weight 0.9
        assertEquals(0.64f * 1.3214f / 0.05076f, MynaAimAssist.natsBetterThanTyped(typed, ko, 2), 0.01f)
        assert(MynaAimAssist.shouldReplaceTypedWord("ki", typed,
            correction("ko", scoreBeatingRawBy(0.30f, MynaAimAssist.MARGIN_NATS + 0.5f))))
        assert(!MynaAimAssist.shouldReplaceTypedWord("ki", typed,
            correction("ko", scoreBeatingRawBy(0.30f, MynaAimAssist.MARGIN_NATS - 0.5f))))
    }

    @Test fun `aim assist locale weights create no evidence`() {
        // the same raw 0.70 in two languages weighted 0.85 and 1.0: no nats either way (it used to be 2.7)
        val typed = exactMatch("ki", (1.8f * 0.85f * 1_000_000).toInt()).apply { originalScore = 1_800_000 }
        val other = correction("ko", 700_000).apply { originalScore = 700_000 }
        assertEquals(0f, MynaAimAssist.natsBetterThanTyped(typed, other, 2), 0.01f)
        assert(!MynaAimAssist.shouldReplaceTypedWord("ki", typed, other))
    }

    @Test fun `aim assist keeps native scores through capitalization in the real pipeline`() {
        // first word of a sentence (automatic capital): every suggestion is copied by the caps transform before aim assist judges.
        // The typed word's dictionary is weighted 0.85, the other's 1.0, and both have the same native evidence (0.7):
        // no correction. With the native score lost in the copy, the weights alone looked like a 7-nat win.
        enableAutocorrect(confidenceModest)
        val typed = exactMatch("ki", (1.8f * 0.85f * 1_000_000).toInt()).apply { originalScore = 1_800_000 }
        tapTypingSuggestions = suggestionResults(listOf(typed, correction("ko", 700_000).apply { originalScore = 700_000 }))
        val same = getSuggestedWords(false, "Ki", CapsMode.AUTO, capsAtStart = true)
        assert(!same.willAutoCorrect)
        // control: real evidence for "ko" (margin + 1 nat over the typed word's native 0.7) is still corrected
        val strong = ((0.7f + (shortMargin + 1) * MynaAimAssist.COST_PER_NAT / 1.3214f) * 1_000_000).toInt()
        tapTypingSuggestions = suggestionResults(listOf(typed, correction("ko", strong).apply { originalScore = strong }))
        val better = getSuggestedWords(false, "Ki", CapsMode.AUTO, capsAtStart = true)
        assert(better.willAutoCorrect)
        // the dictionary gave "ko"; the transform made it "Ko" (and kept its native score)
        assertEquals("Ko", better.suggestedWordInfoList[1].word)
    }

    @Test fun `aim assist takes the promotion off an exact-match variant too`() {
        // "résumé" is an exact match for typed "resume" (accent only), so it is promoted natively as well (1.1 minus
        // its 0.02 accent penalty). With the same taps and less language evidence it must not win.
        val typed = exactMatch("resume", 1_400_000) // raw 0.30
        val variant = exactMatch("résumé", 1_350_000) // raw 0.25 + the variant's own promotion
        assert(MynaAimAssist.natsBetterThanTyped(typed, variant, 6) < 0f)
        assert(!MynaAimAssist.shouldReplaceTypedWord("resume", typed, variant))
    }

    // Myna: names add-on words are offered, but autocorrect only picks one that is the typed word itself
    private fun name(word: String, score: Int) = SuggestedWordInfo(word, "", score,
        SuggestedWordInfo.KIND_CORRECTION or KIND_FLAG_APPROPRIATE_FOR_AUTO_CORRECTION,
        TestDict(currentTypingLocale, MynaNames.DICT_TYPE), 0, 0)

    @Test fun `a name is never autocorrected to from a different spelling`() {
        // control: the same scores from the main dictionary do autocorrect
        val fromMain = shouldBeAutoCorrected("pata", listOf(suggestion("patan", 1_400_000)), null, null, Locale.ENGLISH, 0.45f)
        assert(fromMain.last())
        val fromNames = shouldBeAutoCorrected("pata", listOf(name("Patan", 1_400_000)), null, null, Locale.ENGLISH, 0.45f)
        assert(!fromNames.last())
    }

    @Test fun `a name typed in other capitals or without accents is autocorrected to`() {
        assert(shouldBeAutoCorrected("zomato", listOf(name("Zomato", 1_400_000)), null, null, Locale.ENGLISH, 0.45f).last())
        assert(MynaNames.mayAutoCorrectTo("patan", name("Pātan", 1)))
        assert(MynaNames.mayAutoCorrectTo("gariahat", name("Gariahat", 1)))
        assert(!MynaNames.mayAutoCorrectTo("pata", name("Patan", 1)))
        assert(MynaNames.mayAutoCorrectTo("pata", suggestion("patan", 1))) // not a name: no limit
    }

    @Test fun `aim assist never replaces a word with a different name`() {
        val strong = scoreBeatingRawBy(0.30f, shortMargin + 1)
        assert(!shouldBeAutoCorrected("if", listOf(typedIf, name("Of", strong)), null, null, Locale.ENGLISH, 0.45f).last())
        assert(!MynaAimAssist.shouldReplaceTypedWord("if", typedIf, name("Of", strong)))
    }

    private fun exactMatch(word: String, score: Int) = SuggestedWordInfo(word, "", score,
        SuggestedWordInfo.KIND_CORRECTION or SuggestedWordInfo.KIND_FLAG_EXACT_MATCH or KIND_FLAG_APPROPRIATE_FOR_AUTO_CORRECTION,
        TestDict(currentTypingLocale), 0, 0)

    private fun correction(word: String, score: Int) = SuggestedWordInfo(word, "", score,
        SuggestedWordInfo.KIND_CORRECTION or KIND_FLAG_APPROPRIATE_FOR_AUTO_CORRECTION, TestDict(currentTypingLocale), 0, 0)

    // [capsAtStart]: the caps mode was also set when the word was started, as InputLogic does for tap typing
    // (so an automatic capital counts as one, e.g. for aim assist's "capitalised by hand" guard)
    private fun getSuggestedWords(gesture: Boolean, typedWord: String, capsMode: CapsMode, capsAtStart: Boolean = false): SuggestedWords {
        val wc = WordComposer()
        if (gesture) wc.setBatchInputPointers(InputPointers(1))
        if (typedWord.isNotEmpty()) {
            StringUtils.toCodePointArray(typedWord).forEach {
                val e = Event.createEventForCodePointFromAlreadyTypedText(it, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE)
                wc.applyProcessedEvent(wc.processEvent(e))
            }
        }
        // we ignore the special treatment of CapsMode.AUTO here (depends on settings, input type, and text before cursor)
        if (gesture || capsAtStart)
            wc.setCapitalizedModeAtStartComposingTime(capsMode) // done in inputlogic when entering batch mode
        wc.adviseCapitalizedModeBeforeFetchingSuggestions(capsMode) // done in inputLogic before getSuggestedWords

        val params = KeyboardParams()
        val elementId = when (capsMode) {
            CapsMode.MANUAL_LOCKED -> KeyboardElement.ALPHABET_SHIFT_LOCKED
            CapsMode.MANUAL -> KeyboardElement.ALPHABET_MANUAL_SHIFTED
            CapsMode.AUTO -> KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED
            else -> KeyboardElement.ALPHABET // off
        }
        params.GRID_HEIGHT = 1
        params.GRID_WIDTH = 1
        params.mId = KeyboardLayoutSet.getFakeKeyboardId(elementId)

        suggest.clearNextWordSuggestionsCache()
        return suggest.getSuggestedWords(
            wc, null, NgramContext.EMPTY_PREV_WORDS_INFO, Keyboard(params), Settings.getValues().mSettingsValuesForSuggestion,
            Settings.getValues().mAutoCorrectEnabled, InputStyle.NONE, 0
        )
    }

    private fun enableAutocorrect(autoCorrectThreshold: Float) {
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_AUTO_CORRECTION, true)
            putFloat(Settings.PREF_AUTO_CORRECT_CONFIDENCE, autoCorrectThreshold)
            putBoolean(Settings.PREF_MORE_AUTO_CORRECTION, true)
        }
        suggest.setAutoCorrectionThreshold(Settings.getValues().mAutoCorrectionThreshold)
    }

    private fun shouldBeAutoCorrected(word: String, // typed word
                              suggestions: List<SuggestedWordInfo>, // suggestions ordered by score, including suggestion for typed word if in dictionary
                              firstSuggestionForEmpty: SuggestedWordInfo?, // first suggestion if typed word would be empty (null if none)
                              typedWordSuggestionForEmpty: SuggestedWordInfo?, // suggestion for actually typed word if typed word would be empty (null if none)
                              typingLocale: Locale, // used for checking whether suggestion locale is the same, relevant e.g. for English i -> I shortcut, but we want Polish i
                              autoCorrectThreshold: Float
    ): List<Boolean> {
        enableAutocorrect(autoCorrectThreshold)
        currentTypingLocale = typingLocale
        val suggestionsContainer = ArrayList<SuggestedWordInfo>().apply { addAll(suggestions) }
        val suggestionResults = SuggestionResults(suggestions.size, NgramContext.EMPTY_PREV_WORDS_INFO, false)
        suggestions.forEach { suggestionResults.add(it) }

        // store the original SuggestedWordInfo for typed word, as it will be removed
        // we may want to re-add it in case auto-correction happens, so that the original word can at least be selected
        val typedWordFirstOccurrenceWordInfo: SuggestedWordInfo? = suggestionsContainer.firstOrNull { it.word == word }

        val firstOccurrenceOfTypedWordInSuggestions =
            SuggestedWordInfo.removeDupsAndTypedWord(word, suggestionsContainer)

        return suggest.shouldBeAutoCorrected(
            StringUtils.getTrailingSingleQuotesCount(word),
            word,
            suggestionsContainer.firstOrNull(), // todo: get from suggestions? mostly it's just removing the typed word, right?
            { firstSuggestionForEmpty to typedWordSuggestionForEmpty },
            true, // doesn't make sense otherwise
            WordComposer.getComposerForTest(false),
            suggestionResults,
            firstOccurrenceOfTypedWordInSuggestions,
            typedWordFirstOccurrenceWordInfo
        ).toList()
    }
}

private var currentTypingLocale = Locale.ENGLISH
private var tapTypingSuggestions = suggestionResults(emptyList())
private var glideTypingSuggestions = suggestionResults(emptyList())
private var nextWordSuggestions = suggestionResults(emptyList())
private var wordsInAnyCase = setOf<String>()
private var enabledLanguages = setOf("en")
private var contextLanguage: Locale? = null
private var bundledHinglish = setOf<String>()
private var frequencies = mapOf<String, Int>()

fun suggestion(word: String, score: Int, locale: Locale = currentTypingLocale, shortcut: Boolean = false) =
    SuggestedWordInfo(
        word,
        "", // irrelevant

        // typically IntMax for whitelisted, 1.5M for exact match, 600k for close match
        // when previous word context is empty, scores are usually 200+ if word is known and somewhat often used, 0 if unknown
        score,
        if (score == Int.MAX_VALUE) KIND_WHITELIST
            else if (shortcut) KIND_SHORTCUT // whitelist & shortcut only counts a whitelist
            else KIND_FLAG_APPROPRIATE_FOR_AUTO_CORRECTION, // shortcuts seem to never have this flag
        TestDict(locale),
        0, // irrelevant
        0 // irrelevant?
    )

fun suggestionResults(suggestions: List<SuggestedWordInfo>, isBeginningOfSentence: Boolean = false) =
    SuggestionResults(18, if (isBeginningOfSentence) NgramContext.BEGINNING_OF_SENTENCE else NgramContext.EMPTY_PREV_WORDS_INFO, false).apply { addAll(suggestions) }

@Implements(DictionaryFacilitatorImpl::class)
class ShadowFacilitator {
    @Implementation
    fun getCurrentLocale(): Locale = currentTypingLocale
    @Implementation
    fun getMainLocale(): Locale = currentTypingLocale
    @Implementation
    fun hasAtLeastOneInitializedMainDictionary() = true // otherwise no autocorrect
    // Myna careful autocorrect: words a dictionary knows in some capitalisation ("i" for "I", "im" for "IM")
    @Implementation
    fun isWordInAnyLanguageAnyCase(word: String): Boolean = word in wordsInAnyCase
    @Implementation
    fun mynaHasLanguage(language: String): Boolean = language in enabledLanguages
    @Implementation
    fun mynaLanguageOfWords(words: List<String>): Locale? = contextLanguage
    @Implementation
    fun mynaIsBundledHinglishWord(word: String): Boolean = word in bundledHinglish
    @Implementation
    fun mynaMainFrequency(word: String): Int = frequencies[word] ?: -1
    @Implementation
    // what is relevant for facilitator?
    // only detecting whether we want next word suggestions (typed word empty and not batch mode)
    fun getSuggestionResults(composedData: ComposedData, ngramContext: NgramContext, keyboard: Keyboard,
                             settingsValuesForSuggestion: SettingsValuesForSuggestion, sessionId: Int, inputStyle: InputStyle
    ): SuggestionResults = when {
        composedData.mIsBatchMode -> glideTypingSuggestions
        composedData.mTypedWord.isEmpty() -> nextWordSuggestions
        else -> tapTypingSuggestions
    }
}

private class TestDict(locale: Locale, type: String = TYPE_MAIN) : Dictionary(type, locale) {
    override fun getSuggestions(
        composedData: ComposedData?,
        ngramContext: NgramContext?,
        proximityInfoHandle: Long,
        settingsValuesForSuggestion: SettingsValuesForSuggestion?,
        sessionId: Int,
        weightForLocale: Float,
        inOutWeightOfLangModelVsSpatialModel: FloatArray?
    ): ArrayList<SuggestedWordInfo> {
        return ArrayList()
    }

    override fun isInDictionary(word: String?): Boolean = false
}
