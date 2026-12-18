package helium314.keyboard

import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.keyboard_parser.LocaleKeyboardInfos
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.common.Constants.Subtype.ExtraValue
import helium314.keyboard.latin.common.LocaleUtils.constructLocale
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsSubtype
import helium314.keyboard.latin.settings.SettingsSubtype.Companion.toSettingsSubtype
import helium314.keyboard.latin.utils.LayoutType
import helium314.keyboard.latin.utils.POPUP_KEYS_LAYOUT
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.SubtypeUtilsAdditional
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowInputMethodManager2::class
])
class SubtypeTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val params = KeyboardParams()

    init {
        ShadowLog.setupLogging()
        ShadowLog.stream = System.out
        params.mId = KeyboardLayoutSet.getFakeKeyboardId(KeyboardElement.ALPHABET)
        params.mPopupKeyOrder.add(POPUP_KEYS_LAYOUT)
        LocaleKeyboardInfos.addLocaleKeyTextsToParams(latinIME, params, LocaleKeyboardInfos.POPUP_KEYS_NORMAL)
    }

    @Test fun emptyAdditionalSubtypesResultsInEmptyList() {
        // avoid issues where empty string results in additional subtype for undefined locale
        val prefs = latinIME.prefs()
        prefs.edit().putString(Settings.PREF_ADDITIONAL_SUBTYPES, "").apply()
        assertTrue(SubtypeSettings.getAdditionalSubtypes().isEmpty())
        val from = SubtypeSettings.getResourceSubtypesForLocale("es".constructLocale()).first()

        // no change, and "changed" subtype actually is resource subtype -> still expect empty list
        SubtypeUtilsAdditional.changeAdditionalSubtype(from.toSettingsSubtype(), from.toSettingsSubtype(), latinIME)
        assertEquals(emptyList(), SubtypeSettings.getAdditionalSubtypes().map { it.toSettingsSubtype() })
    }

    @Test fun subtypeStaysEnabledOnEdits() {
        val prefs = latinIME.prefs()
        prefs.edit().putString(Settings.PREF_ADDITIONAL_SUBTYPES, "").apply() // clear it for convenience

        // edit enabled resource subtype
        val from = SubtypeSettings.getResourceSubtypesForLocale("es".constructLocale()).first()
        SubtypeSettings.addEnabledSubtype(prefs, from)
        val to = from.toSettingsSubtype().withLayout(LayoutType.SYMBOLS, "symbols_arabic")
        SubtypeUtilsAdditional.changeAdditionalSubtype(from.toSettingsSubtype(), to, latinIME)
        // Myna: turning on a language while still on the phone's default languages keeps those enabled too
        val enabled = SubtypeSettings.getEnabledSubtypes(false).map { it.toSettingsSubtype() }
        assertTrue(to in enabled && from.toSettingsSubtype() !in enabled)

        // change the new subtype to effectively be the same as original resource subtype
        val toNew = to.withoutLayout(LayoutType.SYMBOLS)
        assertEquals(from.toSettingsSubtype(), toNew)
        SubtypeUtilsAdditional.changeAdditionalSubtype(to, toNew, latinIME)
        assertEquals(emptyList(), SubtypeSettings.getAdditionalSubtypes().map { it.toSettingsSubtype() })
        assertTrue(from.toSettingsSubtype() in SubtypeSettings.getEnabledSubtypes(false).map { it.toSettingsSubtype() })
    }

    // Myna: on a fresh install (the phone's default languages, nothing written down) turning on another language in the
    // language list (e.g. Hinglish) kept only that one; English was gone
    @Test fun turningOnALanguageKeepsTheImplicitOnes() {
        val prefs = latinIME.prefs()
        prefs.edit().remove(Settings.PREF_ENABLED_SUBTYPES).remove(Settings.PREF_SELECTED_SUBTYPE).apply()
        SubtypeSettings.reloadEnabledSubtypes(latinIME)
        val implicit = SubtypeSettings.getEnabledSubtypes(true).map { it.toSettingsSubtype() }
            .filter { it != SettingsSubtype.fallbackSubtype }
        val added = SubtypeSettings.getResourceSubtypesForLocale("es".constructLocale()).first()
        SubtypeSettings.addEnabledSubtype(prefs, added)
        val enabled = SubtypeSettings.getEnabledSubtypes(false).map { it.toSettingsSubtype() }
        assertTrue(implicit.isNotEmpty() && implicit.all { it in enabled } && added.toSettingsSubtype() in enabled)
    }

    // Myna: turning on Hinglish in the keyboard's own layout settings while the keyboard still ran on the phone's default
    // languages made a subtype that was neither enabled nor selected, so Hinglish never loaded
    @Test fun changingAnImplicitlyEnabledSubtypeKeepsItEnabledAndSelected() {
        val prefs = latinIME.prefs()
        prefs.edit().remove(Settings.PREF_ENABLED_SUBTYPES).remove(Settings.PREF_SELECTED_SUBTYPE)
            .putString(Settings.PREF_ADDITIONAL_SUBTYPES, "").apply()
        SubtypeSettings.reloadEnabledSubtypes(latinIME)
        assertTrue(SubtypeSettings.getEnabledSubtypes(false).isEmpty()) // nothing written down: the phone's defaults
        val from = SubtypeSettings.getEnabledSubtypes(true)
            .first { it.toSettingsSubtype() != SettingsSubtype.fallbackSubtype }.toSettingsSubtype()
        val to = from.with(ExtraValue.SECONDARY_LOCALES, "hi-Latn")
        SubtypeUtilsAdditional.changeAdditionalSubtype(from, to, latinIME)
        assertTrue(SubtypeSettings.getEnabledSubtypes(false).any { it.toSettingsSubtype() == to })
        assertTrue(SubtypeSettings.getEnabledSubtypes(false).none { it.toSettingsSubtype() == from })
        assertEquals(to, SubtypeSettings.getSelectedSubtype(prefs).toSettingsSubtype())
    }
}
