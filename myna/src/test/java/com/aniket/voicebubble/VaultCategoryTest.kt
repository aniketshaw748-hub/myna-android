// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultCategoryTest {
    private fun g(n: String) = VaultCategory.guess(n)

    @Test fun guessesFromFileNames() {
        assertEquals(VaultCategory.IDS, g("eAadhaar_1234.pdf"))
        assertEquals(VaultCategory.IDS, g("PAN card.jpg"))
        assertEquals(VaultCategory.IDS, g("Passport_all_pages_scan.pdf"))
        assertEquals(VaultCategory.IDS, g("Driving licence front"))
        assertEquals(VaultCategory.IDS, g("voter id"))
        assertEquals(VaultCategory.EDUCATION, g("Admit_card_sem5.pdf"))
        assertEquals(VaultCategory.EDUCATION, g("Class 12 marksheet"))
        assertEquals(VaultCategory.EDUCATION, g("Fee_receipt_Dec.pdf"))
        assertEquals(VaultCategory.MONEY, g("SBI bank statement Nov.pdf"))
        assertEquals(VaultCategory.MONEY, g("Credit card bill.pdf"))      // "car" is not in "card"
        assertEquals(VaultCategory.HEALTH, g("Blood test report.pdf"))
        assertEquals(VaultCategory.VEHICLE, g("RC book scooter"))
        assertEquals(VaultCategory.WORK, g("Offer_letter_2026.pdf"))
        assertEquals(VaultCategory.WORK, g("Resume_2026.pdf"))
        assertEquals(VaultCategory.OTHER, g("IMG_20261216_0941.jpg"))
        assertEquals(VaultCategory.OTHER, g(""))
        assertEquals(VaultCategory.OTHER, g("Sandal size"))                  // "sem"/"dl" only as whole words
    }

    @Test fun namesFromFiles() {
        assertEquals("eAadhaar 1234", VaultCategory.nameFrom("eAadhaar_1234.pdf"))
        assertEquals("Fee receipt Dec", VaultCategory.nameFrom("Fee_receipt_Dec.pdf"))
        assertNull(VaultCategory.nameFrom("1000000020.png"))
        assertNull(VaultCategory.nameFrom(null))
    }

    @Test fun aadhaarMasking() {
        assertEquals("XXXX XXXX 9012", VaultCategory.maskAadhaar("1234 5678 9012"))
        assertEquals("XXXX XXXX 9012", VaultCategory.maskAadhaar("123456789012"))
        assertNull(VaultCategory.maskAadhaar("1234 5678"))
        assertNull(VaultCategory.maskAadhaar("ABCDE1234F"))
        assertTrue(VaultCategory.isAadhaar("Number", "1234 5678 9012", "Aadhaar card"))
        assertTrue(VaultCategory.isAadhaar("Aadhaar number", "1234-5678-9012", "Mom's ID"))
        assertFalse(VaultCategory.isAadhaar("Account", "1234 5678 9012", "SBI passbook"))
    }

    /** QA-device-2 minor: photos from the picker have no useful name; the typed name picks the category. */
    @Test fun typedNameGuessesAgainUntilPickedByHand() {
        fun typed(vararg steps: String) = VaultCategory.Choice(null).apply { steps.forEach { onNameTyped(it) } }.current
        assertEquals(VaultCategory.IDS, typed("a", "aadhaar", "aadhaar card"))
        assertEquals(VaultCategory.EDUCATION, typed("sem 5 marksheet"))
        assertEquals(VaultCategory.MONEY, typed("hdfc statement"))
        assertEquals(VaultCategory.OTHER, typed("my photos"))
        // a name that says nothing falls back to the file name's guess, not to Other
        val fromFile = VaultCategory.Choice("eAadhaar_1234.pdf")
        assertEquals(VaultCategory.IDS, fromFile.current)
        assertFalse(fromFile.onNameTyped("Mom"))
        assertEquals(VaultCategory.IDS, fromFile.current)
        assertTrue(fromFile.onNameTyped("Mom's bank statement"))
        assertEquals(VaultCategory.MONEY, fromFile.current)
        // once a chip is tapped, typing never changes it
        val c = VaultCategory.Choice(null)
        c.onNameTyped("aadhaar card")
        c.onPicked(VaultCategory.WORK)
        assertFalse(c.onNameTyped("hdfc statement"))
        assertEquals(VaultCategory.WORK, c.current)
        assertTrue(c.pickedByHand)
    }

    @Test fun codesRoundTrip() {
        for (c in VaultCategory.entries) assertEquals(c, VaultCategory.of(c.code))
        assertEquals(VaultCategory.OTHER, VaultCategory.of("nonsense"))
    }
}
