// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a pinned picture or file goes into a box: type matching and the decision ladder, as pure functions. */
class VaultInsertTest {
    private val png = "image/png"

    @Test fun mimeMatching() {
        assertTrue(VaultInsert.matches(png, "image/png"))
        assertTrue(VaultInsert.matches(png, "IMAGE/PNG"))
        assertTrue(VaultInsert.matches(png, "image/*"))
        assertTrue(VaultInsert.matches(png, "*/*"))
        assertTrue(VaultInsert.matches("text/plain;charset=utf-8", "text/plain"))
        assertFalse(VaultInsert.matches(png, "image/gif"))
        assertFalse(VaultInsert.matches(png, "video/*"))
        assertFalse(VaultInsert.matches("application/pdf", "image/*"))
        assertFalse(VaultInsert.matches(png, "*/png"))      // not a valid pattern
        assertFalse(VaultInsert.matches(png, ""))
        assertFalse(VaultInsert.matches("garbage", "*/*"))
    }

    @Test fun boxThatTakesTheTypeGetsItAsIs() {
        assertEquals(VaultInsert.Plan.Commit(png), VaultInsert.plan(png, listOf("image/*")))
        assertEquals(VaultInsert.Plan.Commit("application/pdf"), VaultInsert.plan("application/pdf", listOf("*/*")))
        assertEquals(VaultInsert.Plan.Commit("image/webp"), VaultInsert.plan("image/webp", listOf("image/png", "image/webp")))
    }

    @Test fun pictureOfAnotherTypeIsConverted() {
        assertEquals(VaultInsert.Plan.Convert("image/png"), VaultInsert.plan("image/webp", listOf("image/png", "image/gif")))
        assertEquals(VaultInsert.Plan.Convert("image/jpeg"), VaultInsert.plan("image/heic", listOf("image/jpeg")))
        assertEquals(VaultInsert.Plan.Convert("image/png"), VaultInsert.plan("image/gif", listOf("image/png", "image/jpeg")))
    }

    @Test fun everythingElseGoesToTheClipboard() {
        assertEquals(VaultInsert.Plan.Clipboard, VaultInsert.plan(png, emptyList()))                 // a WebView text field
        assertEquals(VaultInsert.Plan.Clipboard, VaultInsert.plan("application/pdf", listOf("image/*")))
        assertEquals(VaultInsert.Plan.Clipboard, VaultInsert.plan("image/avif", listOf("image/png")))   // can't convert
        assertEquals(VaultInsert.Plan.Clipboard, VaultInsert.plan(png, listOf("video/mp4")))
    }

    @Test fun sniffing() {
        fun b(vararg x: Int) = ByteArray(x.size) { x[it].toByte() }
        fun a(s: String) = s.toByteArray(Charsets.ISO_8859_1)
        assertEquals("image/png", VaultInsert.sniff(b(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0)))
        assertEquals("image/jpeg", VaultInsert.sniff(b(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals("image/gif", VaultInsert.sniff(a("GIF89a....")))
        assertEquals("image/webp", VaultInsert.sniff(a("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ")))
        assertEquals("image/heic", VaultInsert.sniff(a("\u0000\u0000\u0000\u0018ftypheic")))
        assertEquals("application/pdf", VaultInsert.sniff(a("%PDF-1.7\n")))
        assertNull(VaultInsert.sniff(a("hello")))
        assertNull(VaultInsert.sniff(ByteArray(0)))
    }

    @Test fun storedTypePrefersTheBytes() {
        assertEquals("image/png", VaultInsert.storedType("image/png", "image/jpeg"))
        assertEquals("application/vnd.ms-excel", VaultInsert.storedType(null, "application/vnd.ms-excel"))
        assertEquals("application/octet-stream", VaultInsert.storedType(null, "*/*"))
        assertEquals("application/octet-stream", VaultInsert.storedType(null, null))
        assertEquals("application/octet-stream", VaultInsert.storedType(null, "not a type"))
    }
}
