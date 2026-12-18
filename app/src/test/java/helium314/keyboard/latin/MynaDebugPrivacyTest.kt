package helium314.keyboard.latin

import helium314.keyboard.latin.define.DebugFlags
import helium314.keyboard.latin.settings.Defaults
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Typed words reach the log only with Debug mode switched on by hand, and never in a private box. */
class MynaDebugPrivacyTest {
    @After fun reset() { DebugFlags.DEBUG_SETTING = false; DebugFlags.DEBUG_ENABLED = false }

    @Test fun debugModeIsOffByDefaultInEveryBuild() {
        assertFalse(Defaults.PREF_DEBUG_MODE)
    }

    @Test fun noLoggingWithoutTheSetting() {
        DebugFlags.DEBUG_SETTING = false
        DebugFlags.onInputField(false)
        assertFalse(DebugFlags.DEBUG_ENABLED)
        DebugFlags.onInputField(true)
        assertFalse(DebugFlags.DEBUG_ENABLED)
    }

    @Test fun neverInPrivateBoxesEvenWithTheSetting() {
        DebugFlags.DEBUG_SETTING = true
        DebugFlags.onInputField(true)
        assertFalse(DebugFlags.DEBUG_ENABLED)
        DebugFlags.onInputField(false)
        assertTrue(DebugFlags.DEBUG_ENABLED)
        DebugFlags.onInputField(true) // back in a password box: off again
        assertFalse(DebugFlags.DEBUG_ENABLED)
    }
}
