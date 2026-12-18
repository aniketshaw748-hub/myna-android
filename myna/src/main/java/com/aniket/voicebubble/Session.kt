// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import java.util.concurrent.atomic.AtomicInteger

/**
 * One "tap, talk, tap" dictation, shared by the keyboard's voice panel and the floating bird:
 * records and transcribes ([Dictation]), cleans the text ([Words]), saves it to [History], queues
 * it for sharing ([Donor]) and hands the text back. Callbacks arrive on the main thread.
 */
class Session(
    context: Context,
    private val keep: Boolean = true,              // false = leave no trace (incognito): no History, no sharing
    private val onLevel: (Float) -> Unit,          // 0..1 mic level while listening
    private val onResult: (String) -> Unit,        // the text to type ("" if nothing was said or it was cancelled)
    private val onError: (String) -> Unit,         // something went wrong; onResult("") follows
) {
    /** Why a session cannot start yet. */
    enum class Problem(val message: String) {
        NO_MODEL("Myna is still downloading. Open the app to check."),
        NO_MIC("Open Myna and allow the microphone first"),
    }

    private val app = context.applicationContext
    private val delivery = if (Prefs(app).expressive) Delivery(app.filesDir) else null
    private val main = Handler(Looper.getMainLooper())
    private var dictation: Dictation? = null
    private var audio: FloatArray? = null
    @Volatile private var cancelled = false        // also read by the thread that polishes the text
    private var ended = false
    private var testAudio: FloatArray? = null      // debug builds only: a file stands in for the mic, see TestAudio
    // For the anonymous dictation count ([Analytics.dictation]): timings and an error code, never the text.
    private var startedAt = 0L
    private var stoppedAt = 0L
    private var engineAtStart = 0L
    private var errorCode: String? = null

    /** Starts listening. Check [problem] first; returns false if it could not start (then [onError] may have said why). */
    fun start(): Boolean {
        val model = Updater.modelFile(app) ?: return false.also { Analytics.dictation(app, 0, 0, 0, 0, "error", "no_model") }
        problem(app)?.let { Analytics.dictation(app, 0, 0, 0, 0, "error", it.name.lowercase()); return false }
        startedAt = System.currentTimeMillis(); engineAtStart = Engine.busyMs
        buzz(true)
        live.incrementAndGet()
        Polish.warm(app)                           // ready by the time the talking stops
        testAudio = TestAudio.take(app)
        if (testAudio != null) { onLevel(0.6f); return true }
        dictation = Dictation(model.path,
            onLevel = onLevel,
            onPartial = {},                        // no live text: the words appear when you stop
            onDone = { finish(it) },
            onError = { errorCode = errorType(it); onError(it); finish("") },
            onAudio = { audio = it },
            words = Words.forEngine(app),
            delivery = delivery,
        ).also { it.start() }
        return !ended                              // the mic can fail right inside start()
    }

    /** Stops listening; the rest is transcribed and [onResult] fires. */
    fun stop() { buzz(false); if (stoppedAt == 0L) stoppedAt = System.currentTimeMillis(); dictation?.stop(); transcribeTestAudio() }

    /** Stops and throws the recording away: nothing is typed or saved. [onResult] still fires, with "". */
    fun cancel() { cancelled = true; if (stoppedAt == 0L) stoppedAt = System.currentTimeMillis(); dictation?.stop(); if (testAudio != null) { testAudio = null; finish("") } }

    private fun finish(heard: String) {
        if (ended) return
        ended = true
        dictation = null
        val pcm = audio; audio = null
        if (cancelled || heard.isBlank()) {
            report(when { errorCode != null -> "error"; cancelled -> "cancelled"; else -> "empty" }, 0)
            Polish.rest(); live.decrementAndGet(); onResult(""); afterwards(); return
        }
        // Cleaning and polishing take a moment (the polish model reads the whole text), so off the main thread.
        Thread({
            val p0 = System.currentTimeMillis()
            val polished = Polish.finish(app, Words.clean(app, heard, Prefs(app)))
            val text = delivery?.format(polished) ?: polished
            report(if (cancelled) "cancelled" else "ok", System.currentTimeMillis() - p0)
            // Cancel can still arrive while this runs: then nothing is typed and nothing is kept.
            main.post { live.decrementAndGet(); onResult(if (cancelled) "" else text); afterwards() }
            if (keep && !cancelled) {
                Donor.queue(app, History.add(app, text, heard, pcm, Updater.modelVersion(app)))
                Vocabulary.sync(app)
            }
        }, "myna-finish").start()
    }

    /** One anonymous count for this dictation: how long, how fast, and whether it worked. No text. */
    private fun report(result: String, polishMs: Long) {
        if (startedAt == 0L) return
        val now = System.currentTimeMillis()
        val stop = if (stoppedAt > 0) stoppedAt else now
        Analytics.dictation(app, talkMs = stop - startedAt, engineMs = Engine.busyMs - engineAtStart,
            waitMs = now - stop, polishMs = polishMs, result = result, error = errorCode)
    }

    /** Dictation's error messages, as codes: the message itself never leaves the phone. */
    private fun errorType(message: String) = when {
        message.startsWith("Microphone") -> "mic_unavailable"
        message.startsWith("Couldn't open") -> "model_open_failed"
        else -> "other"
    }

    /** An app update that arrived while you talked installs now (installing restarts the app). */
    private fun afterwards() { main.postDelayed({ InstallReceiver.installQuietly(app) }, 2000) }

    private fun transcribeTestAudio() {
        val pcm = testAudio ?: return
        testAudio = null
        val model = Updater.modelFile(app) ?: return finish("")
        Thread({
            val words = Words.forEngine(app)
            val text = if (!Engine.ensureLoaded(model.path)) "" else
                (pcm.indices step 16_000 * 14).joinToString(" ") { Engine.transcribe(pcm.copyOfRange(it, minOf(it + 16_000 * 14, pcm.size)), words, delivery) }
            main.post { audio = pcm; finish(text) }
        }, "myna-test-audio").start()
    }

    private fun buzz(start: Boolean) {
        if (!Prefs(app).buzz) return
        val v = app.getSystemService(Vibrator::class.java) ?: return
        runCatching { v.vibrate(VibrationEffect.createPredefined(if (start) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK)) }
    }

    companion object {
        private val live = AtomicInteger()         // sessions that are listening or still transcribing

        /** True while any dictation is listening or being transcribed; an app update waits for this to go false. */
        val active get() = live.get() > 0

        fun problem(c: Context): Problem? = when {
            Updater.modelFile(c) == null -> Problem.NO_MODEL
            c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> Problem.NO_MIC
            else -> null
        }
    }
}
