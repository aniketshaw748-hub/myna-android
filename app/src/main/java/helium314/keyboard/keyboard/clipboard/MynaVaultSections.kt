// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import com.aniket.voicebubble.VaultIndex
import com.aniket.voicebubble.VaultIndex.Kind

/**
 * Myna: the Vault page's list as plain data (design B2, `design/gboard-parity/vault-redesign/B2-NOTES.md`): one section
 * per kind, a small header, the items, an inline "type it visibly?" question under the password it is about, and a
 * one-line hint while there are 1-3 items. Pure Kotlin, so the order, the grid spans and the rail's highlight are
 * tested on the JVM (MynaVaultSectionsTest). Never holds a password: only the index's metadata.
 */
object MynaVaultSections {

    sealed class Entry {
        data class Header(val kind: Kind, val count: Int) : Entry()
        data class Item(val item: VaultIndex.Item, val first: Boolean, val last: Boolean) : Entry()
        data class Confirm(val id: String) : Entry()
        /** Detail [index] of a pinned document (DL number, Valid till), listed with the texts. */
        data class Detail(val item: VaultIndex.Item, val index: Int, val first: Boolean, val last: Boolean) : Entry()
        object Hint : Entry()
    }

    /** The box decides the order: passwords first in a password box; text and pictures first anywhere else. */
    fun order(passwordBox: Boolean): List<Kind> =
        if (passwordBox) listOf(Kind.SECRET, Kind.TEXT, Kind.IMAGE, Kind.FILE)
        else listOf(Kind.TEXT, Kind.IMAGE, Kind.FILE, Kind.SECRET)

    /** The kinds that have items, in [order]: what the rail shows. */
    fun kinds(items: List<VaultIndex.Item>, passwordBox: Boolean): List<Kind> =
        order(passwordBox).filter { k -> items.any { it.kind == k } || (k == Kind.TEXT && details(items).isNotEmpty()) }

    /** The details of the pinned documents, in the documents' order: (document, index). */
    fun details(items: List<VaultIndex.Item>): List<Pair<VaultIndex.Item, Int>> =
        items.filter { it.kind != Kind.SECRET && it.kind != Kind.TEXT }.flatMap { d -> d.details.indices.map { d to it } }

    /**
     * The list: per kind a header and its items (in the index's own order), the question right under the password
     * [confirmId] when it is asked, and the hint at the end for 1-3 items. Empty for an empty vault.
     */
    /** The rows a kind's section shows: its items, and for Text also the documents' details. The rail and the header
     *  both show this number (QA-device-3: the rail counted only the items, so Text read 4 beside "Text 5"). */
    fun count(items: List<VaultIndex.Item>, kind: Kind): Int =
        items.count { it.kind == kind } + if (kind == Kind.TEXT) details(items).size else 0

    fun build(items: List<VaultIndex.Item>, passwordBox: Boolean, confirmId: String? = null): List<Entry> {
        val out = mutableListOf<Entry>()
        for (k in kinds(items, passwordBox)) {
            val list = items.filter { it.kind == k }
            val extra = if (k == Kind.TEXT) details(items) else emptyList()
            out += Entry.Header(k, count(items, k))
            list.forEachIndexed { i, it ->
                out += Entry.Item(it, first = i == 0, last = i == list.lastIndex && extra.isEmpty() && !(k == Kind.SECRET && it.id == confirmId))
                if (k == Kind.SECRET && it.id == confirmId) out += Entry.Confirm(it.id)
            }
            extra.forEachIndexed { i, (d, n) -> out += Entry.Detail(d, n, first = i == 0 && list.isEmpty(), last = i == extra.lastIndex) }
        }
        if (items.size in 1..3) out += Entry.Hint
        return out
    }

    /** Grid columns for the pictures: one per 80dp of list width, 3 to 5 (4 on a 411dp phone, 3 at 360dp). */
    fun columns(listWidthDp: Float): Int = (listWidthDp / 80f).toInt().coerceIn(3, 5)

    /** A picture takes one column; everything else the whole row. */
    fun spanSize(entry: Entry?, spanCount: Int): Int =
        if (entry is Entry.Item && entry.item.kind == Kind.IMAGE) 1 else spanCount

    /** Where each kind's header is. */
    fun starts(entries: List<Entry>): Map<Kind, Int> =
        entries.withIndex().filter { it.value is Entry.Header }.associate { (it.value as Entry.Header).kind to it.index }

    /**
     * The kind the rail highlights: the section the top of the list is in; at the very end of the list, the last
     * section once its header is in view (a short last section never reaches the top). Null for an empty list.
     */
    fun inView(entries: List<Entry>, firstVisible: Int, lastVisible: Int, atEnd: Boolean): Kind? {
        val headers = entries.withIndex().filter { it.value is Entry.Header }
        if (headers.isEmpty()) return null
        val last = headers.last()
        if (atEnd && lastVisible >= last.index) return (last.value as Entry.Header).kind
        val at = headers.lastOrNull { it.index <= firstVisible.coerceAtLeast(0) } ?: headers.first()
        return (at.value as Entry.Header).kind
    }

    /** The header of the section that holds [position] (for the sticky header). */
    fun headerFor(entries: List<Entry>, position: Int): Entry.Header? =
        (position.coerceAtMost(entries.lastIndex) downTo 0).firstNotNullOfOrNull { entries[it] as? Entry.Header }

    /**
     * Where the panel's bottom row (ABC, space, delete) sits while the pages are at [position] (0 = first page, 1.5 =
     * halfway to the third), as a fraction of the width: 0 in place, -1 gone left, +1 gone right. It belongs to every
     * page but the Vault page ([vaultIndex]): it leaves to the left with the page before it and comes back from the
     * right with the page after it.
     */
    fun bottomRowShift(position: Float, vaultIndex: Int): Float {
        if (vaultIndex < 0) return 0f
        val d = position - vaultIndex
        return when {
            d <= -1f || d >= 1f -> 0f
            d <= 0f -> -(1f + d)
            else -> 1f - d
        }
    }

    /** The heading word of a kind. */
    fun title(kind: Kind) = when (kind) {
        Kind.SECRET -> "Passwords"; Kind.IMAGE -> "Pictures"; Kind.FILE -> "Files"; Kind.TEXT -> "Text"
    }

    /** A file's size for its row: "88 KB", "1.8 MB". */
    fun size(bytes: Long): String = when {
        bytes <= 0 -> ""
        bytes < 1024 * 1024 -> "${(bytes + 1023) / 1024} KB"
        else -> {
            val tenths = (bytes * 10 + 512 * 1024) / (1024 * 1024)
            if (tenths % 10 == 0L || tenths >= 100) "${(tenths + 5) / 10} MB" else "${tenths / 10}.${tenths % 10} MB"
        }
    }

    /** The words of a pinned text on one line, for its row (the row ellipsizes; this only bounds the work). */
    fun preview(text: String): String = text.replace(Regex("\\s+"), " ").trim().take(160)
}
