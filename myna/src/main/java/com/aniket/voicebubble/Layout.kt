// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

/**
 * Turns layout markers into real layout: "//" starts a paragraph (a blank line between) and "*"
 * starts a list item (numbered 1. 2. 3., one per line). Nothing else changes. Text without
 * markers comes back unchanged.
 *
 * The markers come from the polish model, which today runs only in Handy on the laptop
 * (OwnVoice/handy-fork/src-tauri/src/polish). The phone's speech model writes none, so this is a
 * no-op here until the polish model is brought to the phone.
 *
 * Same rule as OwnVoice's scripts/format_markers.py and Handy's apply_layout_markers.
 */
object Layout {
    private val spaces = Regex("""\s+""")

    private enum class Kind { PARA, ITEM }

    fun apply(raw: String): String {
        val tokens = raw.split(spaces).filter { it.isNotEmpty() }
        if (tokens.none { it == "//" || it == "*" }) return raw.trim()

        val blocks = ArrayList<Pair<Kind, String>>()
        var kind = Kind.PARA
        val words = ArrayList<String>()
        fun flush() {
            val part = words.joinToString(" ").trimStart(',', ';', ' ').trimEnd(';', ' ')
            if (part.isNotEmpty()) blocks.add(kind to part)
            words.clear()
        }
        for (t in tokens) {
            if (t == "//" || t == "*") {
                flush()
                kind = if (t == "*") Kind.ITEM else Kind.PARA
            } else {
                words.add(t)
            }
        }
        flush()

        val out = StringBuilder()
        var number = 0
        var prev: Kind? = null
        for ((k, part) in blocks) {
            val sep: String
            val line: String
            if (k == Kind.ITEM) {
                number = if (prev == Kind.ITEM) number + 1 else 1
                sep = "\n"
                line = "$number. " + part.trimEnd(',')
            } else {
                number = 0
                sep = "\n\n"
                line = part
            }
            if (out.isNotEmpty()) out.append(sep)
            out.append(line)
            prev = k
        }
        return out.toString()
    }
}
