// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import com.aniket.voicebubble.VaultShareRoute.To
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** A keyboard's word export or a chat zip always goes to the words import, never into the Vault. */
class VaultShareRouteTest {
    @Test fun wordExportsGoToTheImport() {
        assertEquals(To.WORDS_IMPORT, VaultShareRoute.route("application/zip", "dictionary.zip"))
        assertEquals(To.WORDS_IMPORT, VaultShareRoute.route("application/x-zip-compressed", null))
        assertEquals(To.WORDS_IMPORT, VaultShareRoute.route("text/xml", "PersonalDictionary.xml"))
        assertEquals(To.WORDS_IMPORT, VaultShareRoute.route("application/octet-stream", "Gboard export.zip"))
        assertEquals(To.WORDS_IMPORT, VaultShareRoute.route(null, "words.XML"))
    }

    @Test fun documentsGoToTheVault() {
        assertEquals(To.VAULT, VaultShareRoute.route("application/pdf", "eAadhaar_1234.pdf"))
        assertEquals(To.VAULT, VaultShareRoute.route("image/jpeg", "IMG_1.jpg"))
        assertEquals(To.VAULT, VaultShareRoute.route("text/plain", "note.txt"))
        assertEquals(To.NOTHING, VaultShareRoute.route(null, null))
    }

    @Test fun aShareWithAnyWordExportGoesWholeToTheImport() {
        assertEquals(To.WORDS_IMPORT, VaultShareRoute.routeAll(listOf("image/png" to "a.png", "application/zip" to "b.zip"), false))
        assertEquals(To.VAULT, VaultShareRoute.routeAll(listOf("image/png" to "a.png", "application/pdf" to "b.pdf"), false))
        assertEquals(To.VAULT, VaultShareRoute.routeAll(emptyList(), hasText = true))
        assertEquals(To.NOTHING, VaultShareRoute.routeAll(emptyList(), hasText = false))
    }

    @Test fun theVaultNeverOffersItselfForZipOrXml() {
        for (t in VaultShareRoute.VAULT_TYPES) assertFalse(t, t.contains("zip") || t == "text/xml" || t == "application/xml" ||
            t == "application/octet-stream" || t == "*/*")
    }
}
