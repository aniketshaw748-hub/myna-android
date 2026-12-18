// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * REVIEW-4 M3: text shared into Myna ("Save to Myna Vault" from Messages: a bank SMS, recovery codes) asks before
 * pasting by default, like every other share, and the gate holds for it: the keyboard can't read it without a release.
 */
@RunWith(RobolectricTestRunner::class)
class VaultShareTextTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()

    private class Keys : VaultKeys {
        var key: SecretKey? = null
        override fun fileKey(create: Boolean): SecretKey = key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
        override fun exists() = key != null
        override fun setAside(into: File) { key = null }
        override fun dropSetAside(from: File) {}
    }

    @Before fun setUp() {
        Vault.keysForTests = Keys(); Vault.resetForTests()
        File(app.noBackupFilesDir, "vault").deleteRecursively()
    }

    @After fun tearDown() { Vault.keysForTests = null; Vault.resetForTests() }

    private fun find(v: View, text: String): View? {
        if (v is TextView && v.text.toString() == text) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), text)?.let { return it }
        return null
    }

    /** Minor 17: sharing a document that is already there says so without its name (toasts are not secure windows). */
    @Test fun theDuplicateMessageNamesNothing() {
        val vault = Vault.get(app)
        val f = File(app.cacheDir, "scan.bin").apply { writeBytes(ByteArray(300) { (it * 7).toByte() }) }
        val first = vault.addDocuments(listOf(vault.describe(f, "scan.bin", "application/octet-stream")), "Passport of Rohan",
            VaultCategory.IDS, pinned = false, askPaste = true).single()
        assertTrue(first is Vault.Added.Ok)
        val again = vault.addDocuments(listOf(vault.describe(f, "scan.bin", "application/octet-stream")), "x",
            VaultCategory.OTHER, pinned = false, askPaste = true).single()
        assertTrue(again is Vault.Added.Refused)
        assertTrue("Passport" !in (again as Vault.Added.Refused).why, again.why)
    }

    @Test fun sharedTextAsksBeforePastingByDefault() {
        val share = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "Your HDFC recovery codes: 1234-5678 8765-4321")
        val activity = Robolectric.buildActivity(VaultShareActivity::class.java, share).setup().get()
        val root = activity.window.decorView
        assertNotNull(find(root, "Ask before pasting"), "the switch is not shown")
        find(root, "Save")!!.performClick()
        val vault = Vault.get(app)
        val saved = vault.items().single()
        assertEquals(VaultIndex.Kind.TEXT, saved.kind)
        assertTrue(saved.askPaste, "shared text pastes for anyone")
        assertNull(vault.readText(saved.id), "the keyboard read a gated text with no unlock")
        // QA-device-3: the name shows in the keyboard without an unlock, so it never carries the text's words
        assertTrue("1234" !in saved.label && "HDFC" !in saved.label, saved.label)
    }

    /** QA-device-3: the share sheet was card-coloured, the same as its name field and chips, which then had no edge. */
    @Test fun theNameFieldStandsOutFromTheShareSheet() {
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Flat 3B, Station Road")
        val activity = Robolectric.buildActivity(VaultShareActivity::class.java, share).setup().get()
        fun field(v: View): android.widget.EditText? = when (v) {
            is android.widget.EditText -> v
            is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { field(v.getChildAt(it)) }
            else -> null
        }
        val f = field(activity.window.decorView)!!
        val fieldColor = (f.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor
        var p = f.parent as View?
        var sheetColor: Int? = null
        while (p != null && sheetColor == null) {
            sheetColor = (p.background as? android.graphics.drawable.GradientDrawable)?.color?.defaultColor
            p = p.parent as? View
        }
        assertNotNull(sheetColor)
        assertTrue(sheetColor != fieldColor, "the field is the sheet's colour")
    }

    @Test fun aTextSavedWithoutANameIsNamedSafelyAndCutAtAWord() {
        assertEquals("Text", Vault.textLabel("", "Your OTP for HDFC is 482913", askPaste = true))
        assertEquals("Bank OTP", Vault.textLabel("  Bank OTP ", "Your OTP for HDFC is 482913", askPaste = true))
        assertEquals("Flat 3B, Station Road", Vault.textLabel("", "\n  Flat 3B, Station Road\nPune", askPaste = false))
        val long = Vault.textLabel("", "Bulk note number 30 with a fairly long body of words for the row", askPaste = false)
        assertEquals("Bulk note number 30 with a fairly long…", long)
        assertTrue(long.length <= Vault.TEXT_LABEL + 1)
        assertEquals("Text", Vault.textLabel("", "   \n ", askPaste = false))
        // one long word: cut where it must, still marked
        assertEquals("x".repeat(40) + "…", Vault.textLabel("", "x".repeat(90), askPaste = false))
    }
}
