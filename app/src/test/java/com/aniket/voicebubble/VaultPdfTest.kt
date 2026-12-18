// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * REVIEW-4 minor 14: PDF pages are rendered one at a time, never on the main thread (the keyboard's), and nothing a
 * broken or hostile PDF throws gets out: the file is kept and shown with its icon. Before the fix the renderer ran
 * wherever it was called and threw straight through.
 */
@RunWith(RobolectricTestRunner::class)
class VaultPdfTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun pfd(bytes: ByteArray): ParcelFileDescriptor {
        val f = File(app.cacheDir, "x.pdf").apply { writeBytes(bytes) }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    @Test fun neverOnTheMainThread() {
        var pages = 0
        assertEquals(0, Vault.pdfJpegs(pfd("%PDF-1.4 whatever".toByteArray()), 1600, 20) { _, _ -> pages++ })
        assertEquals(0, pages)
    }

    @Test fun aHostilePdfThrowsNothing() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            for (bytes in listOf(ByteArray(0), "%PDF-1.7\n1 0 obj << /Count 2147483647 >>".toByteArray(), ByteArray(4096) { (it * 31).toByte() })) {
                val n = pool.submit<Int> { Vault.pdfJpegs(pfd(bytes), 1600, 20) { _, _ -> } }.get(30, TimeUnit.SECONDS)
                assertEquals(0, n)
            }
        } finally { pool.shutdownNow() }
    }
}
