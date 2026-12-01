// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

/**
 * Turns the speech model's layout markers into real layout. From Myna 4.1 on, the model writes
 * "//" where a new paragraph starts and "*" where a list item starts; this makes paragraphs
 * (a blank line between) and numbered lists (1. 2. 3., one per line). Saying "new paragraph"
 * works too. Text without markers comes back unchanged.
 *
 * Same rule as OwnVoice's scripts/format_markers.py and Handy's apply_layout_markers.
 */
object Layout {
    private val spokenParagraph = Regex("""[,.]?\s*\bnew paragraph\b[,.]?""", RegexOption.IGNORE_CASE)
    private val leading = Regex("""^[,; ]+""")
    private val trailing = Regex("""[; ]+$""")

    private enum class Kind { PARA, ITEM }

    fun apply(raw: String): String {
        val text = spokenParagraph.replace(raw, " // ")
        val tokens = text.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (tokens.none { it == "//" || it == "*" }) return text.trim()

        val blocks = ArrayList<Pair<Kind, String>>()
        var kind = Kind.PARA
        val words = ArrayList<String>()
        fun flush() {
            val part = trailing.replace(leading.replace(words.joinToString(" "), ""), "")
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
                line = "$number. " + part.trimEnd(',').replaceFirstChar { it.uppercaseChar() }
            } else {
                number = 0
                sep = "\n\n"
                line = part.replaceFirstChar { it.uppercaseChar() }
            }
            if (out.isNotEmpty()) out.append(sep)
            out.append(line)
            prev = k
        }
        return out.toString()
    }
}
