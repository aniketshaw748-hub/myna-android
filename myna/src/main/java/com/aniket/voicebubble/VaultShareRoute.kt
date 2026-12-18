// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

/**
 * Where something shared to Myna goes. The Vault's share target ("Save to Myna Vault", VaultShareActivity) never
 * takes a keyboard's word export or a chat export: a zip or an XML word list belongs to the words import
 * (MainActivity), whichever Myna entry the user picked. Pure (VaultShareRouteTest).
 */
object VaultShareRoute {
    enum class To { VAULT, WORDS_IMPORT, NOTHING }

    /** The types the Vault's share target offers itself for (also in the manifest). */
    val VAULT_TYPES = listOf("image/*", "application/pdf", "text/plain", "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.ms-excel", "application/vnd.ms-powerpoint", "application/vnd.oasis.opendocument.text",
        "application/rtf", "text/csv")

    /** One shared stream: its reported type and file name. */
    fun route(mime: String?, name: String?): To {
        val m = mime?.lowercase()?.substringBefore(';')?.trim()
        val n = name?.lowercase() ?: ""
        if (m in WORDS_TYPES || n.endsWith(".zip") || n.endsWith(".xml")) return To.WORDS_IMPORT
        if (m == null && n.isEmpty()) return To.NOTHING
        return To.VAULT
    }

    /** All of a share: any word export in it sends the whole share to the import (it is never half saved). */
    fun routeAll(parts: List<Pair<String?, String?>>, hasText: Boolean): To {
        if (parts.isEmpty()) return if (hasText) To.VAULT else To.NOTHING
        val each = parts.map { route(it.first, it.second) }
        return when {
            To.WORDS_IMPORT in each -> To.WORDS_IMPORT
            each.all { it == To.NOTHING } -> To.NOTHING
            else -> To.VAULT
        }
    }

    private val WORDS_TYPES = setOf("application/zip", "application/x-zip-compressed", "text/xml", "application/xml")
}
