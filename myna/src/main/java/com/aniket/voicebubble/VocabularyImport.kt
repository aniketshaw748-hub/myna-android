// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.net.Uri
import android.provider.UserDictionary
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Brings your words over from another keyboard. [read] takes whatever file the user picked (a Gboard
 * PersonalDictionary.zip, a SwiftKey data export, an AnySoftKeyboard UserWords.xml, a FlorisBoard or AOSP word list,
 * a FUTO backup, or any .txt / .csv / .json list), works out the format from the content, not the file name, and
 * teaches the keyboard what it finds. [fromPhoneDictionary] takes the words already in the phone's own personal
 * dictionary. Both block: call them off the main thread.
 *
 * A picked file is untrusted input: it is read at most [MAX_FILE_BYTES], zips are unpacked with limits on entries and
 * size, binary files are rejected, and nothing here throws.
 */
object VocabularyImport {
    /**
     * [source] names the format(s) found (e.g. "Gboard"), [words] and [shortcuts] (typed shortcut to word) are what
     * the file held, [added] is how many of them were new to the keyboard. [error] is a sentence to show the user
     * when something went wrong (words may still be listed, e.g. when the keyboard is not enabled yet).
     */
    data class Result(
        val source: String,
        val words: List<String>,
        val shortcuts: Map<String, String>,
        val added: Int,
        val error: String? = null,
    )

    /** How to get your words out of each keyboard, for the import screen. Keyboards that can't export say so. */
    val HELP: List<Pair<String, String>> = listOf(
        "Gboard" to "In Gboard: Settings > Dictionary > Personal dictionary > the three dots > Export. Pick the " +
            "PersonalDictionary.zip it saves. Only words and shortcuts you added there come over: Gboard does not " +
            "export the words it learned on its own.",
        "Microsoft SwiftKey" to "SwiftKey can't export on the phone. On a computer, sign in at data.swiftkey.com " +
            "with the Microsoft account SwiftKey backs up to, choose View data > Export all, and pick the zip it " +
            "downloads. This only works if SwiftKey's Backup & Sync was on.",
        "Samsung Keyboard" to "Samsung Keyboard has no way to export the words it learned. Try \"From this phone's " +
            "dictionary\" in case some were saved there, and add your names in Words.",
        "AnySoftKeyboard" to "In AnySoftKeyboard, open the user dictionary editor (Settings > Language > Edit " +
            "words), choose Backup from its menu, and pick the UserWords.xml file it saves.",
        "FlorisBoard" to "In FlorisBoard: Settings > Typing > Dictionary, open the user dictionary, choose Export " +
            "from its menu, and pick the file it saves.",
        "HeliBoard, OpenBoard, FUTO, Simple Keyboard" to "These keep the words you add in this phone's own " +
            "dictionary: tap \"From this phone's dictionary\". A FUTO Keyboard backup file (Export settings) also " +
            "works. A HeliBoard backup can't be read: its learned words are stored in a form only HeliBoard reads.",
        "Fleksy" to "Fleksy has no way to export its words.",
        "Typewise" to "Typewise has no way to export its words.",
        "Any word list" to "A .txt file with one word per line, a .csv, or a .json list of words.",
    )

    const val MAX_FILE_BYTES = 8 * 1024 * 1024          // a picked file, read at most this much
    private const val MAX_ENTRY_BYTES = 4 * 1024 * 1024 // one file inside a zip
    private const val MAX_UNZIPPED_BYTES = 24 * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 300
    private const val MAX_WORDS = 20_000
    private const val MAX_SHORTCUTS = 5_000
    private const val MAX_WORD_LENGTH = 48         // the keyboard's own limit
    private const val TAG = "Myna"

    // ---- entry points ----------------------------------------------------------------------------------------------

    /** Reads the file at [uri], finds the words in it and teaches them to the keyboard. */
    fun read(context: Context, uri: Uri): Result {
        val bytes = try {
            val input = context.contentResolver.openInputStream(uri)
                ?: return failed("This file could not be opened.")
            input.use { readAtMost(it, MAX_FILE_BYTES) }
                ?: return failed("This file is too big to be a word list (over ${MAX_FILE_BYTES / (1024 * 1024)} MB).")
        } catch (t: Throwable) {
            Log.w(TAG, "import: could not read the picked file", t)
            return failed("This file could not be opened.")
        }
        val found = Found()
        try {
            if (isZip(bytes)) readZip(bytes, found, 0)
            else {
                val text = decode(bytes) ?: return failed("This isn't a word list Myna can read (it looks like a binary file).")
                parse(text, found, inArchive = false)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "import: could not parse the picked file", t)
        }
        if (found.isEmpty()) return failed(
            if (isZip(bytes)) "No words found in this zip. A HeliBoard or OpenBoard backup keeps its words in a form " +
                "Myna can't read; their words are in this phone's dictionary instead."
            else "No words found in this file."
        )
        return teach(context, found)
    }

    /**
     * Takes the words in the phone's own personal dictionary (where AOSP-style keyboards such as HeliBoard,
     * OpenBoard, FUTO and the old Android keyboard save the words you add) and makes sure the keyboard uses them in
     * every language. The keyboard already reads that dictionary, so [Result.added] is often 0: the useful part is
     * the list, and words saved for one specific language becoming available to all.
     */
    fun fromPhoneDictionary(context: Context): Result {
        if (!Vocabulary.isKeyboardEnabled(context))
            return failed("Turn on Myna keyboard first: Android only shows the phone's dictionary to an enabled keyboard.")
        val found = Found("this phone's dictionary")
        try {
            context.contentResolver.query(
                UserDictionary.Words.CONTENT_URI,
                arrayOf(UserDictionary.Words.WORD, UserDictionary.Words.SHORTCUT), null, null, null
            )?.use { c ->
                while (c.moveToNext() && !found.full()) {
                    val word = c.getString(0) ?: continue
                    val shortcut = c.getString(1)
                    if (shortcut.isNullOrBlank()) found.word(word) else found.shortcut(shortcut, word)
                }
            }
        } catch (t: Throwable) {
            // Some phones have no personal dictionary at all ("Unknown URL content://user_dictionary/words").
            Log.w(TAG, "import: could not read the phone's dictionary", t)
            return failed("This phone has no personal dictionary Myna can read.")
        }
        if (found.isEmpty()) return failed("This phone's dictionary is empty.")
        return teach(context, found)
    }

    // ---- teaching -------------------------------------------------------------------------------------------------

    private fun teach(context: Context, found: Found): Result {
        val words = found.words.toList()
        val shortcuts = LinkedHashMap(found.shortcuts)
        val source = found.formats.joinToString(", ").ifEmpty { "a word list" }
        val link = Keyboard.link
            ?: return Result(source, words, shortcuts, 0, "The keyboard isn't ready yet. Try again in a moment.")
        if (!Vocabulary.isKeyboardEnabled(context))
            return Result(source, words, shortcuts, 0, "Turn on Myna keyboard first, then import again.")
        val added = runCatching { link.addWords(words) + link.addShortcuts(shortcuts) }
            .onFailure { Log.w(TAG, "import: keyboard refused the words", it) }.getOrDefault(0)
        return Result(source, words, shortcuts, added)
    }

    private fun failed(message: String) = Result("", emptyList(), emptyMap(), 0, message)

    // ---- collecting -----------------------------------------------------------------------------------------------

    private class Found(firstFormat: String? = null) {
        val words = LinkedHashSet<String>()
        val shortcuts = LinkedHashMap<String, String>()
        val formats = LinkedHashSet<String>().apply { firstFormat?.let { add(it) } }

        fun isEmpty() = words.isEmpty() && shortcuts.isEmpty()
        fun full() = words.size >= MAX_WORDS

        /** Adds an entry the user chose to keep (letters required, phrases of up to a few words allowed). */
        fun word(raw: String) {
            if (full()) return
            val w = clean(raw) ?: return
            if (w.any { it.isLetter() }) words.add(w)
        }

        /** Adds a typed shortcut for [rawWord] (the word may be an emoji or symbol). */
        fun shortcut(rawShortcut: String, rawWord: String) {
            val w = clean(rawWord) ?: return
            val s = clean(rawShortcut)
            if (s == null || s == w) { word(w); return }
            if (shortcuts.size < MAX_SHORTCUTS && s !in shortcuts) shortcuts[s] = w
        }

        private fun clean(raw: String): String? {
            val w = raw.trim().trim('"').trim().replace(Regex("\\s+"), " ")
            if (w.isEmpty() || w.length > MAX_WORD_LENGTH || w.any { it.isISOControl() }) return null
            if (w.all { it.isDigit() || !it.isLetterOrDigit() } && w.none { Character.getType(it) == Character.OTHER_SYMBOL.toInt() || Character.isSurrogate(it) })
                return null // numbers and bare punctuation are not vocabulary (emoji are allowed as shortcut targets)
            return w
        }
    }

    // ---- reading files --------------------------------------------------------------------------------------------

    /** The whole stream, or null if it is longer than [max]. */
    private fun readAtMost(input: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > max) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun isZip(b: ByteArray) = b.size >= 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() &&
        b[2] == 3.toByte() && b[3] == 4.toByte()

    /** Unpacks [bytes] with limits and parses each file in it; a zip inside a zip is opened once. */
    private fun readZip(bytes: ByteArray, found: Found, depth: Int) {
        var entries = 0
        var unzipped = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = (try { zip.nextEntry } catch (t: Throwable) { Log.w(TAG, "import: bad zip entry", t); null })
                    ?: break
                if (++entries > MAX_ZIP_ENTRIES || found.full()) break
                if (entry.isDirectory || isNotWords(entry.name)) continue
                val data = (try { readAtMost(zip, MAX_ENTRY_BYTES) } catch (t: Throwable) { null }) ?: continue
                unzipped += data.size
                if (unzipped > MAX_UNZIPPED_BYTES) break
                if (isZip(data)) { if (depth < 1) readZip(data, found, depth + 1); continue }
                val text = decode(data) ?: continue
                parse(text, found, inArchive = true)
            }
        }
    }

    /**
     * Files inside backups that hold settings, removed words or clipboard text, not vocabulary. A keyboard backup
     * (HeliBoard's, FUTO's) carries these next to the words; "blacklists" are words the user deleted.
     */
    private fun isNotWords(path: String): Boolean {
        val p = path.lowercase()
        return listOf("__macosx", "blacklist", "clipboard", "layouts/", "preferences", "prefs", "settings", "theme",
            "font", "color", "demographics", "background").any { it in p }
    }

    /** Text from bytes (UTF-8 or UTF-16 with a byte-order mark), or null for binary data. */
    private fun decode(b: ByteArray): String? {
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        val start = if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) 3 else 0
        val sample = minOf(b.size, 8192)
        for (i in start until sample) if (b[i] == 0.toByte()) return null
        val text = String(b, start, b.size - start, Charsets.UTF_8)
        val head = text.take(8192)
        val bad = head.count { it == '\uFFFD' || (it.isISOControl() && it != '\n' && it != '\r' && it != '\t') }
        return if (bad > head.length / 50 + 2) null else text
    }

    // ---- formats --------------------------------------------------------------------------------------------------

    /** Works out the format from the text itself and collects its words into [found]. */
    private fun parse(text: String, found: Found, inArchive: Boolean) {
        val firstLine = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return
        val trimmed = text.trimStart()
        when {
            firstLine.startsWith("# Gboard Dictionary", ignoreCase = true) -> gboard(text, found)
            trimmed.startsWith("{") || trimmed.startsWith("[") -> if (!json(text, found)) list(text, found, !inArchive)
            trimmed.startsWith("<") -> xml(text, found, !inArchive)
            COMBINED_WORD.containsMatchIn(text) -> combined(text, found)
            else -> list(text, found, !inArchive)
        }
    }

    /**
     * Gboard's dictionary.txt: "# Gboard Dictionary version:1", then one entry per line, tab-separated
     * shortcut, word, language (empty shortcut for a plain word). Version 2 names its columns in a
     * "# Gboard Dictionary format:" line, which is followed when present.
     */
    private fun gboard(text: String, found: Found) {
        found.formats.add("Gboard")
        var columns = listOf("shortcut", "word", "language_tag")
        for (line in text.lineSequence()) {
            if (found.full()) break
            if (line.startsWith("#")) {
                val format = Regex("(?i)^#\\s*Gboard Dictionary format\\s*:(.*)$").find(line.trim())
                if (format != null) columns = format.groupValues[1].trim().split(Regex("[\\t ]+")).map { it.lowercase() }
                continue
            }
            if (line.isBlank()) continue
            val parts = line.split('\t')
            if (parts.size == 1) { found.word(parts[0]); continue }
            val word = parts.getOrNull(columns.indexOf("word").takeIf { it >= 0 } ?: 1)?.trim().orEmpty()
            val shortcut = parts.getOrNull(columns.indexOf("shortcut").takeIf { it >= 0 } ?: 0)?.trim().orEmpty()
            when {
                word.isEmpty() -> found.word(shortcut)
                shortcut.isEmpty() -> found.word(word)
                else -> found.shortcut(shortcut, word)
            }
        }
    }

    private val COMBINED_WORD = Regex("(?m)^\\s*word=")

    /**
     * The AOSP "combined" word list that FlorisBoard exports and HeliBoard/OpenBoard dictionaries are built from:
     * " word=hello,f=120" lines, optionally followed by "  shortcut=...,f=..." for that word.
     */
    private fun combined(text: String, found: Found) {
        found.formats.add("FlorisBoard / AOSP word list")
        val entries = ArrayList<Pair<String, String?>>()
        for (line in text.lineSequence()) {
            val t = line.trim()
            when {
                t.startsWith("word=") -> {
                    if (t.contains("not_a_word=true")) continue
                    entries.add(t.removePrefix("word=").substringBefore(',') to null)
                }
                t.startsWith("shortcut=") && entries.isNotEmpty() ->
                    entries[entries.lastIndex] = entries.last().first to t.removePrefix("shortcut=").substringBefore(',')
            }
            if (entries.size >= MAX_WORDS) break
        }
        for ((word, shortcut) in entries) {
            if (shortcut == null) { found.word(word); continue }
            // Keyboards disagree on which side is typed: the shorter one is the shortcut ("omw" -> "on my way").
            if (shortcut.length < word.length) found.shortcut(shortcut, word) else found.shortcut(word, shortcut)
        }
    }

    private val LIST_KEYS = setOf("terms", "words", "wordlist", "word_list", "userwords", "user_words", "dictionary",
        "entries", "vocabulary", "learned", "learnedwords", "learned_words", "customwords", "custom_words", "userdictionary",
        "user_dictionary", "personaldictionary", "personal_dictionary")
    private val WORD_KEYS = listOf("word", "term", "phrase")
    private val SHORTCUT_KEYS = listOf("shortcut", "abbreviation", "abbr")

    /**
     * JSON: a plain array of words, SwiftKey's export ({"terms": [...]}), or objects with a "word" (and maybe a
     * "shortcut") such as FUTO's userdictionary.json. Strings under other keys (settings) are ignored.
     */
    private fun json(text: String, found: Found): Boolean {
        val root = runCatching { JSONTokener(text).nextValue() }.getOrNull() ?: return false
        if (root !is JSONArray && root !is JSONObject) return false
        val before = found.words.size + found.shortcuts.size
        walk(root, null, 0, found)
        val got = found.words.size + found.shortcuts.size > before
        if (got) found.formats.add(if (root is JSONObject && root.has("terms")) "SwiftKey" else "JSON word list")
        return got
    }

    private fun walk(value: Any?, key: String?, depth: Int, found: Found) {
        if (depth > 8 || found.full()) return
        when (value) {
            is JSONArray -> for (i in 0 until value.length()) {
                val e = value.opt(i)
                if (e is String) { if (key == null || key.lowercase() in LIST_KEYS) found.word(e) }
                else walk(e, key, depth + 1, found)
            }
            is JSONObject -> {
                val word = WORD_KEYS.firstNotNullOfOrNull { k -> (value.opt(k) as? String)?.takeIf { it.isNotBlank() } }
                if (word != null) {
                    val shortcut = SHORTCUT_KEYS.firstNotNullOfOrNull { k -> (value.opt(k) as? String)?.takeIf { it.isNotBlank() } }
                    if (shortcut != null) found.shortcut(shortcut, word) else found.word(word)
                } else {
                    val keys = value.keys()
                    while (keys.hasNext()) { val k = keys.next(); walk(value.opt(k), k, depth + 1, found) }
                }
            }
        }
    }

    private val XML_WORD_ATTR = Regex("\\bword\\s*=\\s*(\"([^\"]*)\"|'([^']*)')")
    private val XML_WORD_ELEMENT = Regex("<word\\b[^>]*>([^<]{1,64})</word>", RegexOption.IGNORE_CASE)

    /** XML: AnySoftKeyboard's UserWords.xml (word="..." attributes) or any <word>...</word> list. */
    private fun xml(text: String, found: Found, allowAnyText: Boolean) {
        val before = found.words.size
        XML_WORD_ATTR.findAll(text).forEach { m -> found.word(unescapeXml(m.groupValues[2].ifEmpty { m.groupValues[3] })) }
        XML_WORD_ELEMENT.findAll(text).forEach { m -> found.word(unescapeXml(m.groupValues[1])) }
        if (found.words.size > before) { found.formats.add("AnySoftKeyboard / XML word list"); return }
        if (allowAnyText) anyText(text.replace(Regex("<[^>]*>"), " "), found)
    }

    private fun unescapeXml(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace(Regex("&#(x?)([0-9a-fA-F]+);")) { m ->
            val code = m.groupValues[2].toIntOrNull(if (m.groupValues[1].isEmpty()) 10 else 16)
            if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else ""
        }.replace("&amp;", "&")

    private val ENTRY = Regex("^[\\p{L}\\p{M}\\p{N}'’.\\-]+( [\\p{L}\\p{M}\\p{N}'’.\\-]+){0,3}$")

    /**
     * A plain list: one word (or short phrase) per line, or a table (CSV, semicolons or tabs) with a "word" column or
     * a column that is mostly words. Anything else falls back to [anyText] when [allowAnyText].
     */
    private fun list(text: String, found: Found, allowAnyText: Boolean) {
        val lines = text.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
            .take(MAX_WORDS * 2).toList()
        if (lines.isEmpty()) return
        val delimiter = listOf('\t', ',', ';').firstOrNull { d -> lines.count { d in it } >= lines.size * 0.6 }
        if (delimiter != null) {
            val rows = lines.map { splitRow(it, delimiter) }
            val header = rows.first().map { it.lowercase() }
            var wordCol = header.indexOfFirst { it in setOf("word", "words", "term", "phrase", "expansion") }
            val shortcutCol = header.indexOfFirst { it in setOf("shortcut", "abbreviation", "abbr") }
            val data = if (wordCol >= 0) rows.drop(1) else rows
            if (wordCol < 0) {
                val width = rows.maxOf { it.size }
                wordCol = (0 until width).firstOrNull { c -> data.count { r -> r.getOrNull(c)?.let { ENTRY.matches(it) && it.any(Char::isLetter) } == true } >= data.size * 0.6 } ?: -1
            }
            if (wordCol >= 0) {
                found.formats.add("table of words")
                for (r in data) {
                    val word = r.getOrNull(wordCol) ?: continue
                    val shortcut = if (shortcutCol >= 0) r.getOrNull(shortcutCol).orEmpty() else ""
                    if (shortcut.isNotEmpty()) found.shortcut(shortcut, word) else found.word(word)
                }
                return
            }
        } else if (lines.count { ENTRY.matches(it) } >= lines.size * 0.8) {
            found.formats.add("word list")
            lines.filter { ENTRY.matches(it) }.forEach { found.word(it) }
            return
        }
        if (allowAnyText) anyText(text, found)
    }

    /** One table row split on [d], honouring double quotes. */
    private fun splitRow(line: String, d: Char): List<String> {
        val out = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && quoted && i + 1 < line.length && line[i + 1] == '"' -> { cell.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                ch == d && !quoted -> { out.add(cell.toString().trim()); cell.setLength(0) }
                else -> cell.append(ch)
            }
            i++
        }
        out.add(cell.toString().trim())
        return out
    }

    private val TOKEN = Regex("\\p{L}[\\p{L}\\p{M}'’\\-]*[\\p{L}\\p{M}]")

    /**
     * Unknown text: the distinct word-like tokens that are not ordinary dictionary words (importing "the" and "and"
     * would teach the keyboard nothing). Without the keyboard to ask, every distinct token is kept.
     */
    private fun anyText(text: String, found: Found) {
        val link = Keyboard.link
        val tokens = TOKEN.findAll(text).map { it.value }.filter { it.length in 2..32 }.distinct().take(MAX_WORDS).toList()
        val before = found.words.size
        for (t in tokens) {
            if (found.full()) break
            if (link == null || !runCatching { link.isWord(t) }.getOrDefault(false)) found.word(t)
        }
        if (found.words.size > before) found.formats.add("words found in the text")
    }
}
