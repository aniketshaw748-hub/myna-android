/*
 * Copyright (C) 2013 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import helium314.keyboard.keyboard.Keyboard;
import helium314.keyboard.latin.common.ComposedData;
import helium314.keyboard.latin.dictionary.Dictionary;
import helium314.keyboard.latin.dictionary.DictionaryStats;
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion;
import helium314.keyboard.latin.suggestions.SuggestionResults;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Interface that facilitates interaction with different kinds of dictionaries. Provides APIs to
 * instantiate and select the correct dictionaries (based on language and settings), update entries
 * and fetch suggestions. Currently AndroidSpellCheckerService and LatinIME both use
 * DictionaryFacilitator as a client for interacting with dictionaries.
 */
public interface DictionaryFacilitator {

    String[] ALL_DICTIONARY_TYPES = new String[] {
            Dictionary.TYPE_MAIN,
            Dictionary.TYPE_CONTACTS,
            Dictionary.TYPE_APPS,
            Dictionary.TYPE_USER_HISTORY,
            Dictionary.TYPE_USER};

    String[] DYNAMIC_DICTIONARY_TYPES = new String[] {
            Dictionary.TYPE_CONTACTS,
            Dictionary.TYPE_APPS,
            Dictionary.TYPE_USER_HISTORY,
            Dictionary.TYPE_USER};

    /**
     * Returns whether this facilitator is exactly for this locale.
     *
     * @param locale the locale to test against
     */
    boolean isForLocale(final Locale locale);

    interface DictionaryInitializationListener {
        void onUpdateMainDictionaryAvailability(boolean isMainDictionaryAvailable);
    }

    /**
     * Called every time {@link LatinIME} starts on a new text field.
     * <p>
     * WARNING: The service methods that call start/finish are very spammy.
     */
    void onStartInput();

    /**
     * Called every time the {@link LatinIME} finishes with the current text field.
     * May be followed by {@link #onStartInput} again in another text field,
     * or it may be done for a while.
     * <p>
     * WARNING: The service methods that call start/finish are very spammy.
     */
    void onFinishInput();

    /** whether a dictionary is set */
    boolean isActive();

    /** the locale provided in resetDictionaries */
    @NonNull Locale getMainLocale();

    /** the most "trusted" locale, differs from getMainLocale only if multilingual typing is used */
    @NonNull Locale getCurrentLocale();

    boolean usesSameSettings(
            @NonNull final List<Locale> locales,
            final boolean contacts,
            final boolean apps,
            final boolean personalization
    );

    /** switches to newLocale, gets secondary locales from current settings, and sets secondary dictionaries */
    void resetDictionaries(
            final Context context,
            final Locale newLocale,
            final boolean useContactsDict,
            final boolean useAppsDict,
            final boolean usePersonalizedDicts,
            final boolean forceReloadMainDictionary,
            final String dictNamePrefix,
            @Nullable final DictionaryInitializationListener listener);

    /** removes the word from all editable dictionaries, and adds it to a blacklist in case it's in a read-only dictionary */
    void removeWord(String word);

    void closeDictionaries();

    /** main dictionaries are loaded asynchronously after resetDictionaries */
    boolean hasAtLeastOneInitializedMainDictionary();

    /** main dictionaries are loaded asynchronously after resetDictionaries */
    boolean hasAtLeastOneUninitializedMainDictionary();

    /** main dictionaries are loaded asynchronously after resetDictionaries */
    void waitForLoadingMainDictionaries(final long timeout, final TimeUnit unit)
            throws InterruptedException;

    /** adds the word to user history dictionary, calls adjustConfindences, and might add it to personal dictionary if the setting is enabled */
    void addToUserHistory(final String suggestion, final boolean wasAutoCapitalized,
            @NonNull final NgramContext ngramContext, final long timeStampInSeconds,
            final boolean blockPotentiallyOffensive);

    /**
     * Myna: the user backspaced an autocorrection and then kept {@code typedWord} (see InputLogic): learn it at once and
     * never autocorrect it away again. Default: nothing (spell checker, tests).
     */
    default void learnUndoneAutoCorrection(final String typedWord, final boolean wasAutoCapitalized,
            @NonNull final NgramContext ngramContext, final long timeStampInSeconds,
            final boolean addToPersonalDictionary) {}

    /** adjust confidences for multilingual typing */
    void adjustConfidences(final String word, final boolean wasAutoCapitalized);

    /** a string with all used locales and their current confidences, null if multilingual typing is not used */
    @Nullable String localesAndConfidences();

    /** completely removes the word from user history (currently not if event is a backspace event) */
    void unlearnFromUserHistory(String word, @NonNull NgramContext ngramContext, long timeStampInSeconds, UnlearnEvent event);

    @NonNull SuggestionResults getSuggestionResults(ComposedData composedData,
            NgramContext ngramContext, @NonNull Keyboard keyboard,
            SettingsValuesForSuggestion settingsValuesForSuggestion, int sessionId,
            InputStyle inputStyle);

    boolean isValidSpellingWord(final String word);

    boolean isValidSuggestionWord(final String word);

    /** Myna: whether the word is in the personal (user) dictionary or contacts of any active language. */
    default boolean isInPersonalDictionaryOrContacts(final String word) { return false; }

    /**
     * Myna: whether the word is in a dictionary (main, personal, contacts, apps; not the typing history) of any active
     * language, in any capitalization ("monday" finds "Monday"). Careful autocorrect never treats such a word as a typo.
     */
    default boolean isWordInAnyLanguageAnyCase(final String word) { return false; }

    /** Myna: one of the active languages is {@code language} (an ISO 639 code such as "en"). */
    default boolean mynaHasLanguage(final String language) { return false; }

    /**
     * Myna: the word is a common word (frequency 150 or more) of the Hinglish dictionary Myna ships, while Hinglish is
     * not an active language (with Hinglish on, {@link #isWordInAnyLanguageAnyCase} answers). False until that
     * dictionary has loaded (lazily, once).
     */
    default boolean mynaIsBundledHinglishWord(final String word) { return false; }

    /**
     * Myna: the active language that the given words (the last few committed ones) belong to: the one whose main
     * dictionary holds more of them that no other active language holds. Null when none or tied.
     */
    @Nullable default java.util.Locale mynaLanguageOfWords(final List<String> words) { return null; }

    /** Myna: the word's highest unigram frequency (0..255) in the active languages' main dictionaries, -1 if in none. */
    default int mynaMainFrequency(final String word) { return -1; }

    /**
     * Myna: the languages (of the active ones) whose main dictionary holds the word, in any case. A word can be in
     * several: the Hinglish dictionary also has "the" (Hindi "were"), so a suggestion's own source says too little.
     */
    @NonNull default java.util.Set<String> mynaMainLanguagesOf(final String word) { return java.util.Collections.emptySet(); }

    void clearUserHistoryDictionary(final Context context);

    @NonNull List<DictionaryStats> getDictionaryStats(final Context context);

    enum UnlearnEvent { BACKSPACE, REJECTION, REVERT }
}
