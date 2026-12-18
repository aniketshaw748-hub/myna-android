// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REVIEW-4 minor 6: "How this is kept safe" says where the documents' key is locked only as far as the code knows it:
 * before the first document there is no key at all, and the hardware holds only the key that locks the data key.
 */
class VaultSafeWordsTest {
    @Test fun theKeyIsDescribedAsItIs() {
        assertFalse(VaultBackupUi.lockedBy(null).contains("hardware"))
        assertTrue(VaultBackupUi.lockedBy(null).contains("first document"))
        assertTrue(VaultBackupUi.lockedBy("StrongBox").contains("StrongBox"))
        assertTrue(VaultBackupUi.lockedBy("Secure hardware").startsWith("Their key is locked by a key in"))
        assertFalse(VaultBackupUi.lockedBy("Software").contains("secure hardware,"))
    }
}
