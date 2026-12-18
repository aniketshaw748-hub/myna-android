// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The filler-"like" switch: on for a phone that never touched it (the owner asked for clean-up), and the polish step
 * hands it to the library before every dictation, also when the polish model's files are missing. The rules
 * themselves are tested in Rust (`myna/polish/src/lib.rs`, `tidy_doorway_tests`).
 */
class LeaveOutLikeTest {
    private fun source(name: String) =
        listOf(File("src/main/java/com/aniket/voicebubble/$name"), File("myna/src/main/java/com/aniket/voicebubble/$name"))
            .first { it.isFile }.readText()

    @Test fun onByDefault() = assertTrue(Prefs.LEAVE_OUT_LIKE_DEFAULT)

    @Test fun polishPassesTheSwitchAndTidiesWithoutTheModel() {
        val finish = source("Polish.kt").substringAfter("fun finish(")
        val setAt = finish.indexOf("nativeSetLeaveOutLike(Prefs(c).leaveOutLike)")
        assertTrue("the switch is passed in finish", setAt >= 0)
        assertTrue("before the model is asked", setAt < finish.indexOf("nativeMark(handle, text)"))
        assertTrue("without the model the rules alone run", finish.indexOf("nativeTidy(text)") in setAt..finish.indexOf("nativeMark(handle, text)"))
    }

    @Test fun theSwitchIsInSettings() =
        assertTrue(source("MainActivity.kt").contains("ui.switch(prefs.leaveOutLike) { prefs.leaveOutLike = it }"))
}
