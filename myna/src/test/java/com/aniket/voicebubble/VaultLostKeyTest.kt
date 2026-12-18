// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Passwords whose key is gone (the screen lock was removed): once the user deletes the last of them, the dead key and
 * its "lost" marker must go, or every new password is "can't be read" at once (QA-device-4, on the emulator).
 */
class VaultLostKeyTest {
    @Test fun theLostKeyGoesWithTheLastPassword() {
        assertTrue(Vault.lostKeyGoes(passwordsLeft = false, lostMarked = true))
    }

    @Test fun itStaysWhileUnreadablePasswordsAreLeft() {
        assertFalse(Vault.lostKeyGoes(passwordsLeft = true, lostMarked = true))
    }

    @Test fun aGoodKeyIsNeverDroppedWhenTheLastPasswordIsDeleted() {
        assertFalse(Vault.lostKeyGoes(passwordsLeft = false, lostMarked = false))
    }
}
