// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * REVIEW-4 M7: the Vault session always has a live timeout, with no Activity at all: it starts locked in a new process,
 * the screen going off locks it, 5 idle minutes lock it, the last Vault screen going locks it, and a picker or camera
 * round trip gets a bounded grace. Before the fix the receiver and the idle check lived in MainActivity, so with the
 * Activity destroyed during a picker round trip the session stayed open for as long as the keyboard kept the process.
 */
@RunWith(RobolectricTestRunner::class)
class VaultSessionTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun idle(d: Duration) = shadowOf(Looper.getMainLooper()).idleFor(d)

    @Before fun setUp() { VaultSession.resetForTests(); VaultSession.install(app) }
    @After fun tearDown() { VaultSession.resetForTests() }

    @Test fun aNewProcessStartsLocked() { assertFalse(VaultSession.isOpen) }

    @Test fun idleLocksWithNoScreenAtAll() {
        VaultSession.open()
        idle(Duration.ofMinutes(4))
        assertTrue(VaultSession.isOpen)
        idle(Duration.ofMinutes(2))
        assertFalse(VaultSession.isOpen, "open after 6 idle minutes")
    }

    @Test fun theScreenGoingOffLocks() {
        VaultSession.open()
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(VaultSession.isOpen)
    }

    @Test fun theLastScreenGoingLocks() {
        VaultSession.screenShown(); VaultSession.open()
        VaultSession.screenGone(changingConfigurations = true)        // a rotation: the screen comes straight back
        assertTrue(VaultSession.isOpen)
        VaultSession.screenShown()
        VaultSession.screenGone(changingConfigurations = false)
        assertFalse(VaultSession.isOpen)
    }

    @Test fun aRoundTripHasABoundedGrace() {
        VaultSession.screenShown(); VaultSession.open()
        VaultSession.away()                                             // the camera is open
        VaultSession.screenGone(changingConfigurations = false)        // Android destroyed MainActivity meanwhile
        assertTrue(VaultSession.isOpen)
        idle(Duration.ofMinutes(2)); VaultSession.touch()               // even with touches the grace runs out
        assertTrue(VaultSession.isOpen)
        idle(Duration.ofSeconds(80))
        assertFalse(VaultSession.isOpen, "still open 3 minutes into a round trip")
    }

    @Test fun lockingRunsTheHooks() {
        var ran = 0
        VaultSession.onLock { ran++ }
        VaultSession.open(); VaultSession.lock()
        assertTrue(ran == 1)
    }
}
