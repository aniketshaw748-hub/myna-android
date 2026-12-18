// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import java.io.File

/**
 * Myna: the GIFs the user sent lately, shown first on the GIF page. Only what is needed to show and send one again
 * (its id, preview, still and GIF URLs, size): never a search word and never anything typed. Kept in
 * `noBackupFilesDir/myna_gif_recents.txt` (never in a backup), at most [MAX]; cleared by "Recent GIFs" in Settings
 * and with "clear learned data". Not recorded in incognito (the GIF page does not open there at all).
 */
object MynaGifRecents {
    const val MAX = 24
    private const val FILE = "myna_gif_recents.txt"

    @Volatile private var cached: List<MynaGifItem>? = null

    fun file(noBackupDir: File) = File(noBackupDir, FILE)

    @Synchronized
    fun load(noBackupDir: File): List<MynaGifItem> {
        cached?.let { return it }
        val f = file(noBackupDir)
        val list = if (f.isFile) runCatching { parse(f.readLines()) }.getOrDefault(emptyList()) else emptyList()
        cached = list
        return list
    }

    @Synchronized
    fun add(noBackupDir: File, item: MynaGifItem) {
        val list = added(load(noBackupDir), item)
        cached = list
        runCatching {
            val f = file(noBackupDir)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(list.joinToString("\n") { line(it) })
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    @Synchronized
    fun clear(noBackupDir: File) {
        cached = emptyList()
        file(noBackupDir).delete()
    }

    /** [item] first, no duplicate of it, at most [MAX]. Pure. */
    fun added(list: List<MynaGifItem>, item: MynaGifItem): List<MynaGifItem> =
        (listOf(item) + list.filter { it.id != item.id || it.gifUrl != item.gifUrl }).take(MAX)

    /** One line per GIF, tab separated; tabs and line breaks are never in the URLs or ids kept. Pure. */
    fun line(i: MynaGifItem): String = listOf(i.id, i.previewUrl, i.stillUrl ?: "", i.previewWidth.toString(),
        i.previewHeight.toString(), i.gifUrl, i.gifSize.toString()).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }

    fun parse(lines: List<String>): List<MynaGifItem> = lines.mapNotNull { l ->
        val p = l.split('\t')
        if (p.size < 7) return@mapNotNull null
        val preview = MynaGifJson.secure(p[1]) ?: return@mapNotNull null
        val gif = MynaGifJson.secure(p[5]) ?: return@mapNotNull null
        MynaGifItem(p[0], "", preview, MynaGifJson.secure(p[2].ifEmpty { null }), p[3].toIntOrNull() ?: 0,
            p[4].toIntOrNull() ?: 0, gif, p[6].toLongOrNull() ?: 0L, null, null)
    }.take(MAX)
}
