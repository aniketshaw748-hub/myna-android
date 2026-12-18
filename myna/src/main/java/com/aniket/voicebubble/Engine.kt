// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * The on-phone speech model. Loads on first use (~0.3 s, the file is memory-mapped),
 * stays loaded while you dictate, and unloads after a quiet spell to give RAM back.
 */
object Engine {
    private const val TAG = "VoiceBubble"
    private const val IDLE_UNLOAD_MS = 120_000L

    init { System.loadLibrary("voicebubble") }

    private external fun nativeOpen(path: String, threads: Int): Long
    private external fun nativeRun(handle: Long, pcm: FloatArray, words: Array<String>, timed: Boolean): String
    private external fun nativeAlignment(handle: Long): Array<String?>
    private external fun nativeClose(handle: Long)

    private val lock = Object()
    private var handle = 0L
    private var loadedPath: String? = null
    private val main = Handler(Looper.getMainLooper())
    private val unload = Runnable { close() }

    /** Total time spent transcribing since the app started; a dictation reads it before and after ([Session]). */
    @Volatile var busyMs = 0L
        private set

    /** Load [path] if it is not the model already loaded. Returns false if it could not be opened. */
    fun ensureLoaded(path: String): Boolean = synchronized(lock) {
        main.removeCallbacks(unload)
        if (handle != 0L && loadedPath == path) return true
        if (handle != 0L) { nativeClose(handle); handle = 0L }
        val t0 = System.currentTimeMillis()
        // Leave two cores free so the recorder and the screen never stall while a piece is transcribed.
        handle = nativeOpen(path, (Runtime.getRuntime().availableProcessors() - 2).coerceAtLeast(2))
        loadedPath = if (handle != 0L) path else null
        Log.i(TAG, "model open ${handle != 0L} in ${System.currentTimeMillis() - t0} ms: $path")
        handle != 0L
    }

    /**
     * Transcribe 16 kHz mono float PCM. [words] are the user's own words: the model favours them while it
     * listens ([Words.forEngine]). Blocking; call off the main thread.
     */
    fun transcribe(pcm: FloatArray, words: List<String> = emptyList(), delivery: Delivery? = null): String = synchronized(lock) {
        if (handle == 0L) return ""
        val t0 = System.currentTimeMillis()
        val text = nativeRun(handle, pcm, words.toTypedArray(), delivery != null).trim()
        if (delivery != null && text.isNotEmpty()) {
            delivery.hear(pcm)
            for (row in nativeAlignment(handle)) {
                val fields = row?.split('\t', limit = 3) ?: continue
                if (fields.size != 3) continue
                delivery.observe(fields[2], pcm, fields[0].toLongOrNull() ?: continue, fields[1].toLongOrNull() ?: continue)
            }
        }
        val took = System.currentTimeMillis() - t0
        busyMs += took
        Log.i(TAG, "transcribed ${pcm.size / 16} ms of audio in $took ms")
        text
    }

    /** Start the idle countdown after a dictation ends. */
    fun scheduleUnload() {
        main.removeCallbacks(unload)
        main.postDelayed(unload, IDLE_UNLOAD_MS)
    }

    fun close() = synchronized(lock) {
        if (handle != 0L) { nativeClose(handle); handle = 0L; loadedPath = null; Log.i(TAG, "model unloaded") }
    }
}
