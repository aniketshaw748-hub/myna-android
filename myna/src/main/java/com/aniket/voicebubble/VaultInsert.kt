// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

/**
 * How a pinned picture or file goes into the box the user is typing in, as Android expects of a keyboard: the box
 * lists the types it accepts (EditorInfo.contentMimeTypes) and the keyboard hands over a content URI with a read grant
 * (commitContent). Pure functions, tested in VaultInsertTest; the keyboard (MynaVault) carries the plan out.
 */
object VaultInsert {

    sealed class Plan {
        /** The box takes this type: commitContent as it is. */
        data class Commit(val mime: String) : Plan()
        /** The box takes pictures, not this kind: convert the picture to [mime] (PNG or JPEG) and commit that. */
        data class Convert(val mime: String) : Plan()
        /** The box takes nothing that fits: put it on the clipboard, say so, offer Share. */
        object Clipboard : Plan()
    }

    /** Picture types Android can decode and the vault can re-encode, in the order a conversion prefers them. */
    val CONVERT_TO = listOf("image/png", "image/jpeg")
    private val DECODABLE = setOf("image/png", "image/jpeg", "image/webp", "image/gif", "image/heic", "image/heif", "image/bmp")

    /**
     * Whether a concrete type ("image/png") fits a type a box declares ("image/png", "image/" + star, star + "/" + star), the way
     * ClipDescription.compareMimeTypes does it: case-insensitive, parameters (";charset=...") ignored.
     */
    fun matches(concrete: String, declared: String): Boolean {
        val c = base(concrete).split('/')
        val d = base(declared).split('/')
        if (c.size != 2 || d.size != 2 || c[0].isEmpty() || d[0].isEmpty()) return false
        if (d[0] == "*") return d[1] == "*"
        if (d[0] != c[0]) return false
        return d[1] == "*" || d[1] == c[1]
    }

    fun accepts(declared: Collection<String>, concrete: String) = declared.any { matches(concrete, it) }

    fun plan(itemMime: String, declared: Collection<String>): Plan {
        if (accepts(declared, itemMime)) return Plan.Commit(base(itemMime))
        if (base(itemMime) in DECODABLE) CONVERT_TO.firstOrNull { accepts(declared, it) }?.let { return Plan.Convert(it) }
        return Plan.Clipboard
    }

    private fun base(m: String) = m.substringBefore(';').trim().lowercase()

    /** The type of a file from its first bytes, for the types the vault knows; null when unknown. */
    fun sniff(head: ByteArray): String? {
        fun at(i: Int, vararg b: Int) = head.size >= i + b.size && b.indices.all { head[i + it] == b[it].toByte() }
        fun ascii(i: Int, s: String) = at(i, *s.map { it.code }.toIntArray())
        return when {
            at(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "image/png"
            at(0, 0xFF, 0xD8, 0xFF) -> "image/jpeg"
            ascii(0, "GIF87a") || ascii(0, "GIF89a") -> "image/gif"
            ascii(0, "RIFF") && ascii(8, "WEBP") -> "image/webp"
            ascii(4, "ftyp") && (ascii(8, "heic") || ascii(8, "heix") || ascii(8, "hevc") || ascii(8, "heim")) -> "image/heic"
            ascii(4, "ftyp") && (ascii(8, "mif1") || ascii(8, "msf1")) -> "image/heif"
            ascii(4, "ftyp") && ascii(8, "avif") -> "image/avif"
            ascii(0, "BM") && head.size >= 14 -> "image/bmp"
            ascii(0, "%PDF-") -> "application/pdf"
            at(0, 0x50, 0x4B, 0x03, 0x04) -> null    // a zip (docx, xlsx, ...): trust the name's type
            else -> null
        }
    }

    /** The type to store: the sniffed one wins; else what the picker said, if it is a sane "type/subtype". */
    fun storedType(sniffed: String?, reported: String?): String =
        sniffed ?: reported?.lowercase()?.takeIf { it.matches(Regex("[a-z0-9.+-]+/[a-z0-9.+-]+")) && !it.startsWith("*") }
        ?: "application/octet-stream"

    /** A file extension for [mime], for the name an app sees (never the user's own file name on disk). */
    fun extension(mime: String) = when (base(mime)) {
        "image/png" -> "png"; "image/jpeg" -> "jpg"; "image/gif" -> "gif"; "image/webp" -> "webp"
        "image/heic" -> "heic"; "image/heif" -> "heif"; "image/avif" -> "avif"; "image/bmp" -> "bmp"
        "application/pdf" -> "pdf"; "text/plain" -> "txt"
        else -> "bin"
    }
}
