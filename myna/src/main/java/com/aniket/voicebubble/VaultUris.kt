// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

/**
 * Which URIs the Vault reads from or writes to (the share target, the photo and file pickers, the backup save and
 * restore dialogs): only `content://` from another app's provider (REVIEW-4 minor 13). A `file://` path, or one of
 * Myna's own providers, would be opened with Myna's own rights: a hostile picker or save handler could hand back a
 * path inside Myna (its key file, its index) to be read into the vault or written over. Pure (VaultUrisTest).
 */
object VaultUris {
    /** Myna's own authorities all start with this (com.aniket.voicebubble.vault, .vaultcam, .clipprovider, ...). */
    const val OWN = "com.aniket.voicebubble"

    fun acceptable(scheme: String?, authority: String?, ownPackage: String = OWN): Boolean {
        if (!scheme.equals("content", ignoreCase = true)) return false
        val a = authority?.lowercase()?.substringAfterLast('@') ?: return false      // user info is not the provider
        if (a.isEmpty()) return false
        for (own in setOf(OWN, ownPackage.lowercase())) if (a == own || a.startsWith("$own.")) return false
        return true
    }

    fun acceptable(uri: android.net.Uri?, ownPackage: String = OWN) = uri != null && acceptable(uri.scheme, uri.authority, ownPackage)
}
