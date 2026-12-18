// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Whether the app's Vault section is unlocked. It opens after the fingerprint or the phone's PIN (VaultAuth). Memory
 * only: every new process starts locked. The lock lives here, in the process, not in an Activity (REVIEW-4 M7), so it
 * always has a live timeout:
 *
 * - the screen going off locks it (a receiver on the application, [install], once per process);
 * - [IDLE_MS] without a touch locks it (a timer that runs while it is open, whatever screen is or isn't there);
 * - the last Vault screen going away locks it ([screenGone]), except across a rotation, and except while a picker or
 *   the camera is out on a round trip ([away]), which gets at most [ROUND_TRIP_MS] before it locks anyway;
 * - MainActivity also locks it when Myna leaves the screen (onStop), and "Lock now".
 *
 * Locking runs the [onLock] hooks: the decrypted pictures are dropped, the camera's cache swept (Vault), and so on.
 */
object VaultSession {
    const val IDLE_MS = 5 * 60_000L
    /** How long a picker or camera round trip may keep the section open with no Vault screen alive. */
    const val ROUND_TRIP_MS = 3 * 60_000L
    private const val CHECK_MS = 15_000L

    @Volatile var isOpen = false
        private set
    @Volatile private var lastTouch = 0L
    @Volatile private var awaySince = 0L
    private var screens = 0
    private val onLock = CopyOnWriteArrayList<() -> Unit>()
    private val onScreenOff = CopyOnWriteArrayList<() -> Unit>()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var installed = false

    /** Once per process (Vault's constructor): the screen-off receiver, on the application, not on a screen. */
    fun install(c: Context) {
        synchronized(this) { if (installed) return; installed = true }
        val app = c.applicationContext ?: c
        val r = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, i: Intent) { screenOff() }
        }
        val f = IntentFilter(Intent.ACTION_SCREEN_OFF)
        runCatching { if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else app.registerReceiver(r, f) }
    }

    /** The screen went off: locked, and the screen-off hooks run (Vault drops the file key on Android 15+). */
    fun screenOff() {
        lock()
        onScreenOff.forEach { runCatching { it() } }
    }

    fun open() {
        isOpen = true
        awaySince = 0L
        touch()
        main.removeCallbacks(tick)
        main.postDelayed(tick, CHECK_MS)
    }

    fun touch() { lastTouch = SystemClock.elapsedRealtime() }

    fun idleFor(): Long = SystemClock.elapsedRealtime() - lastTouch

    /** The idle timer and the round-trip grace, checked while the section is open. */
    private val tick = object : Runnable {
        override fun run() {
            if (!isOpen) return
            val now = SystemClock.elapsedRealtime()
            val away = awaySince
            if (now - lastTouch > IDLE_MS || (away > 0 && now - away > ROUND_TRIP_MS)) { lock(); return }
            main.postDelayed(this, CHECK_MS)
        }
    }

    /** A picker or the camera is opened for the Vault: leaving the screen for it does not lock, for a while. */
    fun away() { awaySince = SystemClock.elapsedRealtime() }

    /** Back from the round trip (or from anywhere). */
    fun back() { awaySince = 0L }

    /** A Vault screen (MainActivity) was created. */
    @Synchronized fun screenShown() { screens++ }

    /**
     * A Vault screen was destroyed. The last one going locks the section, unless it is only being re-created (a
     * rotation) or a picker / camera round trip is out (then [ROUND_TRIP_MS] at most).
     */
    fun screenGone(changingConfigurations: Boolean) {
        val left = synchronized(this) { screens = (screens - 1).coerceAtLeast(0); screens }
        if (changingConfigurations || left > 0) return
        if (awaySince == 0L) lock()
    }

    fun lock() {
        main.removeCallbacks(tick)
        awaySince = 0L
        if (!isOpen) return
        isOpen = false
        onLock.forEach { runCatching { it() } }
    }

    /** [l] runs (on the caller's thread) each time the section locks: clear caches, swap the screen for the lock. */
    fun onLock(l: () -> Unit) { onLock += l }
    fun removeOnLock(l: () -> Unit) { onLock -= l }
    fun onScreenOff(l: () -> Unit) { onScreenOff += l }

    /** Off-device tests: a new process (locked, no screens, no hooks). */
    fun resetForTests() {
        main.removeCallbacks(tick)
        isOpen = false; awaySince = 0L; lastTouch = 0L
        synchronized(this) { screens = 0; installed = false }
        onLock.clear(); onScreenOff.clear()
    }
}
