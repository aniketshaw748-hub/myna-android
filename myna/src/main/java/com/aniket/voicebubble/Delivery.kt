// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Expressive mode: write it the way it was said. The same rules and limits as Myna for Windows
 * (myna-desktop src-tauri/src/myna/expression.rs, where every limit's measurement is written down):
 * a whole shouted dictation in CAPITALS with "!", hushed speech between ellipses, one shouted word
 * among ordinary ones in capitals. It never changes a word. No recording or cue leaves the session.
 *
 * [dir] holds `myna-voice`, the speaker's usual level, brightness and pitch ("level tilt hz count"),
 * learned from ordinary dictations. Until five stand behind it only the one-word rule works.
 * One instance per dictation: [hear] each chunk, [observe] its timed words, then [format] once.
 */
class Delivery(private val dir: File? = null) {
    private companion object {
        const val FRAME = 512
        const val WORD_LOUDER_DB = 14f
        const val WORD_OVER_NEIGHBOURS_DB = 8f
        const val WORD_DULLER_DB = 6f
        const val SHOUT_LOUDER_DB = 8f
        const val SHOUT_BRIGHTER_DB = 4f
        const val SHOUT_HIGHER = 1.15f
        const val PITCH_SURE = .6f
        const val HUSH_QUIETER_DB = 13f
        const val HUSH_BRIGHTER_DB = 5.5f
        const val HUSH_PITCH = .5f
        const val HUSH_TILT_DB = -12f
        const val HUSH_RUN = 3
        const val LOUD_SAMPLES = 1920
        const val HUSH_SAMPLES = 1440
        const val VOICE_MIN = 5
        val WINDOW = FloatArray(FRAME) { (.5 - .5 * cos(2 * PI * it / (FRAME - 1))).toFloat() }
    }

    data class Voice(val level: Float, val tilt: Float, val hz: Float)
    private data class Cue(val key: String, val db: Float, val voiced: Boolean, val tilt: Float, val pitch: Float, val duration: Int)
    private class Frame(val level: Float, val tilt: Float, val hz: Float)
    private class Stretch(val tilt: Float, val pitch: Float, val level: Float)

    private val cues = ArrayList<Cue>()
    private var top: Float? = null
    private val frames = ArrayList<Frame>()
    private val stretches = ArrayList<Stretch>()

    // ---------- measurements ----------

    private fun key(s: String) = s.trim { !it.isLetterOrDigit() }.lowercase()
    private fun energy(x: FloatArray, from: Int, n: Int = FRAME): Float {
        var e = 0f
        for (i in from until from + n) e += x[i] * x[i]
        return e / n
    }
    private fun db(e: Float) = 10f * log10(max(e, 1e-12f))
    private fun median(v: List<Float>): Float = v.sorted()[v.size / 2]

    /** A voiced vowel repeats over adjacent pitch periods: 32 ms at 4 kHz. */
    private fun periodic(x: FloatArray, start: Int): Boolean {
        val s = FloatArray(128) { i -> val j = start + i * 4; (x[j] + x[j + 1] + x[j + 2] + x[j + 3]) * .25f }
        val mean = s.sum() / 128f
        for (i in s.indices) s[i] -= mean
        for (lag in 9..53) {
            var a = 0f; var b = 0f; var ab = 0f
            for (i in lag until s.size) { a += s[i] * s[i]; b += s[i - lag] * s[i - lag]; ab += s[i] * s[i - lag] }
            if (ab > 0 && ab * ab > .32f * a * b) return true
        }
        return false
    }

    /** (strength 0..1, Hz) of 64 ms: the shortest lag nearly as good as the best one is the period. */
    private fun pitch(x: FloatArray, start: Int): Pair<Float, Float> {
        val s = FloatArray(256) { i -> val j = start + i * 4; (x[j] + x[j + 1] + x[j + 2] + x[j + 3]) * .25f }
        val mean = s.sum() / 256f
        for (i in s.indices) s[i] -= mean
        val scores = (13..53).map { lag ->
            var a = 0f; var b = 0f; var ab = 0f
            for (i in lag until s.size) { a += s[i] * s[i]; b += s[i - lag] * s[i - lag]; ab += s[i] * s[i - lag] }
            (if (a * b > 0) ab / sqrt(a * b) else 0f) to 4000f / lag
        }
        val best = max(0f, scores.maxOf { it.first })
        return best to (scores.firstOrNull { it.first >= .9f * best }?.second ?: 0f)
    }

    /** Brightness: energy at 2 to 5 kHz over 0.1 to 1 kHz, dB, of a Hann-windowed 512-sample frame. */
    private fun tilt(x: FloatArray, start: Int): Float {
        val re = FloatArray(FRAME) { x[start + it] * WINDOW[it] }
        val im = FloatArray(FRAME)
        fft(re, im)
        var low = 0f; var high = 0f
        for (k in 4..31) low += re[k] * re[k] + im[k] * im[k]
        for (k in 64..159) high += re[k] * re[k] + im[k] * im[k]
        return db(high) - db(low)
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            for (i in 0 until n step len) for (k in 0 until len / 2) {
                val wr = cos(ang * k).toFloat(); val wi = sin(ang * k).toFloat()
                val a = i + k; val b = a + len / 2
                val tr = re[b] * wr - im[b] * wi; val ti = re[b] * wi + im[b] * wr
                re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti
            }
            len = len shl 1
        }
    }

    /** Takes in one chunk of the recording, whole. Call it before the chunk's words. */
    fun hear(pcm: FloatArray) {
        if (pcm.size < 2 * FRAME) return
        var at = 0
        while (at + 2 * FRAME <= pcm.size) {
            val level = db(energy(pcm, at))
            top = max(top ?: level, level)
            if (periodic(pcm, at)) {
                val (strength, hz) = pitch(pcm, at)
                frames.add(Frame(level, tilt(pcm, at), if (strength >= PITCH_SURE) hz else 0f))
            }
            at += 320
        }
        val starts = (0..pcm.size - 2 * FRAME step 160).toList()
        if (starts.size < 30) return
        val levels = starts.map { db(energy(pcm, it)) }
        val sorted = levels.sorted()
        val gate = max(sorted[sorted.size / 10] + 8f, sorted.last() - 35f)
        for (first in 0 until starts.size - 23 step 24) {
            val part = (first until first + 24).toList()
            val level = median(part.map { levels[it] })
            if (level < gate) continue
            val loud = part.sortedByDescending { levels[it] }.take(5)
            stretches.add(Stretch(median(loud.map { tilt(pcm, starts[it]) }), median(loud.map { pitch(pcm, starts[it]).first }), level))
        }
    }

    fun observe(word: String, pcm: FloatArray, start: Long, end: Long) {
        val k = key(word)
        if (k.isEmpty()) return
        fun pos(ms: Long) = (max(ms, 0L) * 16).coerceAtMost(pcm.size.toLong()).toInt()
        val from = pos(start)
        val to = max(from, pos(end))
        val loudest = (from..to - FRAME step 160).map { energy(pcm, it) to it }.sortedByDescending { it.first }
        var level = -120f; var voiced = false; var bright = 0f; var strength = 1f
        if (loudest.size >= 5) {
            level = db(loudest[max(3, loudest.size / 4)].first)
            val five = loudest.take(5)
            voiced = five.count { periodic(pcm, it.second) } >= 2
            bright = median(five.map { tilt(pcm, it.second) })
            val pitches = five.filter { it.second + 2 * FRAME <= pcm.size }.map { pitch(pcm, it.second).first }
            if (pitches.size >= 3) strength = median(pitches)
        }
        cues.add(Cue(k, level, voiced, bright, strength, to - from))
    }

    private fun voice(): Voice? {
        val t = top ?: return null
        val live = frames.filter { it.level > t - 25f }
        val pitches = live.map { it.hz }.filter { it > 0f }
        if (pitches.size < 8) return null
        return Voice(median(live.map { it.level }), median(live.map { it.tilt }), median(pitches))
    }

    private fun hushed(usual: Voice?): Boolean {
        if (stretches.size < 4) return false
        val bright = median(stretches.map { it.tilt })
        val strength = median(stretches.map { it.pitch })
        val level = median(stretches.map { it.level })
        val floor = usual?.let { it.tilt + HUSH_BRIGHTER_DB } ?: HUSH_TILT_DB
        val loud = usual != null && level >= usual.level + SHOUT_LOUDER_DB
        return strength < HUSH_PITCH && bright > floor && !loud
    }

    // ---------- the usual voice ----------

    private fun readVoice(): Pair<Voice, Int>? = dir?.let { parseVoice(runCatching { File(it, "myna-voice").readText() }.getOrNull() ?: return null) }

    fun parseVoice(text: String): Pair<Voice, Int>? {
        val parts = text.trim().split(Regex("\\s+"))
        if (parts.size < 4) return null
        val v = parts.take(3).map { it.toFloatOrNull()?.takeIf { x -> x.isFinite() } ?: return null }
        val n = parts[3].toIntOrNull() ?: return null
        return if (v[2] > 0f) Voice(v[0], v[1], v[2]) to n else null
    }

    private fun learn(heard: Voice) {
        val d = dir ?: return
        val (old, n) = readVoice() ?: (heard to 0)
        if (n > 0 && heard.level >= old.level + SHOUT_LOUDER_DB && heard.hz >= old.hz * SHOUT_HIGHER) return
        val next = if (n > 0) Voice(old.level + .1f * (heard.level - old.level), old.tilt + .1f * (heard.tilt - old.tilt),
            old.hz + .1f * (heard.hz - old.hz)) else heard
        runCatching {
            val fresh = File(d, "myna-voice.new")
            fresh.writeText("${next.level} ${next.tilt} ${next.hz} ${n + 1}")
            fresh.renameTo(File(d, "myna-voice"))
        }
    }

    // ---------- writing ----------

    /** The text restyled; the usual voice is read from and updated in [dir]. */
    fun format(text: String): String {
        val usual = readVoice()?.takeIf { it.second >= VOICE_MIN }?.first
        val (out, ordinary) = write(text, usual)
        ordinary?.let { learn(it) }
        return out
    }

    fun write(text: String, usual: Voice?): Pair<String, Voice?> {
        if (hushed(usual)) return hush(text) to null
        val heard = voice()
        val shout = usual != null && heard != null && heard.level >= usual.level + SHOUT_LOUDER_DB &&
            heard.tilt >= usual.tilt + SHOUT_BRIGHTER_DB && heard.hz >= usual.hz * SHOUT_HIGHER
        if (shout) return shoutText(text) to null
        val voiced = cues.filter { it.voiced && it.db > -60f }
        if (voiced.size < 3) return text to null
        val level = median(voiced.map { it.db })
        val tilt = median(voiced.map { it.tilt })
        data class Mark(val start: Int, val word: String, val idx: Int, val loud: Boolean, val quiet: Boolean)
        val words = ArrayList<Mark>()
        var cursor = 0
        for (m in Regex("\\S+").findAll(text)) {
            val word = m.value
            val k = key(word)
            if (k.isEmpty() || word.any { it in "@/\\=" }) continue
            val idx = (cursor until minOf(cursor + 5, cues.size)).firstOrNull { cues[it].key == k } ?: continue
            val c = cues[idx]
            fun near(n: Cue?) = n == null || n.db <= -100f || n.db >= level + WORD_LOUDER_DB || c.db >= n.db + WORD_OVER_NEIGHBOURS_DB
            val loud = c.voiced && c.duration >= LOUD_SAMPLES && k.length > 1 && c.db >= level + WORD_LOUDER_DB &&
                c.tilt >= tilt - WORD_DULLER_DB && near(cues.getOrNull(idx - 1)) && near(cues.getOrNull(idx + 1))
            val quiet = c.pitch < HUSH_PITCH && c.tilt >= tilt + HUSH_BRIGHTER_DB && c.db <= level - HUSH_QUIETER_DB && c.db > -62f && c.duration >= HUSH_SAMPLES
            words.add(Mark(m.range.first, word, idx, loud, quiet))
            cursor = idx + 1
        }
        if (words.size * 4 < cues.size * 3) return text to null
        fun nextTo(i: Int) = i > 0 && words[i - 1].idx + 1 == words[i].idx &&
            text.substring(words[i - 1].start + words[i - 1].word.length, words[i].start).isBlank()
        val out = StringBuilder(text.length + 8)
        var last = 0
        var i = 0
        while (i < words.size) {
            val w = words[i]
            if (w.quiet) {
                var end = i + 1
                while (end < words.size && words[end].quiet && nextTo(end)) end++
                if (end - i >= HUSH_RUN) {
                    val stop = words[end - 1].start + words[end - 1].word.length
                    out.append(text, last, w.start).append(hush(text.substring(w.start, stop)))
                    last = stop; i = end; continue
                }
            }
            out.append(text, last, w.start)
            if (w.loud && plain(w.word)) {
                val caps = w.word.uppercase()
                val afterShout = i > 0 && words[i - 1].loud && plain(words[i - 1].word) && nextTo(i) &&
                    words[i - 1].word.last() !in ".!?…"
                val stem = caps.removeSuffix(".")
                if (caps.endsWith('.') && afterShout && !stem.endsWith('.')) out.append(stem).append('!') else out.append(caps)
            } else out.append(w.word)
            last = w.start + w.word.length
            i++
        }
        out.append(text, last, text.length)
        return out.toString() to heard?.takeIf { voiced.size >= 6 }
    }

    private fun plain(w: String) = w.any { it in 'a'..'z' || it in 'A'..'Z' } && w.all { !it.isLetterOrDigit() || it in 'a'..'z' || it in 'A'..'Z' }

    fun shoutText(text: String): String {
        val out = StringBuilder(text.length)
        var last = 0
        for (m in Regex("\\S+").findAll(text)) {
            val word = m.value
            out.append(text, last, m.range.first)
            last = m.range.last + 1
            if (!plain(word) || word.any { it in "@/\\=" }) { out.append(word); continue }
            val caps = word.uppercase()
            val stem = caps.removeSuffix(".")
            if (caps.endsWith('.') && !stem.contains('.')) out.append(stem).append('!') else out.append(caps)
        }
        return out.append(text, last, text.length).toString()
    }

    fun hush(part: String): String {
        val words = Regex("\\S+").findAll(part).toList()
        val out = StringBuilder(part.length + 8)
        var last = 0
        var lineStart = true
        for ((n, m) in words.withIndex()) {
            val word = m.value
            val gap = part.substring(last, m.range.first)
            if (n > 0) lineStart = '\n' in gap
            out.append(gap)
            if (n == 0 && !word.startsWith('…') && !word.startsWith('.')) out.append('…')
            val stem = word.trimEnd('.', '…')
            val dotted = stem.length < word.length
            val number = lineStart && stem.all { it in '0'..'9' }
            val closed = word.last() in "…?!:;\""
            when {
                dotted && !number && stem.isNotEmpty() -> out.append(stem).append('…')
                n + 1 == words.size && !dotted && !closed -> out.append(word.trimEnd(',')).append('…')
                else -> out.append(word)
            }
            last = m.range.last + 1
        }
        return out.append(part, last, part.length).toString()
    }
}
