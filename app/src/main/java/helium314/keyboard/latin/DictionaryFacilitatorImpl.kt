/*
 * Copyright (C) 2013 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */
package helium314.keyboard.latin

import android.Manifest
import android.content.Context
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.DictionaryFacilitator.DictionaryInitializationListener
import helium314.keyboard.latin.NgramContext.WordInfo
import helium314.keyboard.latin.common.ComposedData
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.common.decapitalize
import helium314.keyboard.latin.common.mightBeEmoji
import helium314.keyboard.latin.common.splitOnWhitespace
import helium314.keyboard.latin.dictionary.AppsBinaryDictionary
import helium314.keyboard.latin.dictionary.contacts.ContactsBinaryDictionary
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.dictionary.DictionaryFactory
import helium314.keyboard.latin.dictionary.DictionaryStats
import helium314.keyboard.latin.dictionary.ExpandableBinaryDictionary
import helium314.keyboard.latin.dictionary.UserBinaryDictionary
import helium314.keyboard.latin.permissions.PermissionsUtil
import helium314.keyboard.latin.dictionary.history.UserHistoryDictionary
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestionResults
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.getSecondaryLocales
import helium314.keyboard.latin.utils.locale
import helium314.keyboard.latin.utils.prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

/**
 * Facilitates interaction with different kinds of dictionaries. Provides APIs
 * to instantiate and select the correct dictionaries (based on language and settings),
 * update entries and fetch suggestions.
 *
 *
 * Currently AndroidSpellCheckerService and LatinIME both use DictionaryFacilitator as
 * a client for interacting with dictionaries.
 */
class DictionaryFacilitatorImpl : DictionaryFacilitator {
    private var dictionaryGroups = listOf(DictionaryGroup())

    @Volatile
    private var mLatchForWaitingLoadingMainDictionaries = CountDownLatch(0)

    /*
     * Adding words to history is delayed by unlearnDuration.
     * Waiting words and the jobs actually adding the words are placed in a map, so
     * "unlearning" (caused by the user correcting a word) may cancel adding that word.
     * Since the map key is the word, this may only stop adding the most recent instance of a word,
     * but that's the most likely one to be corrected anyway. If necessary we could improve this by storing ngram context.
     *
     * The old way of unlearning was removing the word from history dict (except for UnlearnEvent.BACKSPACE),
     * or at least massively reducing frequency, which is often excessive when rewriting a sentence
     * or rejecting otherwise fine autocorrect or gestures.
     * todo: ideally the native library would allow reverting recent additions
     */
    private val wordsWaitingForHistory = hashMapOf<String, Job>()
    /**
     * Myna: every learning write (history, count, protection, personal dictionary), a word's removal and an opt-out
     * take turns under this lock, and each queued write checks its [MynaLearnedWords.Ticket] inside it: a removal or
     * opt-out is never undone by a write that was queued before it. (Known gap: the native history dictionary runs its
     * own writes on a thread pool, so an add queued just before a removal can still land after it.)
     */
    private val learningLock = Any()
    private val unlearnDuration = 25.seconds

    private val scope = CoroutineScope(Dispatchers.Default)

    // Myna: the bundled Hinglish dictionary for when Hinglish is not an active language (mynaBundledHinglish)
    @Volatile private var mynaHinglish: Dictionary? = null
    @Volatile private var mynaHinglishLoading = false
    /** Myna: the bundled Hinglish dictionary did not load in this process (not retried until the dictionaries close). */
    @Volatile private var mynaHinglishFailed = false
    private val mynaHinglishLock = Any()
    @Volatile private var mynaContext: Context? = null

    // judging by usage before adding multilingual typing, this should check primary group locale only
    override fun isForLocale(locale: Locale?): Boolean {
        return locale != null && locale == dictionaryGroups[0].locale
    }

    override fun onStartInput() {
    }

    override fun onFinishInput() {
        for (dictGroup in dictionaryGroups) {
            DictionaryFacilitator.ALL_DICTIONARY_TYPES.forEach { dictGroup.getDict(it)?.onFinishInput() }
        }
    }

    override fun isActive(): Boolean {
        return dictionaryGroups[0].locale.language.isNotEmpty()
    }

    override fun getMainLocale(): Locale {
        return dictionaryGroups[0].locale
    }

    override fun getCurrentLocale(): Locale {
        return currentlyPreferredDictionaryGroup.locale
    }

    override fun usesSameSettings(locales: List<Locale>, contacts: Boolean, apps: Boolean, personalization: Boolean): Boolean {
        val dictGroup = dictionaryGroups[0] // settings are the same for all groups
        return contacts == dictGroup.hasDict(Dictionary.TYPE_CONTACTS)
                && apps == dictGroup.hasDict(Dictionary.TYPE_APPS)
                && personalization == dictGroup.hasDict(Dictionary.TYPE_USER_HISTORY)
                && locales.size == dictionaryGroups.size
                && locales.none { findDictionaryGroupWithLocale(dictionaryGroups, it) == null }
    }

    // -------------- managing (loading & closing) dictionaries ------------

    override fun resetDictionaries(
        context: Context,
        newLocale: Locale,
        useContactsDict: Boolean,
        useAppsDict: Boolean,
        usePersonalizedDicts: Boolean,
        forceReloadMainDictionary: Boolean,
        dictNamePrefix: String,
        listener: DictionaryInitializationListener?
    ) {
        Log.i(TAG, "resetDictionaries, force reloading main dictionary: $forceReloadMainDictionary")
        mynaContext = context.applicationContext ?: context // Myna: for the bundled Hinglish dictionary

        val locales = getUsedLocales(newLocale, context)

        val subDictTypesToUse = listOfNotNull(
            Dictionary.TYPE_USER,
            if (useAppsDict) Dictionary.TYPE_APPS else null,
            if (usePersonalizedDicts) Dictionary.TYPE_USER_HISTORY else null,
            if (useContactsDict && PermissionsUtil.checkAllPermissionsGranted(context, Manifest.permission.READ_CONTACTS))
                Dictionary.TYPE_CONTACTS else null
        )

        val (newDictionaryGroups, existingDictsToCleanup) =
            getNewDictGroupsAndDictsToCleanup(locales, subDictTypesToUse, forceReloadMainDictionary, dictNamePrefix, context)

        // Replace Dictionaries.
        val oldDictionaryGroups: List<DictionaryGroup>
        synchronized(this) {
            oldDictionaryGroups = dictionaryGroups
            dictionaryGroups = newDictionaryGroups
            if (hasAtLeastOneUninitializedMainDictionary()) {
                asyncReloadUninitializedMainDictionaries(context, locales, listener)
            }
        }

        listener?.onUpdateMainDictionaryAvailability(hasAtLeastOneInitializedMainDictionary())

        // Clean up old dictionaries.
        existingDictsToCleanup.forEach { (locale, dictTypes) ->
            val dictGroupToCleanup = findDictionaryGroupWithLocale(oldDictionaryGroups, locale) ?: return@forEach
            for (dictType in dictTypes) {
                dictGroupToCleanup.closeDict(dictType)
            }
        }
    }

    /** creates dictionaryGroups for [newLocales] with given [newSubDictTypes], trying to re-use existing dictionaries.
     * returns the new dictionaryGroups and unused dictionary types by locale */
    private fun getNewDictGroupsAndDictsToCleanup(
        newLocales: Collection<Locale>,
        newSubDictTypes: Collection<String>,
        forceReload: Boolean,
        dictNamePrefix: String,
        context: Context
    ): Pair<List<DictionaryGroup>, Map<Locale, List<String>>> {
        // Gather all dictionaries by locale. We may remove some from the list later.
        val existingDictsToCleanup = HashMap<Locale, MutableList<String>>()
        for (dictGroup in dictionaryGroups) {
            existingDictsToCleanup[dictGroup.locale] = DictionaryFacilitator.ALL_DICTIONARY_TYPES
                .filterTo(mutableListOf()) { dictGroup.hasDict(it) }
        }

        // create new dictionary groups and remove dictionaries to re-use from existingDictsToCleanup
        val newDictionaryGroups = mutableListOf<DictionaryGroup>()
        for (locale in newLocales) {
            // get existing dictionary group for new locale
            val oldDictGroupForLocale = findDictionaryGroupWithLocale(dictionaryGroups, locale)
            val dictTypesToCleanupForLocale = existingDictsToCleanup[locale]

            // create new or re-use already loaded main dict
            val mainDict: Dictionary?
            if (forceReload || oldDictGroupForLocale == null
                || !oldDictGroupForLocale.hasDict(Dictionary.TYPE_MAIN)
            ) {
                mainDict = null // null main dicts will be loaded later in asyncReloadUninitializedMainDictionaries
            } else {
                mainDict = oldDictGroupForLocale.getDict(Dictionary.TYPE_MAIN)
                dictTypesToCleanupForLocale?.remove(Dictionary.TYPE_MAIN)
            }

            // create new or re-use already loaded sub-dicts
            val subDicts: MutableMap<String, ExpandableBinaryDictionary> = HashMap()
            for (subDictType in newSubDictTypes) {
                val subDict: ExpandableBinaryDictionary
                if (forceReload || oldDictGroupForLocale == null
                    || !oldDictGroupForLocale.hasDict(subDictType)
                ) {
                    // Create a new dictionary.
                    subDict = createSubDict(subDictType, context, locale, null, dictNamePrefix) ?: continue
                } else {
                    // Reuse the existing dictionary.
                    subDict = oldDictGroupForLocale.getSubDict(subDictType) ?: continue
                    dictTypesToCleanupForLocale?.remove(subDictType)
                }
                subDicts[subDictType] = subDict
            }
            val newDictGroup = DictionaryGroup(locale, mainDict, subDicts, context)
            newDictionaryGroups.add(newDictGroup)
        }
        return newDictionaryGroups to existingDictsToCleanup
    }

    private fun asyncReloadUninitializedMainDictionaries(
        context: Context, locales: Collection<Locale>, listener: DictionaryInitializationListener?
    ) {
        val latchForWaitingLoadingMainDictionary = CountDownLatch(1)
        mLatchForWaitingLoadingMainDictionaries = latchForWaitingLoadingMainDictionary
        scope.launch {
            try {
                // Myna: the spell checker can run in a process where the keyboard never started (another keyboard is
                // in use), so SettingsValues may not exist yet. Read the pref directly then, or no main dictionary
                // ever loads and the spell checker accepts every word.
                val useEmojiDict = Settings.getValues()?.mSuggestEmojis
                    ?: context.prefs().getBoolean(Settings.PREF_SUGGEST_EMOJIS, Defaults.PREF_SUGGEST_EMOJIS)
                val dictGroupsWithNewMainDict = locales.mapNotNull {
                    val dictionaryGroup = findDictionaryGroupWithLocale(dictionaryGroups, it)
                    if (dictionaryGroup == null) {
                        Log.w(TAG, "Expected a dictionary group for $it but none found")
                        return@mapNotNull null // This should never happen
                    }
                    if (dictionaryGroup.getDict(Dictionary.TYPE_MAIN)?.isInitialized == true) null
                    else dictionaryGroup to DictionaryFactory.createMainDictionaryCollection(context, it, useEmojiDict)
                }
                synchronized(this) {
                    dictGroupsWithNewMainDict.forEach { (dictGroup, mainDict) ->
                        dictGroup.setMainDict(mainDict)
                    }
                }

                listener?.onUpdateMainDictionaryAvailability(hasAtLeastOneInitializedMainDictionary())
                latchForWaitingLoadingMainDictionary.countDown()
                // Myna: needs every language's main dictionary, so only now, and only the keyboard's own facilitator
                // (the spell checker's may hold fewer languages)
                if (listener is LatinIME) {
                    mynaCleanUpLearnedTyposOnce(context)
                    mynaPreloadAfterMainDictionaries(context)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "could not initialize main dictionaries for $locales", e)
                latchForWaitingLoadingMainDictionary.countDown() // Myna: don't leave every lookup waiting a second
            }
        }
    }

    override fun closeDictionaries() {
        onFinishInput() // the dictionaries will save updates to file
        val dictionaryGroupsToClose: List<DictionaryGroup>
        synchronized(this) {
            dictionaryGroupsToClose = dictionaryGroups
            dictionaryGroups = listOf(DictionaryGroup())
        }
        for (dictionaryGroup in dictionaryGroupsToClose) {
            for (dictType in DictionaryFacilitator.ALL_DICTIONARY_TYPES) {
                dictionaryGroup.closeDict(dictType)
            }
        }
        synchronized(mynaHinglishLock) { // Myna
            mynaHinglish?.close()
            mynaHinglish = null
            mynaHinglishFailed = false
        }
    }

    // The main dictionaries are loaded asynchronously. Don't cache the return value of these methods.
    override fun hasAtLeastOneInitializedMainDictionary(): Boolean =
        dictionaryGroups.any { it.getDict(Dictionary.TYPE_MAIN)?.isInitialized == true }

    override fun hasAtLeastOneUninitializedMainDictionary(): Boolean =
        dictionaryGroups.any { it.getDict(Dictionary.TYPE_MAIN)?.isInitialized != true }

    @Throws(InterruptedException::class)
    override fun waitForLoadingMainDictionaries(timeout: Long, unit: TimeUnit) {
        mLatchForWaitingLoadingMainDictionaries.await(timeout, unit)
    }

    // -------------- actual dictionary stuff like getting suggestions ------------

    override fun addToUserHistory(
        suggestion: String, wasAutoCapitalized: Boolean, ngramContext: NgramContext,
        timeStampInSeconds: Long, blockPotentiallyOffensive: Boolean
    ) {
        val words = suggestion.splitOnWhitespace().dropLastWhile { it.isEmpty() }

        if (wasAutoCapitalized && !ngramContext.isBeginningOfSentenceContext)
            return // could be word caps text field, too much danger of adding wrong capitalization

        // Add word to user dictionary if it is in no other dictionary except user history dictionary (i.e. typed again).
        // Myna: HeliBoard's check (addToPersonalDictionaryIfInvalidButInHistory) needed one clearly preferred language,
        // so it never ran with English + Hinglish. Kept uses are now counted across languages in addWordToUserHistory.
        val sv = Settings.getValues()
        // Myna: a use at a sentence start counts too (HeliBoard skipped auto-capitalized words here): the counter
        // ignores case, and a word is learned in a spelling the user chose, not the keyboard's automatic capital.
        val mayLearnPersonalWord = (sv.mAddToPersonalDictionary // require the opt-in
            && sv.mAutoCorrectEnabled == sv.mAutoCorrectionEnabledPerUserSettings // don't add if user wants autocorrect but input field does not, see https://github.com/HeliBorg/HeliBoard/issues/427#issuecomment-1905438000
            && dictionaryGroups[0].hasDict(Dictionary.TYPE_USER_HISTORY) // require personalized suggestions
            && words.size == 1) // only single words

        var ngramContextForCurrentWord = ngramContext
        for (i in words.indices) {
            val currentWord = words[i]
            val wasCurrentWordAutoCapitalized = (i == 0) && wasAutoCapitalized
            val dictGroup = findDictGroupForAddingWord(currentWord, wasCurrentWordAutoCapitalized, ngramContextForCurrentWord.isBeginningOfSentenceContext)
                ?: continue
            // add to history for preferred dictionary group, to avoid mixing languages in history
            addWordToUserHistory(
                dictGroup, ngramContextForCurrentWord, currentWord,
                wasCurrentWordAutoCapitalized, timeStampInSeconds.toInt(), blockPotentiallyOffensive, mayLearnPersonalWord
            )
            ngramContextForCurrentWord = ngramContextForCurrentWord.getNextNgramContext(WordInfo(currentWord))
        }

        // increase / decrease confidence (at the end, because we use confidence to determine where to add words)
        if (words.size == 1) // ignore if more than a single word, which only happens with (badly working) spaceAwareGesture
            adjustConfidences(suggestion, wasAutoCapitalized)
    }

    private fun findDictGroupForAddingWord(word: String, wasAutoCapitalized: Boolean, isBeginningOfSentence: Boolean): DictionaryGroup? {
        if (dictionaryGroups.size == 1) return dictionaryGroups[0]
        val requiredConfidence = currentlyPreferredDictionaryGroup.confidence - 1
        val maybe = if (isBeginningOfSentence) dictionaryGroups // we expect user is more likely to switch language here, so we consider all groups
            else dictionaryGroups.filter { it.confidence >= requiredConfidence } // avoid potentially unwanted switches in the middle of a sentence
        if (maybe.isEmpty()) return null

        // if we're considering only a single locale, use that
        // this will could be unwanted if we're changing language, but also the user might want a foreign word for that language
        if (maybe.size == 1) return maybe[0]

        // we could try finding the most suitable dict group if the word was capitalized too,
        // but that's a lot of effort and danger of adding words incorrectly for little gain (todo: maybe later)
        if ((wasAutoCapitalized || isBeginningOfSentence) && Character.isUpperCase(word.codePointAt(0))) {
            // Myna: ...except for a word in no dictionary in either form: a new word typed first in a sentence was
            // never learned. It is judged without the keyboard's automatic capital, a capital typed by hand is kept.
            val inSomeDictionary = maybe.any {
                isValidWord(word, DictionaryFacilitator.ALL_DICTIONARY_TYPES, it)
                    || isValidWord(word.decapitalize(it.locale), DictionaryFacilitator.ALL_DICTIONARY_TYPES, it)
            }
            if (inSomeDictionary) return null
            val asTyped = if (wasAutoCapitalized) word.decapitalize(maybe[0].locale) else word
            return if (!MynaWordLearning.isLearnableNewWord(asTyped)) null
                else MynaWordLearning.groupForNewWord(maybe, { it.confidence },
                    { it.getSubDict(Dictionary.TYPE_USER_HISTORY)?.isInDictionary(asTyped) == true })
        }
        return maybe.filter { isValidWord(word, DictionaryFacilitator.ALL_DICTIONARY_TYPES, it) }
            .maxByOrNull { it.confidence }
            // Myna: a word in no dictionary (a name, a Hinglish spelling) was dropped here whenever two languages were
            // close in confidence (English + Hinglish nearly always are), so new words were never learned.
            ?: if (!MynaWordLearning.isLearnableNewWord(word)) null
            else MynaWordLearning.groupForNewWord(maybe, { it.confidence },
                { it.getSubDict(Dictionary.TYPE_USER_HISTORY)?.isInDictionary(word) == true })
    }

    private fun determineWordToUse(
        word: String, wasAutoCapitalizedOrIsBeginningOfSentence: Boolean, dictionaryGroup: DictionaryGroup,
        wasAutoCapitalized: Boolean = wasAutoCapitalizedOrIsBeginningOfSentence
    ): String? {
        // Check for isBeginningOfSentenceContext too, because not all text fields auto-capitalize in this case.
        // Even if the user capitalizes manually, they most likely don't want the capitalized form suggested.
        if (wasAutoCapitalizedOrIsBeginningOfSentence && Character.isUpperCase(word.codePointAt(0))) {
            val decapitalizedWord = word.decapitalize(dictionaryGroup.locale) // try undoing auto-capitalization
            val wordValid = isValidWord(word, DictionaryFacilitator.ALL_DICTIONARY_TYPES, dictionaryGroup)
            val decapitalizedValid = isValidWord(decapitalizedWord, DictionaryFacilitator.ALL_DICTIONARY_TYPES, dictionaryGroup)
            if (wordValid && !decapitalizedValid) {
                // If the word was auto-capitalized and exists only as a capitalized word in the
                // dictionary, then we must not downcase it before registering it. For example,
                // the name of the contacts in start-of-sentence position would come here with the
                // wasAutoCapitalized flag: if we downcase it, we'd register a lower-case version
                // of that contact's name which would end up popping in suggestions.
                return word
            } else if (!wordValid && decapitalizedValid) {
                // If however the word is not in the dictionary, but exists as a de-capitalized word
                // only, then we consider that was a lower-case word that had been auto-capitalized.
                // todo: in this case the capitalized word will still be in the ngram for the following words, which messes with the next word suggestions
                //  but this should be improved in the native library once we remove loading the google library
                return decapitalizedWord
            } else {
                // if both or neither are valid, we check whether any of those forms were already typed by the user
                val histDict = dictionaryGroup.getDict(Dictionary.TYPE_USER_HISTORY) ?: return null
                val wordInHistory = histDict.isInDictionary(word)
                val decapitalizedInHistory = histDict.isInDictionary(decapitalizedWord)
                if (wordInHistory && !decapitalizedInHistory) return word
                else if (!wordInHistory && decapitalizedInHistory) return decapitalizedWord
                // Myna: a new word (in no dictionary in either form) is not dropped: without the keyboard's automatic
                // capital, or as typed when the user capitalised it by hand
                if (!wordValid && MynaWordLearning.isLearnableNewWord(word))
                    return if (wasAutoCapitalized) decapitalizedWord else word
            }
            return null // can't determine reliably enough, better add nothing (wasAutoCapitalizedOrIsBeginningOfSentence is unusual anyway)
        } else {
            val lowerCasedWord = word.lowercase(dictionaryGroup.locale)
            if (lowerCasedWord == word) return word

            // HACK: We'd like to avoid adding the capitalized form of common words to the User
            // History dictionary in order to avoid suggesting them until the dictionary
            // consolidation is done.
            // TODO: Remove this hack when ready.
            // todo: this is actually pretty bad for languages with a lot of uppercase words like German
            val lowerCaseFreqInMainDict = dictionaryGroup.getDict(Dictionary.TYPE_MAIN)?.getFrequency(lowerCasedWord)
                ?: Dictionary.NOT_A_PROBABILITY
            val mainFreq = dictionaryGroup.getDict(Dictionary.TYPE_MAIN)?.getFrequency(word) ?: Dictionary.NOT_A_PROBABILITY
            return if (mainFreq < lowerCaseFreqInMainDict && lowerCaseFreqInMainDict >= CAPITALIZED_FORM_MAX_PROBABILITY_FOR_INSERT) {
                // Use lower cased word as the word can be a distracter of the popular word.
                lowerCasedWord
            } else {
                word
            }
        }
    }

    private fun addWordToUserHistory(
        dictionaryGroup: DictionaryGroup, ngramContext: NgramContext, word: String, wasAutoCapitalized: Boolean,
        timeStampInSeconds: Int, blockPotentiallyOffensive: Boolean, mayLearnPersonalWord: Boolean
    ) {
        val userHistoryDictionary = dictionaryGroup.getSubDict(Dictionary.TYPE_USER_HISTORY) ?: return

        val mainFreq = dictionaryGroup.getDict(Dictionary.TYPE_MAIN)?.getFrequency(word) ?: Dictionary.NOT_A_PROBABILITY
        if (mainFreq == 0 && blockPotentiallyOffensive)
            return
        val wordToUse = determineWordToUse(
            word,
            wasAutoCapitalized || ngramContext.isBeginningOfSentenceContext,
            dictionaryGroup,
            wasAutoCapitalized
        ) ?: return

        // We demote unrecognized words (frequency <= 0) by specifying them as "invalid".
        // We don't add words with 0-frequency (assuming they would be profanity etc.).
        val isValid = mainFreq > 0

        // Myna: a word in no language's dictionaries (personal, contacts and apps included) counts as one kept use
        // once the unlearn delay below has passed, whichever language it went to; enough uses and it is learned.
        val countAsNewWord = mayLearnPersonalWord && wordToUse.length > 1 && MynaWordLearning.isLearnableNewWord(wordToUse)
            && dictionaryGroups.none { isValidWord(wordToUse, DictionaryFacilitator.ALL_DICTIONARY_TYPES, it) }

        val ticket = MynaLearnedWords.ticket()
        var addJob: Job? = null
        addJob = scope.launch(Dispatchers.IO) {
            delay(unlearnDuration)
            synchronized(wordsWaitingForHistory) {
                if (wordsWaitingForHistory[word] == addJob)
                    wordsWaitingForHistory.remove(word)
            }
            // remove manually entered blacklisted words from blacklist for likely matching languages
            dictionaryGroups.filter { it.confidence == dictionaryGroup.confidence }.forEach {
                it.removeFromBlacklist(word)
            }

            synchronized(learningLock) {
                // Myna: removed meanwhile or Personalized suggestions went off: nothing is written, history included
                if (!isActive || !MynaLearnedWords.stillValid(ticket, wordToUse)) return@synchronized
                UserHistoryDictionary.addToDictionary(userHistoryDictionary, ngramContext, wordToUse, isValid, timeStampInSeconds)
                if (!countAsNewWord) return@synchronized
                // Myna: a missed typo of a common word ("tommorow") is not learned by being kept: only explicitly
                if (mynaLooksLikeTypo(wordToUse)) return@synchronized
                val spelling = MynaLearnedWords.countKeptUse(wordToUse, spellingKnown = !wasAutoCapitalized, t = ticket)
                if (spelling != null) learnPersonalWord(spelling, ticket)
            }
        }
        // we use the original word, because that's the one that is "unlearned" when the user corrects the word
        synchronized(wordsWaitingForHistory) { wordsWaitingForHistory[word] = addJob }
    }

    /** Myna: [MynaWordLearning.looksLikeTypoOfCommonWord] with the active main dictionaries. Off the main thread. */
    private fun mynaLooksLikeTypo(word: String): Boolean = MynaWordLearning.looksLikeTypoOfCommonWord(word,
        frequency = { mynaMainFrequency(it) },
        isHinglish = { w ->
            // with Hinglish on its words are in a main dictionary and never get here: whatever does is not Hinglish.
            // (2.7: this said the opposite, so with Hinglish on every typo kept twice was learned and protected for good)
            dictionaryGroups.none { it.locale.language == "hi" }
                && mynaContext?.let { mynaBundledHinglish(it) }?.isValidWord(w) == true
        })

    /**
     * Myna: [word] is the user's own: it goes to Myna's personal store for all languages (never Android's personal
     * dictionary, so a removal never touches the user's own rows there) and is never autocorrected away again. Its
     * count is dropped only once both are saved (a process kill before that leaves it to the next use). Call off the
     * main thread, under [learningLock].
     */
    private fun learnPersonalWord(word: String, ticket: MynaLearnedWords.Ticket) {
        if (!MynaLearnedWords.protect(word, ticket)) return
        if (MynaLearnedWords.addLearnedWord(word, ticket)) MynaLearnedWords.doneCounting(word)
    }

    override fun learnUndoneAutoCorrection(
        typedWord: String, wasAutoCapitalized: Boolean, ngramContext: NgramContext, timeStampInSeconds: Long,
        addToPersonalDictionary: Boolean
    ) {
        // Myna: the user backspaced an autocorrection and kept what they typed. HeliBoard only cancelled learning the
        // correction, so the same correction came back every time. Now the typed word is protected from autocorrect,
        // goes to user history as a valid word (suggested from now on, a strong signal), and, with the setting on,
        // to the personal dictionary.
        val word = typedWord.trim()
        if (!MynaWordLearning.isLearnableNewWord(word)) return
        // With Personalized suggestions off (no user history), nothing is learned from typing, this included.
        if (!dictionaryGroups[0].hasDict(Dictionary.TYPE_USER_HISTORY) || !MynaLearnedWords.learningAllowed()) return
        val isBeginningOfSentence = ngramContext.isBeginningOfSentenceContext
        val dictGroup = findDictGroupForAddingWord(word, wasAutoCapitalized, isBeginningOfSentence)
            ?: currentlyPreferredDictionaryGroup
        val wordToUse = determineWordToUse(word, wasAutoCapitalized || isBeginningOfSentence, dictGroup, wasAutoCapitalized)
            ?: if (wasAutoCapitalized) word.decapitalize(dictGroup.locale) else word
        val historyDict = dictGroup.getSubDict(Dictionary.TYPE_USER_HISTORY)
        val ticket = MynaLearnedWords.ticket()
        scope.launch(Dispatchers.IO) {
            synchronized(learningLock) {
                // removed or opted out meanwhile: nothing is written (each write below checks again)
                if (!MynaLearnedWords.protect(wordToUse, ticket)) return@synchronized
                if (historyDict != null) {
                    dictGroup.removeFromBlacklist(wordToUse)
                    UserHistoryDictionary.addToDictionary(historyDict, ngramContext, wordToUse, true, timeStampInSeconds.toInt())
                }
                val alreadyKnown = isValidWord(wordToUse, arrayOf(Dictionary.TYPE_USER), dictGroup)
                if (addToPersonalDictionary && !alreadyKnown && historyDict != null)
                    MynaLearnedWords.addLearnedWord(wordToUse, ticket)
            }
        }
    }

    override fun adjustConfidences(word: String, wasAutoCapitalized: Boolean) {
        if (dictionaryGroups.size == 1 || word.contains(Constants.WORD_SEPARATOR))
            return

        // if the exact word is in contacts or apps, do nothing because it's in all dict groups
        // increasing all confidences may result in more prominent suggestions for currently unwanted locales
        // (ideally: same if the word is in the no-language personal dict, but we don't have that information ready)
        if (isValidWord(word, arrayOf(Dictionary.TYPE_APPS, Dictionary.TYPE_CONTACTS), dictionaryGroups[0]))
            return

        // if suggestion was auto-capitalized, check against both the suggestion and the de-capitalized suggestion
        val decapitalizedSuggestion = if (wasAutoCapitalized) word.decapitalize(currentLocale) else word
        val validWord = dictionaryGroups.map { isValidWord(word, DictionaryFacilitator.ALL_DICTIONARY_TYPES, it) }
        dictionaryGroups.forEach {
            if (isValidWord(word, DictionaryFacilitator.ALL_DICTIONARY_TYPES, it)) {
                it.increaseConfidence()
                return@forEach
            }
            // also increase confidence if suggestion was auto-capitalized and the lowercase variant it valid
            if (wasAutoCapitalized && isValidWord(decapitalizedSuggestion, DictionaryFacilitator.ALL_DICTIONARY_TYPES, it)) {
                it.increaseConfidence()
            } else {
                it.decreaseConfidence()
                if (validWord.any { it })
                    it.decreaseConfidence() // if the word is valid in another language decrease confidence even more
            }
        }
    }

    /** the dictionaryGroup with most confidence, first group when tied  */
    private val currentlyPreferredDictionaryGroup: DictionaryGroup get() = dictionaryGroups.maxBy { it.confidence }

    override fun unlearnFromUserHistory(word: String, ngramContext: NgramContext,
                    timeStampInSeconds: Long, event: DictionaryFacilitator.UnlearnEvent) {
        val job = synchronized(wordsWaitingForHistory) { wordsWaitingForHistory.remove(word) } ?: return
        job.cancel()
    }

    // TODO: Revise the way to fusion suggestion results.
    override fun getSuggestionResults(
        composedData: ComposedData, ngramContext: NgramContext, keyboard: Keyboard,
        settingsValuesForSuggestion: SettingsValuesForSuggestion, sessionId: Int, inputStyle: InputStyle
    ): SuggestionResults {
        val proximityInfoHandle = keyboard.proximityInfo.nativeProximityInfo
        val weightOfLangModelVsSpatialModel = floatArrayOf(Dictionary.NOT_A_WEIGHT_OF_LANG_MODEL_VS_SPATIAL_MODEL)

        val waitForOtherDicts = if (dictionaryGroups.size == 1) null else CountDownLatch(dictionaryGroups.size - 1)
        val suggestionsArray = Array<List<SuggestedWordInfo>?>(dictionaryGroups.size) { null }
        for (i in 1..dictionaryGroups.lastIndex) {
            scope.launch {
                suggestionsArray[i] = getSuggestions(composedData, ngramContext, settingsValuesForSuggestion, sessionId,
                    proximityInfoHandle, weightOfLangModelVsSpatialModel, dictionaryGroups[i])
                waitForOtherDicts?.countDown()
            }
        }
        suggestionsArray[0] = getSuggestions(composedData, ngramContext, settingsValuesForSuggestion, sessionId,
            proximityInfoHandle, weightOfLangModelVsSpatialModel, dictionaryGroups[0])
        val suggestionResults = SuggestionResults(
            SuggestedWords.MAX_SUGGESTIONS, ngramContext, false
        )
        waitForOtherDicts?.await()

        suggestionsArray.forEach {
            if (it == null) return@forEach
            suggestionResults.addAll(it)
        }

        includeAtLeastTwoWordSuggestions(suggestionResults, suggestionsArray, composedData.mTypedWord)

        return suggestionResults
    }

    private fun getSuggestions(
        composedData: ComposedData, ngramContext: NgramContext,
        settingsValuesForSuggestion: SettingsValuesForSuggestion, sessionId: Int,
        proximityInfoHandle: Long, weightOfLangModelVsSpatialModel: FloatArray, dictGroup: DictionaryGroup
    ): List<SuggestedWordInfo> {
        val suggestions = ArrayList<SuggestedWordInfo>()
        val weightForLocale = dictGroup.getWeightForLocale(dictionaryGroups, composedData.mIsBatchMode)
        for (dictType in DictionaryFacilitator.ALL_DICTIONARY_TYPES) {
            val dictionary = dictGroup.getDict(dictType) ?: continue
            val dictionarySuggestions = dictionary.getSuggestions(composedData, ngramContext, proximityInfoHandle,
                settingsValuesForSuggestion, sessionId, weightForLocale, weightOfLangModelVsSpatialModel
            ) ?: continue

            // For some reason "garbage" words are produced when glide typing. For user history
            // and main dictionaries we can filter them out by checking whether the dictionary
            // actually contains the word. But personal and addon dictionaries may contain shortcuts,
            // which do not pass an isInDictionary check (e.g. emojis).
            // (if the main dict contains shortcuts to non-words, this will break!)
            val checkForGarbage = composedData.mIsBatchMode && (dictType == Dictionary.TYPE_USER_HISTORY || dictType == Dictionary.TYPE_MAIN)

            for (info in dictionarySuggestions) {
                val word = info.word
                if (isBlacklisted(word) || SupportedEmojis.isUnsupported(word)) // don't add blacklisted words and unsupported emojis
                    continue
                // Myna 2.7: a typo that came in with an imported chat is no word: not suggested, and corrected when typed
                if (mynaIsImportedTypo(word) && info.sourceDict.mDictType != Dictionary.TYPE_MAIN)
                    continue
                // Myna 2.7: nor does a typo become a word by having been typed before
                if (info.sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY && mynaIsTypoInHistory(word))
                    continue
                if (checkForGarbage
                    // consider the user might use custom main dictionary containing shortcuts
                    //  assume this is unlikely to happen, and take care about common shortcuts that are not actual words (emoji, symbols)
                    && word.length > 2 // should exclude most symbol shortcuts
                    && info.sourceDict.mDictType == dictType // dictType is always main, but info.mSourceDict.mDictType contains the actual dict (main dict is a dictionary group)
                    && !mightBeEmoji(word) // simplified check for performance reasons
                    && !dictionary.isInDictionary(word)
                )
                    continue

                if (word.length == 1 && info.sourceDict.mDictType == Dictionary.TYPE_EMOJI && !StringUtils.mightBeEmoji(word[0].code))
                    continue

                suggestions.add(info)
            }
        }
        return suggestions
    }

    // Spell checker is using this, and has its own instance of DictionaryFacilitatorImpl,
    // meaning that it always has default mConfidence. So we cannot choose to only check preferred
    // locale, and instead simply return true if word is in any of the available dictionaries
    override fun isValidSpellingWord(word: String): Boolean =
        dictionaryGroups.any { isValidWord(word, DictionaryFacilitator.ALL_DICTIONARY_TYPES, it) }

    // this is unused, so leave it for now (redirecting to isValidWord seems to defeat the purpose...)
    override fun isValidSuggestionWord(word: String): Boolean {
        return isValidWord(word, DictionaryFacilitator.ALL_DICTIONARY_TYPES, dictionaryGroups[0])
    }

    // Myna: used by aim assist, which never replaces the user's own words
    override fun isInPersonalDictionaryOrContacts(word: String): Boolean {
        // in any capitalization: contacts keep their spelling ("May"), the user may type "may" mid-sentence
        val types = arrayOf(Dictionary.TYPE_USER, Dictionary.TYPE_CONTACTS)
        val forms = MynaWordLearning.caseForms(word, getMainLocale())
        return dictionaryGroups.any { group -> forms.any { isValidWord(it, types, group) } }
    }

    /**
     * Myna: [MynaTypoCleanup], once per install, when every language's main dictionary has loaded (a missing one could
     * make a real word look like a typo). Protected words that are classic typos are forgotten (protection, kept count,
     * Myna's personal store) and leave user history. Backups first; only counts are logged.
     */
    private fun mynaCleanUpLearnedTyposOnce(context: Context) {
        val prefs = context.prefs()
        if (prefs.getBoolean(MynaTypoCleanup.PREF_DONE, false)) return
        if (dictionaryGroups.any { it.getDict(Dictionary.TYPE_MAIN)?.isInitialized != true }) return
        synchronized(mynaCleanupLock) {
            if (prefs.getBoolean(MynaTypoCleanup.PREF_DONE, false)) return
            val words = MynaLearnedWords.protectedWords()
            if (words.isEmpty()) { prefs.edit().putBoolean(MynaTypoCleanup.PREF_DONE, true).apply(); return }
            val mainTypes = arrayOf(Dictionary.TYPE_MAIN, Dictionary.TYPE_CONTACTS, Dictionary.TYPE_APPS)
            val locale = getMainLocale()
            val groups = dictionaryGroups
            // Myna: Hinglish words are one slip from common English words ("woh"/"who", "kuch"/"much", "tere"/"here"):
            // when Hinglish is not an enabled language, its built-in dictionary is still asked, so they are kept
            // (the same copy careful autocorrect and learning use, loaded once)
            val hinglishActive = groups.any { it.locale.language == "hi" }
            val hinglish = if (hinglishActive) null else mynaBundledHinglish(context)
            if (!hinglishActive && hinglish == null) {
                // Myna: without it Hinglish words would look like typos: nothing is removed and the clean-up is not
                // marked done; it is tried again at a later start, a few times at most (then given up, nothing removed)
                if (mynaCleanupTriedThisProcess) return
                mynaCleanupTriedThisProcess = true
                val tries = prefs.getInt(MynaTypoCleanup.PREF_TRIES, 0) + 1
                val giveUp = tries >= MynaTypoCleanup.MAX_TRIES
                val editor = prefs.edit().putInt(MynaTypoCleanup.PREF_TRIES, tries)
                if (giveUp) editor.putBoolean(MynaTypoCleanup.PREF_DONE, true)
                editor.apply()
                Log.w(TAG, "typo clean-up: the Hinglish dictionary did not load, " + if (giveUp) "given up" else "will retry")
                return
            }
            if (!MynaLearnedWords.backUpBeforeCleanup()) { Log.w(TAG, "typo clean-up: backup failed, skipped"); return }
            // Myna: words the user imported (vocabulary sync, Gboard / WhatsApp / word-list import) are his, not typos
            val vocabulary = mynaVocabularyWords(context)
            val typos = words.filter { word ->
                !MynaLearnedWords.wasImported(word) && MynaWordLearning.key(word) !in vocabulary &&
                MynaTypoCleanup.isImportedTypo(word,
                    isDictionaryWord = { w ->
                        val forms = MynaWordLearning.caseForms(w, locale)
                        groups.any { g -> forms.any { isValidWord(it, mainTypes, g) } }
                            || (hinglish != null && forms.any { hinglish.isValidWord(it) })
                    },
                    frequency = { w -> groups.maxOfOrNull { it.getDict(Dictionary.TYPE_MAIN)?.getFrequency(w) ?: -1 } ?: -1 })
            }
            // Myna: what leaves user history (and the rest) is written down first; without that record, nothing goes.
            // The user-history entries are recorded too ("history<TAB>language<TAB>word"), so they can be restored
            val historyRemovals = typos.flatMap { w ->
                groups.filter { it.getSubDict(Dictionary.TYPE_USER_HISTORY)?.isInDictionary(w) == true }
                    .map { MynaTypoCleanup.historyRecord(it.locale.toLanguageTag(), w) }
            }
            if (typos.isNotEmpty() && !MynaLearnedWords.recordCleanupRemovals(typos + historyRemovals)) {
                Log.w(TAG, "typo clean-up: could not record the removals, skipped"); return
            }
            synchronized(learningLock) {
                for (word in typos) {
                    for (group in groups) group.getSubDict(Dictionary.TYPE_USER_HISTORY)?.removeUnigramEntryDynamically(word)
                    MynaLearnedWords.forget(word)
                }
            }
            Log.i(TAG, "typo clean-up: dropped ${typos.size} of ${words.size} protected words")
            prefs.edit().putBoolean(MynaTypoCleanup.PREF_DONE, true).apply()
        }
    }

    /** Myna: the words the app's vocabulary sync handed to the keyboard (com.aniket.voicebubble.Vocabulary), by key. */
    private fun mynaVocabularyWords(context: Context): Set<String> = runCatching {
        val a = org.json.JSONArray(context.getSharedPreferences("vocabulary", Context.MODE_PRIVATE).getString("synced", "[]"))
        (0 until a.length()).mapTo(HashSet()) { MynaWordLearning.key(a.optString(it)) }
    }.getOrDefault(emptySet())

    // Myna: careful autocorrect's "a word in any language is not a typo"
    override fun isWordInAnyLanguageAnyCase(word: String): Boolean {
        if (word.isEmpty()) return false
        val types = if (mynaIsImportedTypo(word)) arrayOf(Dictionary.TYPE_MAIN, Dictionary.TYPE_CONTACTS, Dictionary.TYPE_APPS)
            else arrayOf(Dictionary.TYPE_MAIN, Dictionary.TYPE_USER, Dictionary.TYPE_CONTACTS, Dictionary.TYPE_APPS)
        val forms = MynaWordLearning.caseForms(word, getMainLocale())
        return dictionaryGroups.any { group -> forms.any { isValidWord(it, types, group) } }
    }

    /**
     * Myna 2.7: [word], known only from the user's typing history, is a careless spelling of a common word ("seperate").
     * Everything typed goes into that history, so a typo missed once came back from it as an exact match, counted as a word
     * and was never corrected again: autocorrect got worse with every day of use. Not when the user made it a word: undid
     * its correction, or picked it (protected), or added it. Answers are kept, this is asked on every key.
     */
    private fun mynaIsTypoInHistory(word: String): Boolean {
        if (MynaLearnedWords.isProtectedFromAutoCorrection(word)) return false
        val key = MynaWordLearning.key(word)
        synchronized(mynaHistoryTypos) { mynaHistoryTypos[key]?.let { return it } }
        val typo = !isWordInAnyLanguageAnyCase(word) && mynaLooksLikeTypo(key)
        synchronized(mynaHistoryTypos) { mynaHistoryTypos[key] = typo }
        return typo
    }
    private val mynaHistoryTypos = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 400
    }

    // ---- Myna 2.7: typos among the imported words. The WhatsApp import used to add every unknown word written twice in a
    // chat, by anyone in it, to the personal dictionary, and personal words are never autocorrected. The rows stay where
    // they are (they are the user's); the keyboard only stops taking these few for words.
    @Volatile private var mynaImportedTypos: Set<String> = emptySet()

    private fun mynaIsImportedTypo(word: String): Boolean =
        mynaImportedTypos.isNotEmpty() && MynaWordLearning.key(word) in mynaImportedTypos
            && !MynaLearnedWords.isProtectedFromAutoCorrection(word)

    /** Finds them, after the main dictionaries loaded (again after a change of language or an import). Off the main thread. */
    private fun mynaFindImportedTypos(context: Context) {
        synchronized(mynaHistoryTypos) { mynaHistoryTypos.clear() } // other dictionaries: other answers
        val words = MynaLearnedWords.importedAndPersonalWords()
        if (words.isEmpty()) { mynaImportedTypos = emptySet(); return }
        val groups = dictionaryGroups
        val hinglish = if (groups.any { it.locale.language == "hi" }) null else mynaBundledHinglish(context) ?: return
        val vocabulary = mynaVocabularyWords(context)
        val locale = getMainLocale()
        val types = arrayOf(Dictionary.TYPE_MAIN, Dictionary.TYPE_CONTACTS, Dictionary.TYPE_APPS)
        val typos = words.filterTo(HashSet()) { w ->
            w !in vocabulary && MynaTypoCleanup.isImportedTypo(w,
                isDictionaryWord = { x -> MynaWordLearning.caseForms(x, locale).any { f -> groups.any { g -> isValidWord(f, types, g) } || hinglish?.isValidWord(f) == true } },
                frequency = { x -> mynaMainFrequency(x) })
        }
        mynaImportedTypos = typos
        Log.i(TAG, "imported words: ${typos.size} of ${words.size} are typos of common words, not treated as words")
    }

    /**
     * Myna: right after the main dictionaries loaded, in the background: the bundled Hinglish dictionary (careful
     * autocorrect checks it, so "yaar" is not "year" for the first word after a restart) and the emoji keyword index
     * (an emoji for the first word too). Both are loaded once per process; this only starts them earlier.
     */
    private fun mynaPreloadAfterMainDictionaries(context: Context) {
        val app = context.applicationContext ?: context
        if (mynaHinglish == null && !mynaHinglishLoading && dictionaryGroups.none { it.locale.language == "hi" }) {
            mynaHinglishLoading = true
            scope.launch(Dispatchers.IO) {
                try { mynaBundledHinglish(app) } finally { mynaHinglishLoading = false }
            }
        }
        runCatching { helium314.keyboard.latin.suggestions.MynaEmojiSuggest.preload(app) }
        scope.launch(Dispatchers.IO) { runCatching { mynaFindImportedTypos(app) }.onFailure { Log.w(TAG, "imported typos: ${it.javaClass.simpleName}") } }
    }

    /**
     * Myna: [runs] of words the user wrote but did not type key by key (a kept dictation, own chat messages), each
     * (words, starts a sentence), straight into user history ([MynaHistoryFeed], on its background thread). Unlike
     * typing ([addToUserHistory]) there is no 25 s delay and no coroutine per word: nothing here is ever "unlearned" by
     * a backspace. As for any run of several typed words, nothing is learned as a new personal word. [stillAllowed] is
     * asked between runs (personalisation may go off meanwhile).
     */
    fun mynaAddRunsToUserHistory(runs: List<Pair<List<String>, Boolean>>, timeStampInSeconds: Long,
                                 blockPotentiallyOffensive: Boolean, stillAllowed: () -> Boolean) {
        val ticket = MynaLearnedWords.ticket()
        for ((words, startsSentence) in runs) {
            if (!stillAllowed()) return
            var ngramContext = if (startsSentence) NgramContext.BEGINNING_OF_SENTENCE else NgramContext.EMPTY_PREV_WORDS_INFO
            for (word in words) {
                if (word.isEmpty()) continue
                val group = findDictGroupForAddingWord(word, false, ngramContext.isBeginningOfSentenceContext)
                val history = group?.getSubDict(Dictionary.TYPE_USER_HISTORY)
                if (group != null && history != null) {
                    val mainFreq = group.getDict(Dictionary.TYPE_MAIN)?.getFrequency(word) ?: Dictionary.NOT_A_PROBABILITY
                    val wordToUse = if (mainFreq == 0 && blockPotentiallyOffensive) null
                        else determineWordToUse(word, ngramContext.isBeginningOfSentenceContext, group, false)
                    if (wordToUse != null) {
                        dictionaryGroups.filter { it.confidence == group.confidence }.forEach { it.removeFromBlacklist(word) }
                        synchronized(learningLock) {
                            if (MynaLearnedWords.stillValid(ticket, wordToUse))
                                UserHistoryDictionary.addToDictionary(history, ngramContext, wordToUse, mainFreq > 0, timeStampInSeconds.toInt())
                        }
                    }
                }
                ngramContext = ngramContext.getNextNgramContext(NgramContext.WordInfo(word))
            }
        }
    }

    // Myna: e.g. the contraction table (MynaContractions) applies only with English on
    override fun mynaHasLanguage(language: String): Boolean = dictionaryGroups.any { it.locale.language == language }

    // Myna: careful autocorrect leaves Hinglish words alone even with Hinglish off ("yaar" is not "year", "kuch" not
    // "much"): Myna's users type Hinglish. Only common ones (MYNA_HINGLISH_MIN_FREQUENCY: yaar 173, kuch 183): with every
    // Hinglish word the benchmark lost 1.7% of English fixes (an English slip often spells a rare Hinglish word), from
    // 150 on none (design/gboard-parity/bench/RESULTS-typing.md). The bundled dictionary is loaded once, in the
    // background, on first use.
    override fun mynaIsBundledHinglishWord(word: String): Boolean {
        if (word.isEmpty() || dictionaryGroups.any { it.locale.language == "hi" }) return false
        val dict = mynaHinglish
        if (dict == null) {
            val context = mynaContext ?: return false
            if (!mynaHinglishLoading) {
                mynaHinglishLoading = true
                scope.launch(Dispatchers.IO) {
                    try { mynaBundledHinglish(context) } finally { mynaHinglishLoading = false }
                }
            }
            return false
        }
        return MynaWordLearning.caseForms(word, getMainLocale()).any { dict.getFrequency(it) >= MYNA_HINGLISH_MIN_FREQUENCY }
    }

    /**
     * Myna: the bundled Hinglish dictionary (Hinglish need not be an active language), loaded once and kept: shared by
     * careful autocorrect, word learning and the typo clean-up. Blocks while it loads: call off the main thread. Loads
     * of one language take turns (DictionaryFactory), so this never races the keyboard's own loads.
     */
    private fun mynaBundledHinglish(context: Context): Dictionary? = synchronized(mynaHinglishLock) {
        mynaHinglish?.let { return@synchronized it }
        if (mynaHinglishFailed) return@synchronized null
        val dict = runCatching {
            DictionaryFactory.createMainDictionaryCollection(context, MYNA_HINGLISH, false)
        }.onFailure { Log.w(TAG, "could not load the bundled Hinglish dictionary") }.getOrNull()
        // Myna: a missing or half-extracted asset gives an empty collection that knows no word: that is a failure too
        // (the typo clean-up would take every Hinglish word for a typo)
        if (dict == null || !MynaTypoCleanup.hinglishLoaded { dict.getFrequency(it) }) {
            if (dict != null) Log.w(TAG, "the bundled Hinglish dictionary is empty")
            runCatching { dict?.close() }
            mynaHinglishFailed = true
            return@synchronized null
        }
        mynaHinglish = dict
        dict
    }

    // Myna: which language the last words were written in ("teh" after Hinglish words is "yeh", else "the")
    override fun mynaLanguageOfWords(words: List<String>): Locale? {
        val groups = dictionaryGroups
        if (groups.size < 2 || words.isEmpty()) return null
        val counts = IntArray(groups.size)
        val types = arrayOf(Dictionary.TYPE_MAIN)
        for (w in words) {
            if (w.isEmpty()) continue
            val forms = MynaWordLearning.caseForms(w, getMainLocale())
            val holders = groups.indices.filter { i -> forms.any { isValidWord(it, types, groups[i]) } }
            if (holders.size == 1) counts[holders[0]]++
        }
        val best = counts.max()
        if (best == 0 || counts.count { it == best } > 1) return null
        return groups[counts.indexOf(best)].locale
    }

    override fun mynaMainLanguagesOf(word: String): Set<String> {
        if (word.isEmpty()) return emptySet()
        val types = arrayOf(Dictionary.TYPE_MAIN)
        val forms = MynaWordLearning.caseForms(word, getMainLocale())
        return dictionaryGroups.filter { g -> forms.any { isValidWord(it, types, g) } }.mapTo(HashSet()) { it.locale.language }
    }

    override fun mynaMainFrequency(word: String): Int =
        dictionaryGroups.maxOfOrNull { it.getDict(Dictionary.TYPE_MAIN)?.getFrequency(word) ?: -1 } ?: -1

    // todo: move into dictionaryGroup?
    private fun isValidWord(word: String, dictionariesToCheck: Array<String>, dictionaryGroup: DictionaryGroup): Boolean {
        if (word.isEmpty() || dictionaryGroup.isBlacklisted(word)) return false
        return dictionariesToCheck.any { dictionaryGroup.getDict(it)?.isValidWord(word) == true }
    }

    private fun isBlacklisted(word: String): Boolean = dictionaryGroups.any { it.isBlacklisted(word) }

    override fun removeWord(word: String) {
        for (dictionaryGroup in dictionaryGroups) {
            dictionaryGroup.removeWord(word)
        }
        // Myna: a kept use still waiting to be counted must not bring the word back: cancel it (any capitalization,
        // counts ignore case), then remove protection, count and Myna's personal-dictionary entry, in turn with
        // learning writes (learningLock), so one already running finishes first and is undone.
        val key = MynaWordLearning.key(word)
        synchronized(wordsWaitingForHistory) {
            wordsWaitingForHistory.keys.filter { MynaWordLearning.key(it) == key }
                .forEach { wordsWaitingForHistory.remove(it)?.cancel() }
        }
        // Under the lock, after any write already running: it is taken out of user history again (a write queued
        // before this removal is then refused by its ticket), and Myna forgets it.
        scope.launch(Dispatchers.IO) {
            synchronized(learningLock) {
                for (group in dictionaryGroups) group.getSubDict(Dictionary.TYPE_USER_HISTORY)?.removeUnigramEntryDynamically(word)
                MynaLearnedWords.forget(word)
            }
        }
    }

    override fun clearUserHistoryDictionary(context: Context) {
        // Myna: what Myna learned from typing goes too, and learning still queued is dropped (its tickets go stale)
        synchronized(wordsWaitingForHistory) {
            wordsWaitingForHistory.values.forEach { it.cancel() }
            wordsWaitingForHistory.clear()
        }
        for (dictionaryGroup in dictionaryGroups) {
            dictionaryGroup.getSubDict(Dictionary.TYPE_USER_HISTORY)?.clear()
        }
        scope.launch(Dispatchers.IO) {
            synchronized(learningLock) {
                MynaLearnedWords.clearLearning()
                // again, after any history write that was already running when the clear began
                for (group in dictionaryGroups) group.getSubDict(Dictionary.TYPE_USER_HISTORY)?.clear()
            }
        }
    }

    override fun localesAndConfidences(): String? {
        if (dictionaryGroups.size < 2) return null
        return dictionaryGroups.joinToString(", ") { "${it.locale} ${it.confidence}" }
    }

    override fun getDictionaryStats(context: Context): List<DictionaryStats> =
        DictionaryFacilitator.DYNAMIC_DICTIONARY_TYPES.flatMap { dictType ->
            dictionaryGroups.mapNotNull { it.getSubDict(dictType)?.dictionaryStats }
        }

    companion object {
        private val TAG = DictionaryFacilitatorImpl::class.java.simpleName
        private val mynaCleanupLock = Any() // Myna: one typo clean-up at a time
        @Volatile private var mynaCleanupTriedThisProcess = false // Myna: a failed try counts once per start
        private val MYNA_HINGLISH: Locale = Locale.forLanguageTag("hi-Latn") // Myna: the bundled Hinglish dictionary
        private const val MYNA_HINGLISH_MIN_FREQUENCY = 150 // Myna: see mynaIsBundledHinglishWord

        // HACK: This threshold is being used when adding a capitalized entry in the User History dictionary.
        private const val CAPITALIZED_FORM_MAX_PROBABILITY_FOR_INSERT = 140

        private fun createSubDict(
            dictType: String, context: Context, locale: Locale, dictFile: File?, dictNamePrefix: String
        ): ExpandableBinaryDictionary? {
            try {
                return when (dictType) {
                    Dictionary.TYPE_USER_HISTORY -> UserHistoryDictionary.getDictionary(context, locale)
                    Dictionary.TYPE_USER -> UserBinaryDictionary.getDictionary(context, locale, dictFile, dictNamePrefix)
                    Dictionary.TYPE_CONTACTS -> ContactsBinaryDictionary.getDictionary(context, locale, dictFile, dictNamePrefix)
                    Dictionary.TYPE_APPS -> AppsBinaryDictionary.getDictionary(context, locale, dictFile, dictNamePrefix)
                    else -> throw IllegalArgumentException("unknown dictionary type $dictType")
                }
            } catch (e: SecurityException) {
                Log.e(TAG, "Cannot create dictionary: $dictType", e)
            } catch (e: IllegalArgumentException) {
                Log.e(TAG, "Cannot create dictionary: $dictType", e)
            }
            return null
        }

        private fun findDictionaryGroupWithLocale(dictGroups: List<DictionaryGroup>?, locale: Locale): DictionaryGroup? {
            return dictGroups?.firstOrNull { it.locale == locale }
        }

        private fun getUsedLocales(mainLocale: Locale, context: Context): Collection<Locale> {
            val locales = hashSetOf(mainLocale)
            // adding secondary locales is a bit tricky since they depend on the subtype
            // but usually this is called with the selected subtype locale
            val selectedSubtype = SubtypeSettings.getSelectedSubtype(context.prefs())
            if (selectedSubtype.locale() == mainLocale) {
                locales.addAll(getSecondaryLocales(selectedSubtype.extraValue))
            } else {
                // probably we're called from the spell checker when using a different app as keyboard
                // so best bet is adding all secondary locales for matching main locale
                SubtypeSettings.getEnabledSubtypes(false).forEach {
                    if (it.locale() == mainLocale)
                        locales.addAll(getSecondaryLocales(it.extraValue))
                }
            }
            return locales
        }

        /** Include at least two non-emoji, non-typed word results if possible, so that the first two shown suggestions can be non-emoji */
        private fun includeAtLeastTwoWordSuggestions(
            suggestionResults: SuggestionResults,
            suggestionsArray: Array<List<SuggestedWordInfo>?>,
            typedWord: String
        ) {
            if (suggestionResults.size <= 2) return
            var nonEmojiNonTypedWordCount = 0
            suggestionResults.forEach {
                if (isEmojiOrTypedWord(it, typedWord)) return@forEach
                ++nonEmojiNonTypedWordCount
                if (nonEmojiNonTypedWordCount >= 2) return
            }
            val allResults = SuggestionResults(Int.MAX_VALUE, NgramContext.EMPTY_PREV_WORDS_INFO, false)
            suggestionsArray.forEach {
                if (it == null) return@forEach
                allResults.addAll(it)
            }
            var addedWord: String? = null
            for (i in 0 until 2 - nonEmojiNonTypedWordCount) {
                val firstNonEmojiNonTypedWord = allResults.firstOrNull {
                    !suggestionResults.contains(it) && !isEmojiOrTypedWord(it, typedWord)
                        && addedWord?.compareTo(it.word, true) != 0
                } ?: continue
                // The conditions above guarantee that there are at least two EmojiOrTypedWord items
                val lastEmojiOrTypedWord = suggestionResults.last { isEmojiOrTypedWord(it, typedWord) }
                suggestionResults.remove(lastEmojiOrTypedWord)
                suggestionResults.add(firstNonEmojiNonTypedWord)
                addedWord = firstNonEmojiNonTypedWord.word
            }
        }

        private fun isEmojiOrTypedWord(info: SuggestedWordInfo, typedWord: String): Boolean =
            info.isEmoji || info.word.compareTo(typedWord, true) == 0
    }
}

/** A group of dictionaries that work together for a single language. */
private class DictionaryGroup(
    val locale: Locale = Locale(""),
    private var mainDict: Dictionary? = null,
    subDicts: Map<String, ExpandableBinaryDictionary> = emptyMap(),
    context: Context? = null
) {
    private val subDicts: ConcurrentHashMap<String, ExpandableBinaryDictionary> = ConcurrentHashMap(subDicts)

    /** Removes a word from all dictionaries in this group. If the word is in a read-only dictionary, it is blacklisted. */
    fun removeWord(word: String) {
        // remove from user history
        getSubDict(Dictionary.TYPE_USER_HISTORY)?.removeUnigramEntryDynamically(word)

        // and from personal dictionary
        getSubDict(Dictionary.TYPE_USER)?.removeUnigramEntryDynamically(word)

        val contactsDict = getSubDict(Dictionary.TYPE_CONTACTS)
        if (contactsDict != null && contactsDict.isInDictionary(word)) {
            contactsDict.removeUnigramEntryDynamically(word) // will be gone until next reload of dict
            addToBlacklist(word)
            return
        }

        val appsDict = getSubDict(Dictionary.TYPE_APPS)
        if (appsDict != null && appsDict.isInDictionary(word)) {
            appsDict.removeUnigramEntryDynamically(word) // will be gone until next reload of dict
            addToBlacklist(word)
            return
        }

        val mainDict = mainDict ?: return
        if (mainDict.isValidWord(word)) {
            addToBlacklist(word)
            return
        }

        val lowercase = word.lowercase(locale)
        if (getDict(Dictionary.TYPE_MAIN)!!.isValidWord(lowercase)) {
            addToBlacklist(lowercase)
        }
    }

    // --------------- Confidence for multilingual typing -------------------

    // Confidence that the most probable language is actually the language the user is
    // typing in. For now, this is simply the number of times a word from this language
    // has been committed in a row, with an exception when typing a single word not contained
    // in this language.
    var confidence = 1

    // allow to go above max confidence, for better determination of currently preferred language
    // when decreasing confidence or getting weight factor, limit to maximum
    fun increaseConfidence() {
        confidence += 1
    }

    // If confidence is above max, drop to max confidence. This does not change weights and
    // allows conveniently typing single words not in the dictionary without affecting suggestions
    // however, when the word is valid in a different active language, this is called twice to allow for better switching
    fun decreaseConfidence() {
        if (confidence > MAX_CONFIDENCE) confidence = MAX_CONFIDENCE
        else if (confidence > 0) {
            confidence -= 1
        }
    }

    fun getWeightForLocale(groups: List<DictionaryGroup>, isGesturing: Boolean) =
        getWeightForLocale(groups, if (isGesturing) 0.05f else 0.15f)

    // might need some more tuning
    fun getWeightForLocale(groups: List<DictionaryGroup>, step: Float): Float {
        if (groups.size == 1) return 1f
        if (confidence < 2) return 1f - step * (MAX_CONFIDENCE - confidence)
        for (group in groups) {
            if (group !== this && group.confidence >= confidence) return 1f - step / 2f
        }
        return 1f
    }

    // --------------- Blacklist -------------------

    private val scope = CoroutineScope(Dispatchers.IO)

    // words cannot be (permanently) removed from some dictionaries, so we use a blacklist for "removing" words
    private val blacklistFile = if (context?.filesDir == null) null
    else {
        val file = File(context.filesDir.absolutePath + File.separator + "blacklists" + File.separator + locale.toLanguageTag() + ".txt")
        if (file.isDirectory) file.delete() // this apparently was an issue in some versions
        if (file.parentFile?.exists() == true || file.parentFile?.mkdirs() == true) file
        else null
    }

    private val blacklist = hashSetOf<String>().apply {
        if (blacklistFile?.isFile != true) return@apply
        scope.launch {
            synchronized(this) {
                try {
                    addAll(blacklistFile.readLines())
                } catch (e: IOException) {
                    Log.e(TAG, "Exception while trying to read blacklist from ${blacklistFile.name}", e)
                }
            }
        }
    }

    fun isBlacklisted(word: String) = blacklist.contains(word)

    fun addToBlacklist(word: String) {
        if (!blacklist.add(word) || blacklistFile == null) return
        scope.launch {
            synchronized(this) {
                try {
                    if (blacklistFile.isDirectory) blacklistFile.delete()
                    blacklistFile.appendText("$word\n")
                } catch (e: IOException) {
                    Log.e(TAG, "Exception while trying to add a word to blacklist ${blacklistFile.name}" /* Myna: never the word */, e)
                }
            }
        }
    }

    fun removeFromBlacklist(word: String) {
        if (!blacklist.remove(word) || blacklistFile == null) return
        scope.launch {
            synchronized(this) {
                try {
                    val newLines = blacklistFile.readLines().filterNot { it == word }
                    blacklistFile.writeText(newLines.joinToString("\n"))
                } catch (e: IOException) {
                    Log.e(TAG, "Exception while trying to remove a word from blacklist ${blacklistFile.name}" /* Myna: never the word */, e)
                }
            }
        }
    }

    // --------------- Dictionary handling -------------------

    fun setMainDict(newMainDict: Dictionary?) {
        // Close old dictionary if exists. Main dictionary can be assigned multiple times.
        val oldDict = mainDict
        mainDict = newMainDict
        if (oldDict != null && newMainDict !== oldDict)
            oldDict.close()
    }

    fun getDict(dictType: String): Dictionary? {
        if (dictType == Dictionary.TYPE_MAIN) {
            return mainDict
        }
        return getSubDict(dictType)
    }

    fun getSubDict(dictType: String): ExpandableBinaryDictionary? {
        return subDicts[dictType]
    }

    fun hasDict(dictType: String): Boolean {
        if (dictType == Dictionary.TYPE_MAIN) {
            return mainDict != null
        }
        return subDicts.containsKey(dictType)
    }

    fun closeDict(dictType: String) {
        val dict = if (Dictionary.TYPE_MAIN == dictType) {
            mainDict
        } else {
            subDicts.remove(dictType)
        }
        dict?.close()
    }

    companion object {
        private val TAG = DictionaryGroup::class.java.simpleName
        const val MAX_CONFIDENCE = 2
    }
}
