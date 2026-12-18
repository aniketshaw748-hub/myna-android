// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import java.io.File

/**
 * Where a finished dictation goes when it is ready (plain logic, no Android, unit-tested).
 * The words are typed only into the box the dictation was started in; anywhere else they wait as a pending dictation.
 */
object MynaVoiceRoute {
    enum class Way { NOTHING, TYPE, TYPE_HIDDEN, PEND }

    /**
     * [startedIn] and [nowIn] are editor tokens ([MynaLearn.field]): the box when talking began and the box now.
     * [connected]: the keyboard has an input connection; [inputOpen]: no onFinishInput since that box started;
     * [keysUp]: the keyboard is on screen (then it types the usual way, else straight through the connection).
     */
    fun decide(text: String, startedIn: String?, nowIn: String?, connected: Boolean, inputOpen: Boolean, keysUp: Boolean): Way = when {
        text.isBlank() -> Way.NOTHING
        startedIn == null || startedIn != nowIn || !connected || !inputOpen -> Way.PEND
        keysUp -> Way.TYPE
        else -> Way.TYPE_HIDDEN
    }

    /** The same spacing as LatinIME.onDictatedText (no phantom space while hidden): one space after a word. */
    fun spaced(before: CharSequence?, text: String): String {
        val afterWord = before != null && before.isNotEmpty() && !Character.isWhitespace(before[before.length - 1]) &&
            "([{/-".indexOf(before[before.length - 1]) < 0
        return (if (afterWord) " " else "") + text
    }

    /** The first words of [text] for the chip, at most [max] chars, with an ellipsis when cut. */
    fun preview(text: String, max: Int = 28): String {
        val t = text.trim().replace(Regex("\\s+"), " ")
        if (t.length <= max) return t
        val cut = t.substring(0, max).let { s -> s.lastIndexOf(' ').let { if (it > max / 2) s.substring(0, it) else s } }
        return cut.trimEnd() + "…"
    }
}

/**
 * Dictations that finished when their box was gone, waiting to be offered as a chip. Kept on disk in [file]
 * (app-private, not backed up) so an app restart or a quiet self-update does not lose them; incognito ones
 * ([Item.keep] false) only in memory. Expire after [MAX_AGE_MS]. Main thread only.
 */
class MynaPendingStore(private val file: File?, private val now: () -> Long = System::currentTimeMillis) {
    /** [pkg]: the app the dictation was made in (null: not known, e.g. kept by an older version). */
    class Item(val text: String, val at: Long, val keep: Boolean, val pkg: String? = null)

    private val memory = mutableListOf<Item>()
    private var disk: MutableList<Item>? = null

    private fun saved(): MutableList<Item> = disk ?: load().also { disk = it }

    fun add(text: String, keep: Boolean, pkg: String? = null) {
        if (text.isBlank()) return
        val item = Item(text, now(), keep, pkg?.takeIf { it.isNotEmpty() && '\t' !in it && '\n' !in it })
        if (!keep) { memory += item; while (memory.size > MAX_ITEMS) memory.removeAt(0); return }
        val d = saved()
        d.removeAll { expired(it) } // every write also drops what has expired
        d += item
        while (d.size > MAX_ITEMS) d.removeAt(0)
        write(d)
    }

    /** The oldest pending dictation that has not expired, or null. Expired ones are dropped. */
    fun first(): Item? {
        prune()
        return (saved() + memory).minByOrNull { it.at }
    }

    fun all(): List<Item> { prune(); return (saved() + memory).sortedBy { it.at } }

    /**
     * The oldest dictation that may be offered in app [pkg]: for its first [APP_ONLY_MS] only in the app it was made
     * in (a private chat's words do not show in another app's box right away), after that anywhere.
     */
    fun firstFor(pkg: String?): Item? {
        prune()
        val t = now()
        return (saved() + memory).filter { offeredIn(it, pkg, t) }.minByOrNull { it.at }
    }

    /** Whether [item]'s words may be shown in app [pkg] (the chip then says only "Insert dictation" when they may not). */
    fun showsWords(item: Item, pkg: String?): Boolean = item.pkg == null || item.pkg == pkg

    /** False if [item] was not (or no longer) waiting: a second tap on an old chip must not type it again. */
    fun remove(item: Item): Boolean {
        if (memory.remove(item)) return true
        val d = saved()
        if (!d.remove(item)) return false
        d.removeAll { expired(it) }
        write(d)
        return true
    }

    private fun expired(i: Item): Boolean { val t = now(); return t - i.at > MAX_AGE_MS || i.at - t > MAX_AGE_MS }

    /** Drops expired dictations, from memory and from the file (also called at keyboard start). */
    fun prune() {
        memory.removeAll { expired(it) }
        val d = saved()
        if (d.removeAll { expired(it) }) write(d)
    }

    private fun load(): MutableList<Item> {
        val f = file ?: return mutableListOf()
        val lines = runCatching { if (f.exists()) f.readLines(Charsets.UTF_8) else emptyList() }.getOrDefault(emptyList())
        return lines.mapNotNull { line ->
            val tab = line.indexOf('\t')
            if (tab <= 0) return@mapNotNull null
            val at = line.substring(0, tab).toLongOrNull() ?: return@mapNotNull null
            // "at<TAB>text" (older) or "at<TAB>app<TAB>text": the text's own tabs are escaped, so a second raw tab is the app's
            val rest = line.substring(tab + 1)
            val second = rest.indexOf('\t')
            if (second >= 0) Item(unescape(rest.substring(second + 1)), at, true, rest.substring(0, second).ifEmpty { null })
            else Item(unescape(rest), at, true)
        }.toMutableList()
    }

    /** Written whole to a temp file, then renamed over the old one: a crash never leaves half a file. */
    private fun write(items: List<Item>) {
        val f = file ?: return
        runCatching {
            if (items.isEmpty()) { f.delete(); return }
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(items.joinToString("") { "${it.at}\t${it.pkg ?: ""}\t${escape(it.text)}\n" }, Charsets.UTF_8)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    companion object {
        const val MAX_AGE_MS = 24 * 60 * 60 * 1000L
        /** A dictation is offered only in the app it was made in for this long, then in any app. */
        const val APP_ONLY_MS = 2 * 60 * 1000L

        internal fun offeredIn(item: Item, pkg: String?, now: Long): Boolean =
            item.pkg == null || item.pkg == pkg || now - item.at >= APP_ONLY_MS
        const val MAX_ITEMS = 10

        internal fun escape(s: String) = buildString {
            for (c in s) when (c) {
                '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t"); else -> append(c)
            }
        }

        internal fun unescape(s: String) = buildString {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    append(when (s[i + 1]) { 'n' -> '\n'; 'r' -> '\r'; 't' -> '\t'; else -> s[i + 1] }); i += 2
                } else { append(c); i++ }
            }
        }
    }
}
