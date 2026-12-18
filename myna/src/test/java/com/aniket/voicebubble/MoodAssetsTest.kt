// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The mood model files bundled in the app (`assets/mood-v1/`) are the ones the model card lists: every file of
 * [Mood.FILES] is there, with its size and SHA-256 (the same check the phone does when it copies them).
 */
class MoodAssetsTest {
    private val dir = listOf(File("src/main/assets/${Mood.ASSET_DIR}"), File("myna/src/main/assets/${Mood.ASSET_DIR}"))
        .first { it.isDirectory }

    @Test fun bundledFilesMatchTheModelCard() {
        assertEquals(setOf("meme_mood_e5s_w8.npz", "tokenizer.json", "config.json", "class_phrases.json", "sensitive_guard.txt"),
            Mood.FILES.keys)
        assertEquals("nothing else is bundled", Mood.FILES.keys, dir.list()!!.toSet())
        for ((name, v) in Mood.FILES) {
            val f = File(dir, name)
            assertTrue(name, f.isFile)
            assertEquals(name, v.first, f.length())
            assertEquals(name, v.second, Mood.sha256(f))
        }
        assertTrue("about 29 MB in all", Mood.FILES.values.sumOf { it.first } in 28_000_000L..30_000_000L)
    }
}
