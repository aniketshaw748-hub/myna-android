// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * The polish step: after the speech model, a small text model adds punctuation, capitals and
 * paragraph breaks. It never adds, drops or changes a word. Same model, code and rules as Myna
 * for desktop (the native library is built from `myna/polish`, a Rust crate).
 *
 * Its files (polish.bin, vocab.txt, polish.json) are downloaded by [Updater], like the speech
 * model. Without them, or without the native library, text comes back as the speech model wrote it.
 * Loads when a dictation starts, stays in memory while you dictate (about 130 MB), and unloads
 * after a quiet spell.
 */
object Polish {
    private const val TAG = "VoiceBubble"
    private const val IDLE_UNLOAD_MS = 120_000L

    private val hasLibrary = runCatching { System.loadLibrary("mynapolish") }
        .onFailure { Log.w(TAG, "no polish library in this build: ${it.message}") }.isSuccess

    private external fun nativeLoad(dir: String): Long
    private external fun nativeMark(handle: Long, text: String): String
    private external fun nativeFree(handle: Long)
    private external fun nativeSetLeaveOutLike(on: Boolean)
    private external fun nativeTidy(text: String): String

    private val lock = Object()
    private var handle = 0L
    private var loadedDir: String? = null
    private val main = Handler(Looper.getMainLooper())
    private val unload = Runnable { Thread({ close() }, "myna-polish-unload").start() }

    /**
     * A dictation starts: load the model in the background, so it is ready when the talking ends,
     * and keep it loaded until [rest] or [finish].
     */
    fun warm(c: Context) {
        val app = c.applicationContext
        main.removeCallbacks(unload)
        Thread({ synchronized(lock) { ensureLoaded(app) } }, "myna-polish-load").start()
    }

    /** A dictation is over (also one that was cancelled or heard nothing): start the idle countdown. */
    fun rest() {
        main.removeCallbacks(unload)
        main.postDelayed(unload, IDLE_UNLOAD_MS)
    }

    /**
     * The text to type: [text] polished and laid out (paragraphs, numbered lists). Blocking, a
     * fraction of a second for a normal dictation; call off the main thread.
     */
    fun finish(c: Context, text: String): String {
        if (text.isBlank()) { rest(); return text }
        val marked = synchronized(lock) {
            // The clean-up rules (doubled words, filler "like" when the setting is on) run inside the library.
            // runCatching: an older library without these functions must not break dictation.
            if (hasLibrary) runCatching { nativeSetLeaveOutLike(Prefs(c).leaveOutLike) }
            if (!ensureLoaded(c.applicationContext)) {
                // No polish model yet: the clean-up rules alone.
                if (!hasLibrary) return@synchronized text
                val t0 = System.currentTimeMillis()
                return@synchronized runCatching { nativeTidy(text) }.getOrDefault(text).also {
                    Log.i(TAG, "tidied ${text.count { ch -> ch == ' ' } + 1} words in ${System.currentTimeMillis() - t0} ms (no polish model)")
                }
            }
            val t0 = System.currentTimeMillis()
            nativeMark(handle, text).also {
                Log.i(TAG, "polished ${text.count { ch -> ch == ' ' } + 1} words in ${System.currentTimeMillis() - t0} ms")
            }
        }
        rest()
        return Layout.apply(marked)
    }

    /** Call with [lock] held. */
    private fun ensureLoaded(app: Context): Boolean {
        if (!hasLibrary) return false
        val dir = Updater.polishDir(app)?.path ?: return false
        if (handle != 0L && loadedDir == dir) return true
        if (handle != 0L) { nativeFree(handle); handle = 0L }
        val t0 = System.currentTimeMillis()
        handle = nativeLoad(dir)
        loadedDir = if (handle != 0L) dir else null
        Log.i(TAG, "polish model open ${handle != 0L} in ${System.currentTimeMillis() - t0} ms: $dir")
        return handle != 0L
    }

    fun close() = synchronized(lock) {
        if (handle != 0L) { nativeFree(handle); handle = 0L; loadedDir = null; Log.i(TAG, "polish model unloaded") }
    }
}
