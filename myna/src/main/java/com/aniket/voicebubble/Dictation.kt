// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.sqrt

/**
 * One dictation: records the mic, cuts the audio at natural pauses, and transcribes each
 * piece while you are still talking. When you stop, only the last piece is left, so the
 * full text is ready about a second later.
 */
class Dictation(
    private val modelPath: String,
    private val onLevel: (Float) -> Unit,          // 0..1 mic level, for the pulsing ring
    private val onPartial: (String) -> Unit,       // text so far
    private val onDone: (String) -> Unit,          // final text ("" if nothing was said)
    private val onError: (String) -> Unit,
    private val onAudio: (FloatArray) -> Unit = {},  // the transcribed audio, joined, just before onDone (for History)
    private val words: List<String> = emptyList(), // the user's own words, for the model to favour
    private val delivery: Delivery? = null,
) {
    private companion object {
        const val TAG = "VoiceBubble"
        const val RATE = 16_000
        const val FRAME = 480                      // 30 ms
        // Pieces need enough words around them for the model to get them right (1.2 s pieces
        // were noticeably worse than Handy's whole-recording pass), so cut no sooner than 5 s.
        const val MIN_PIECE = RATE * 5             // 5 s: never cut shorter than this
        const val MAX_PIECE = RATE * 14            // 14 s: force a cut at the quietest spot
        const val PAUSE_FRAMES = 12                // 360 ms of quiet = a pause worth cutting at
        const val KEEP_LEAD = RATE                 // keep 1 s before speech starts
        const val DROP_AFTER_FRAMES = 50           // only drop audio after 1.5 s of unbroken quiet
    }

    private val main = Handler(Looper.getMainLooper())
    private val pieces = LinkedBlockingQueue<FloatArray>()
    private val endMarker = FloatArray(0)
    @Volatile private var running = false
    private var recordThread: Thread? = null
    private var workerThread: Thread? = null
    private val text = StringBuilder()

    @SuppressLint("MissingPermission")
    fun start() {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                // 10 s of headroom: the model can hog the CPU for a few seconds per piece, and a
                // small buffer overflowed then, silently dropping words.
                AudioFormat.ENCODING_PCM_FLOAT, maxOf(minBuf, RATE * 4 * 10))
        } catch (e: Exception) { onError("Microphone unavailable: ${e.message}"); return }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); onError("Microphone unavailable"); return }
        running = true
        workerThread = Thread({ workLoop() }, "vb-transcribe").apply { start() }
        recordThread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            recordLoop(rec)
        }, "vb-record").apply { start() }
    }

    /** Stop listening; the remaining audio is transcribed and [onDone] fires. */
    fun stop() { running = false }

    private fun recordLoop(rec: AudioRecord) {
        val frame = FloatArray(FRAME)
        var cur = FloatArray(RATE * 12)
        var n = 0
        var hadSpeech = false
        var quietRun = 0
        var floor = 0.003f
        var peakSeen = 0f
        rec.startRecording()
        val startedAt = System.nanoTime()
        var samplesIn = 0L
        try {
            while (running) {
                val got = rec.read(frame, 0, FRAME, AudioRecord.READ_BLOCKING)
                if (got <= 0) continue
                samplesIn += got
                var sum = 0f
                for (i in 0 until got) { val s = frame[i]; sum += s * s; if (s > peakSeen) peakSeen = s }
                val rms = sqrt(sum / got)
                // Background-noise level: learns only from quiet frames, so it can't creep up to
                // your speaking level during a long sentence and start treating soft words as silence.
                floor = when {
                    rms < floor -> rms * 0.5f + floor * 0.5f
                    rms < floor * 2f -> floor * 0.98f + rms * 0.02f
                    else -> floor * 1.0005f
                }
                val speech = rms > maxOf(floor * 2.5f, 0.004f)
                main.post { onLevel((rms * 12f).coerceIn(0f, 1f)) }

                if (n + got > cur.size) cur = cur.copyOf(cur.size * 2)
                System.arraycopy(frame, 0, cur, n, got); n += got
                if (speech) { hadSpeech = true; quietRun = 0 } else quietRun++

                if (!hadSpeech && quietRun >= DROP_AFTER_FRAMES && n > KEEP_LEAD) {
                    // a long quiet stretch with nothing said: drop it, keeping a 1 s lead-in
                    System.arraycopy(cur, n - KEEP_LEAD, cur, 0, KEEP_LEAD); n = KEEP_LEAD
                } else if (hadSpeech && n >= MIN_PIECE && quietRun >= PAUSE_FRAMES) {
                    val cut = n - (quietRun - 6).coerceAtLeast(0) * FRAME   // leave ~180 ms of tail
                    pieces.put(cur.copyOf(cut))
                    System.arraycopy(cur, cut, cur, 0, n - cut); n -= cut
                    hadSpeech = false
                } else if (n >= MAX_PIECE) {
                    val cut = quietestCut(cur, n)
                    pieces.put(cur.copyOf(cut))
                    System.arraycopy(cur, cut, cur, 0, n - cut); n -= cut
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "record failed", e)
        } finally {
            rec.stop(); rec.release()
            // Always hand over the last bit, even if it sounded quiet: the model returns nothing
            // for real silence, and soft last words ("in the chat") were getting dropped.
            if (n > RATE / 4) pieces.put(cur.copyOf(n))
            pieces.put(endMarker)
            val wallMs = (System.nanoTime() - startedAt) / 1_000_000
            Log.i(TAG, "recording ended: ${samplesIn / 16} ms of audio in $wallMs ms wall, peak $peakSeen")
        }
    }

    /** Cut point at the quietest 30 ms frame in the last 2 s of the buffer. */
    private fun quietestCut(buf: FloatArray, n: Int): Int {
        var best = n; var bestE = Float.MAX_VALUE
        var start = maxOf(MIN_PIECE, n - RATE * 2)
        start -= start % FRAME
        var i = start
        while (i + FRAME <= n) {
            var e = 0f
            for (k in i until i + FRAME) e += buf[k] * buf[k]
            if (e < bestE) { bestE = e; best = i + FRAME / 2 }
            i += FRAME
        }
        return best
    }

    private fun workLoop() {
        val loaded = Engine.ensureLoaded(modelPath)
        if (!loaded) {
            running = false
            main.post { onError("Couldn't open the speech model") }
            return
        }
        val heard = ArrayList<FloatArray>()            // every piece, kept for History's recording
        while (true) {
            val piece = pieces.take()
            if (piece === endMarker) break
            heard += piece
            val t = Engine.transcribe(piece, words, delivery)
            if (t.isNotEmpty()) {
                if (text.isNotEmpty()) text.append(' ')
                text.append(t)
                val snapshot = text.toString()
                main.post { onPartial(snapshot) }
            }
        }
        Engine.scheduleUnload()
        val final = text.toString()                    // as the speech model wrote it; Session polishes it
        val audio = FloatArray(heard.sumOf { it.size }).also { a -> var o = 0; for (p in heard) { p.copyInto(a, o); o += p.size } }
        main.post { onAudio(audio); onDone(final) }
    }
}
