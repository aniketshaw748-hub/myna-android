// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The same cases as the Windows tests in myna-desktop src-tauri/src/myna/expression.rs. */
class DeliveryTest {
    /** 300 ms of a "word": a voice with harmonics up to [bright] kHz at [hz], or breath noise. */
    private fun voice(amp: Float, hushed: Boolean, bright: Float, hz: Float = 180f): FloatArray {
        var seed = 1024
        return FloatArray(4800) { i ->
            seed = seed * 1664525 + 1013904223
            if (hushed) amp * ((seed.toLong() and 0xffffffffL).toFloat() / 2147483648f - 1f)
            else {
                val t = i / 16000f
                var sum = 0f
                for (h in 1..(bright * 1000f / hz).toInt()) sum += sin(2 * PI * hz * h * t).toFloat() / h
                amp * sum
            }
        }
    }

    /** Words of 300 ms with 100 ms of silence between, heard whole and then observed, as the app does. */
    private class Take { val words = ArrayList<Pair<String, FloatArray>>() }
    private fun Take.word(w: String, audio: FloatArray) = words.add(w to audio)
    private fun Take.heard(): Delivery {
        val pcm = ArrayList<Float>()
        val times = ArrayList<Triple<String, Long, Long>>()
        for ((w, audio) in words) {
            repeat(1600) { pcm.add(0f) }
            val start = pcm.size / 16L
            audio.forEach { pcm.add(it) }
            times.add(Triple(w, start, pcm.size / 16L))
        }
        repeat(1600) { pcm.add(0f) }
        val all = pcm.toFloatArray()
        val d = Delivery()
        d.hear(all)
        for ((w, s, e) in times) d.observe(w, all, s, e)
        return d
    }
    private fun Take.write(text: String, usual: Delivery.Voice?) = heard().write(text, usual)

    @Test fun stressOnlyTheLoudWord() {
        for (level in listOf(.1f, .04f, .01f)) {
            val t = Take()
            for (w in listOf("please", "do", "not", "send", "it"))
                t.word(w, if (w == "not") voice(level * 6, false, 4.5f) else voice(level, false, 1f))
            assertEquals("Please do NOT send it.", t.write("Please do not send it.", null).first)
        }
    }

    @Test fun aWholeShoutNeedsTheUsualVoice() {
        fun take(amp: Float, bright: Float, hz: Float) = Take().apply {
            for (w in listOf("what", "is", "this", "stop", "it", "now")) word(w, voice(amp, false, bright, hz))
        }
        val text = "What is this? Stop it now."
        val (plain, usual) = take(.05f, 1f, 180f).write(text, null)
        assertEquals(text, plain)
        assertNotNull(usual)
        val (out, learned) = take(.5f, 4.5f, 230f).write(text, usual)
        assertEquals("WHAT IS THIS? STOP IT NOW!", out)
        assertNull(learned)
        assertEquals(text, take(.5f, 1f, 180f).write(text, usual).first)
        assertEquals(text, take(.5f, 4.5f, 180f).write(text, usual).first)
        assertEquals(text, take(.5f, 4.5f, 230f).write(text, null).first)
    }

    @Test fun aWholeHushedDictation() {
        val words = listOf("keep", "it", "secret", "do", "not", "tell", "anyone", "okay")
        val text = "Keep it secret. Do not tell anyone, okay?"
        val t = Take().apply { for (w in words) word(w, voice(.01f, true, 1f)) }
        assertEquals("…Keep it secret… Do not tell anyone, okay?", t.write(text, null).first)
        val soft = Take().apply { for (w in words) word(w, voice(.01f, false, 1f)) }
        assertEquals(text, soft.write(text, null).first)
    }

    @Test fun hushAndShoutText() {
        val d = Delivery()
        assertEquals("…Open CLAUDE.md at 3.5 percent…", d.hush("Open CLAUDE.md at 3.5 percent."))
        assertEquals("…1. Tea…\n2. Milk…", d.hush("1. Tea.\n2. Milk."))
        assertEquals("…wait… what…", d.hush("wait... what."))
        assertEquals("", d.hush(""))
        assertEquals("KIDS ARE TALKING BY THE DOOR!", d.shoutText("Kids are talking by the door."))
        assertEquals("IS IT v2? E.G. NOW", d.shoutText("Is it v2? e.g. now"))
    }

    @Test fun aDamagedVoiceFileIsNoVoice() {
        val d = Delivery()
        assertEquals(Delivery.Voice(-33.5f, -23.1f, 117.6f) to 30, d.parseVoice("-33.5 -23.1 117.6 30"))
        for (bad in listOf("", "-33 -23 117", "NaN -23 117 9", "-33 -23 0 9")) assertNull(bad, d.parseVoice(bad))
    }

    @Test fun noGuessWithoutAlignment() {
        val d = Delivery()
        d.observe("hi", floatArrayOf(), 200L, -10L)
        assertEquals("Hi!", d.format("Hi!"))
    }
}
