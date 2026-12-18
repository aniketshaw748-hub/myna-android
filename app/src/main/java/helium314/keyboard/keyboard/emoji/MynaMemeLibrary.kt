// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import java.io.File

/**
 * Myna: the memes already on the phone: the user's favourites and the ones he sent lately, each with a small preview
 * stored here, so the suggestion strip can offer one in LOCAL mode (the default) without asking the internet anything,
 * and the Meme Finder's Favourites and Recent lanes show at once.
 *
 * - Bounded: at most [MAX_ITEMS] memes and [MAX_BYTES] of previews (one preview at most [MAX_PREVIEW_BYTES]); the
 *   oldest non-favourite goes first ([evict], pure and tested).
 * - App-private, never in a backup: `noBackupFilesDir/myna_memes/` (index.txt + previews named by a hash of the URL).
 * - What is kept: the service's ids and URLs, the title, the kinds and the search words that found it (table words,
 *   [MynaMemeAngles]) and the mood it was sent for: never anything typed.
 * - Cleared by "Recent GIFs" (recents and favourites' previews) and by "clear learned data" ([MynaGif.clearRecents]).
 *
 * KLIPY caching note (`research/gif-services.md`): KLIPY's terms ask apps not to store or mirror results, which is why
 * search previews stay in memory. These previews are of items the USER sent or saved (his own history, like a
 * messaging app keeping what was sent), kept small and few. To confirm with KLIPY before a public release.
 */
class MynaMemeLibrary(private val dir: File?) {
    data class Entry(val item: MynaGifItem, val tags: List<String>, val mood: String?, val favourite: Boolean, val lastUsed: Long)

    private var entries: MutableList<Entry> = ArrayList()
    private var loaded = false
    // Myna (REVIEW-5 minor 5): the previews kept, by file name, with their sizes, known in memory, so matching never
    // stats a file on the suggestion thread; disk writes happen outside this object's lock, under [io], so a reader on
    // the UI or suggestion thread never waits for a write
    private val kept = HashMap<String, Long>()
    private val io = Any()

    private fun index() = dir?.let { File(it, "index.txt") }
    private fun previewDir() = dir?.let { File(it, "previews") }
    fun previewFile(url: String): File? = previewDir()?.let { File(it, MynaGifCache.key(url)) }

    /** A preview of [url] is kept on the phone (no disk access once loaded). */
    @Synchronized
    fun hasPreview(url: String): Boolean { load(); return MynaGifCache.key(url) in kept }

    @Synchronized
    fun all(): List<Entry> { load(); return entries.toList() }

    @Synchronized
    fun favourites(): List<Entry> { load(); return entries.filter { it.favourite }.sortedByDescending { it.lastUsed } }

    @Synchronized
    fun recents(): List<Entry> { load(); return entries.sortedByDescending { it.lastUsed } }

    @Synchronized
    fun isFavourite(id: String) = all().any { it.item.id == id && it.favourite }

    /**
     * Memes on the phone that fit [tags] (a mood's name, topic searches, kinds): any shared tag. Favourites first, then
     * the most recent. Local only: nothing is asked of a service.
     */
    @Synchronized
    fun match(tags: Collection<String>, limit: Int = 5): List<Entry> {
        val want = tags.map { it.lowercase() }.toSet()
        if (want.isEmpty()) return emptyList()
        return all().filter { e -> e.tags.any { it.lowercase() in want } || (e.mood != null && e.mood.lowercase() in want) }
            .sortedWith(compareByDescending<Entry> { it.favourite }.thenByDescending { it.lastUsed }).take(limit)
    }

    /** The preview bytes kept for [e] (null: none kept, or cleared). */
    fun preview(e: Entry): ByteArray? = previewFile(e.item.previewUrl)?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }

    /**
     * [item] was sent (or saved, [favourite]) with [tags] for [mood]; [previewBytes] is its preview if at hand. A
     * favourite stays a favourite when sent again.
     */
    fun add(item: MynaGifItem, tags: List<String>, mood: String?, favourite: Boolean, previewBytes: ByteArray?, now: Long = System.currentTimeMillis()) {
        var write: File? = null
        val drop: List<File>
        val snapshot: List<Entry>
        synchronized(this) {
            load()
            val old = entries.firstOrNull { it.item.id == item.id && it.item.gifUrl == item.gifUrl }
            entries.remove(old)
            val merged = Entry(item, (tags + (old?.tags ?: emptyList())).distinct().take(MAX_TAGS), mood ?: old?.mood,
                favourite || old?.favourite == true, now)
            entries.add(0, merged)
            val key = MynaGifCache.key(item.previewUrl)
            if (previewBytes != null && previewBytes.size <= MAX_PREVIEW_BYTES && key !in kept) {
                write = previewFile(item.previewUrl)
                if (write != null) kept[key] = previewBytes.size.toLong()
            }
            drop = trim()
            snapshot = entries.toList()
        }
        synchronized(io) {
            write?.let { f -> runCatching { f.parentFile?.mkdirs(); if (!f.isFile) f.writeBytes(previewBytes!!) } }
            drop.forEach { it.delete() }
            save(snapshot)
        }
    }

    /** Takes [id] out of the favourites (it stays a recent while it fits). */
    fun unfavourite(id: String) {
        val snapshot = synchronized(this) {
            load()
            entries = entries.map { if (it.item.id == id) it.copy(favourite = false) else it }.toMutableList()
            entries.toList()
        }
        synchronized(io) { save(snapshot) }
    }

    fun remove(id: String) {
        val files: List<File>
        val snapshot = synchronized(this) {
            load()
            files = entries.filter { it.item.id == id }.mapNotNull { e -> kept.remove(MynaGifCache.key(e.item.previewUrl)); previewFile(e.item.previewUrl) }
            entries.removeAll { it.item.id == id }
            entries.toList()
        }
        synchronized(io) { files.forEach { it.delete() }; save(snapshot) }
    }

    fun clear() {
        synchronized(this) { entries.clear(); kept.clear(); loaded = true }
        synchronized(io) { dir?.deleteRecursively() }
    }

    /** Drops what is over the bounds from [entries]; returns the preview files to delete (outside the lock). */
    private fun trim(): List<File> {
        val sizes = entries.associate { it.item.id to (kept[MynaGifCache.key(it.item.previewUrl)] ?: 0L) }
        val drop = evict(entries, sizes, MAX_ITEMS, MAX_BYTES).toSet()
        if (drop.isEmpty()) return emptyList()
        val files = entries.filter { it.item.id in drop }.mapNotNull { e -> kept.remove(MynaGifCache.key(e.item.previewUrl)); previewFile(e.item.previewUrl) }
        entries.removeAll { it.item.id in drop }
        return files
    }

    private fun load() {
        if (loaded) return
        loaded = true
        previewDir()?.listFiles()?.forEach { kept[it.name] = it.length() }
        val f = index() ?: return
        if (!f.isFile) return
        entries = runCatching { parse(f.readLines()) }.getOrDefault(emptyList()).toMutableList()
    }

    private fun save(snapshot: List<Entry>) {
        val f = index() ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(snapshot.joinToString("\n") { line(it) })
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    companion object {
        const val MAX_ITEMS = 60
        const val MAX_BYTES = 6L * 1024 * 1024
        const val MAX_PREVIEW_BYTES = 400_000
        const val MAX_TAGS = 12

        /** The ids to drop so at most [maxItems] and [maxBytes] stay: oldest non-favourites first, then oldest favourites. Pure. */
        fun evict(entries: List<Entry>, sizes: Map<String, Long>, maxItems: Int, maxBytes: Long): List<String> {
            var count = entries.size
            var bytes = entries.sumOf { sizes[it.item.id] ?: 0L }
            val order = entries.sortedWith(compareBy<Entry> { it.favourite }.thenBy { it.lastUsed })
            val out = ArrayList<String>()
            for (e in order) {
                if (count <= maxItems && bytes <= maxBytes) break
                out.add(e.item.id)
                count--
                bytes -= sizes[e.item.id] ?: 0L
            }
            return out
        }

        private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')

        fun line(e: Entry): String = (listOf(MynaGifRecents.line(e.item), clean(e.item.title.take(80)),
            e.tags.joinToString(",") { clean(it).replace(",", " ") }, e.mood ?: "", if (e.favourite) "1" else "0", e.lastUsed.toString()))
            .joinToString("\t")

        fun parse(lines: List<String>): List<Entry> = lines.mapNotNull { l ->
            val p = l.split('\t')
            if (p.size < 12) return@mapNotNull null
            val item = MynaGifRecents.parse(listOf(p.take(7).joinToString("\t"))).firstOrNull() ?: return@mapNotNull null
            Entry(item.copy(title = p[7]), p[8].split(',').filter { it.isNotBlank() }, p[9].ifEmpty { null }, p[10] == "1",
                p[11].toLongOrNull() ?: 0L)
        }.take(MAX_ITEMS)
    }
}
