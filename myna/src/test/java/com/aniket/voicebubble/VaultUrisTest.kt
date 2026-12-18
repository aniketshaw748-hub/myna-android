// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** REVIEW-4 minor 13: the share target, pickers and save dialogs take only another app's content:// URIs. */
class VaultUrisTest {
    @Test fun onlyAnotherAppsContentUris() {
        assertTrue(VaultUris.acceptable("content", "com.android.providers.media.documents"))
        assertTrue(VaultUris.acceptable("content", "com.google.android.apps.docs.storage"))
        assertTrue(VaultUris.acceptable("content", "10@media"))                        // another user's media, multi-user form
        assertFalse(VaultUris.acceptable("file", null))                                // file:///data/data/.../dek.bin
        assertFalse(VaultUris.acceptable("file", ""))
        assertFalse(VaultUris.acceptable("android.resource", "com.other"))
        assertFalse(VaultUris.acceptable(null as String?, "com.other"))
        assertFalse(VaultUris.acceptable("content", null))
        assertFalse(VaultUris.acceptable("content", ""))
        for (own in listOf("com.aniket.voicebubble.vault", "com.aniket.voicebubble.vaultcam", "com.aniket.voicebubble.clipprovider",
                "COM.ANIKET.VOICEBUBBLE.VAULT", "0@com.aniket.voicebubble.vault", "com.aniket.voicebubble"))
            assertFalse(own, VaultUris.acceptable("content", own))
        assertTrue(VaultUris.acceptable("content", "com.aniket.voicebubblex"))         // a prefix, not ours
        assertFalse(VaultUris.acceptable("content", "com.aniket.voicebubble.debug.x", "com.aniket.voicebubble.debug"))
    }
}
