// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.security.SecureRandom

/**
 * "Take a photo": the system camera writes its picture through this URI into one file in the app's private cache
 * (`cacheDir/vault-in/<token>.jpg`), which the Vault seals and deletes right after. Its own small provider (androidx
 * FileProvider would be a new dependency for this module; VaultProvider stays read-only and vault-only). Not
 * exported; only a URI armed by [arm] (one random token, granted to the camera for that one shot) is served.
 */
class VaultCameraProvider : ContentProvider() {
    override fun onCreate() = true

    private fun fileOf(uri: Uri): File? {
        val seg = uri.pathSegments
        if (seg.size != 2 || seg[0] != "c") return null
        return synchronized(armed) { armed[seg[1]] }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val f = fileOf(uri) ?: throw FileNotFoundException()
        val m = if (mode == "r") ParcelFileDescriptor.MODE_READ_ONLY
            else ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or
                (if (mode.contains('t') || mode == "w") ParcelFileDescriptor.MODE_TRUNCATE else 0)
        f.parentFile?.mkdirs()
        return ParcelFileDescriptor.open(f, m)
    }

    override fun getType(uri: Uri) = if (fileOf(uri) != null) "image/jpeg" else null

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = fileOf(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols, 1).apply { addRow(cols.map { c -> when (c) { OpenableColumns.DISPLAY_NAME -> "photo.jpg"; OpenableColumns.SIZE -> f.length(); else -> null } }) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "com.aniket.voicebubble.vaultcam"
        private val armed = HashMap<String, File>()
        private val random = SecureRandom()

        /** A fresh file and the URI the camera writes it through. */
        fun arm(c: Context): Pair<Uri, File> {
            val token = java.lang.Long.toHexString(random.nextLong() or Long.MIN_VALUE)
            val f = File(folder(c).apply { mkdirs() }, "$token.jpg")
            synchronized(armed) { armed[token] = f }
            return Uri.parse("content://$AUTHORITY/c/$token") to f
        }

        /**
         * Done with [f]: it is no longer served, and it is deleted. A plain delete, on purpose: overwriting first would
         * not reliably erase flash (the controller writes elsewhere), and the cache sits in credential-encrypted
         * storage. What matters is that the file is certainly gone, which every path makes sure of (REVIEW-4 M2):
         * Save, Cancel, Back, the Vault locking ([sweep] from Vault's lock hook), a re-created screen (VaultTab keeps the
         * path in its saved state), and a new process ([sweep] on the vault's thread at start).
         */
        fun disarm(f: File) {
            synchronized(armed) { armed.values.remove(f) }
            if (!f.delete() && f.exists()) f.deleteOnExit()
        }

        fun folder(c: Context) = File(c.cacheDir, "vault-in")

        /** Every capture in the cache, armed or not: at process start and whenever the Vault locks. */
        fun sweep(c: Context) {
            synchronized(armed) { armed.clear() }
            folder(c).listFiles()?.forEach { it.delete() }
        }

        /** [f] is a capture file of ours (a path read back from saved state). */
        fun isCapture(c: Context, f: File) = f.parentFile?.canonicalPath == folder(c).canonicalPath && f.name.matches(Regex("[0-9a-f]{1,16}\\.jpg"))
    }
}
