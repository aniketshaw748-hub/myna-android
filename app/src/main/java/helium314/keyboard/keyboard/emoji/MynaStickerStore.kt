// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import java.io.File

/**
 * One sticker the page can show and send.
 * - [Kind.FOLDER]: a file in a folder the user gave (his WhatsApp stickers); [ref] is its content URI, nothing is copied;
 * - [Kind.MADE]: made with Myna; [ref] is a file name in [MynaStickerStore.madeDir];
 * - [Kind.KLIPY]: a result of KLIPY's sticker search; [ref] is its id and [klipy] its addresses, never its pictures.
 */
data class MynaSticker(val kind: Kind, val ref: String, val title: String = "", val klipy: MynaGifItem? = null, val time: Long = 0L) {
    enum class Kind { FOLDER, MADE, KLIPY }
    /** The same sticker, whenever it was seen. */
    val key: String get() = kind.name + ":" + ref
}

/**
 * Myna: the stickers sent lately, the favourites, the ones the user took out of "Mine", and the ones made with Myna.
 * On the phone only, in `noBackupFilesDir/myna_stickers` (never in a backup). Nothing typed is kept, except inside the
 * picture of a sticker the user made himself. "Clear learned data" clears the recents and favourites, not the stickers
 * he saved. Thread-safe; writes go to the disk at once, so call the writers from a worker.
 */
class MynaStickerStore(private val dir: File?) {
    private val recents = ArrayList<MynaSticker>()
    private val favourites = ArrayList<MynaSticker>()
    private val hidden = LinkedHashSet<String>()
    private var loaded = false

    val madeDir: File? get() = dir?.let { File(it, "made") }
    private fun list() = dir?.let { File(it, "list.txt") }

    @Synchronized fun recents(): List<MynaSticker> { load(); return recents.toList() }
    @Synchronized fun favourites(): List<MynaSticker> { load(); return favourites.toList() }
    @Synchronized fun isFavourite(s: MynaSticker): Boolean { load(); return favourites.any { it.key == s.key } }
    /** Files left out of "Mine": taken out by the user (their URI) or unreadable ([MynaStickerFolder.mark]). */
    @Synchronized fun hidden(): Set<String> { load(); return hidden.toSet() }

    @Synchronized fun sent(s: MynaSticker, now: Long = System.currentTimeMillis()) {
        load()
        recents.removeAll { it.key == s.key }
        recents.add(0, s)
        while (recents.size > MAX_RECENTS) recents.removeAt(recents.size - 1)
        save()
        dropLooseMade(now)
    }

    @Synchronized fun setFavourite(s: MynaSticker, on: Boolean) {
        load()
        favourites.removeAll { it.key == s.key }
        if (on) favourites.add(0, s)
        while (favourites.size > MAX_FAVOURITES) favourites.removeAt(favourites.size - 1)
        save()
    }

    /** Takes [s] out of the recents and favourites. */
    @Synchronized fun forget(s: MynaSticker) {
        load()
        val a = recents.removeAll { it.key == s.key }
        val b = favourites.removeAll { it.key == s.key }
        if (a || b) save()
    }

    /** [s] shows no more: a made one is deleted, a folder's file stays where it is and is only left out here. */
    @Synchronized fun remove(s: MynaSticker) {
        load()
        recents.removeAll { it.key == s.key }
        favourites.removeAll { it.key == s.key }
        when (s.kind) {
            MynaSticker.Kind.MADE -> madeFile(s.ref)?.delete()
            MynaSticker.Kind.FOLDER -> hide(s.ref)
            MynaSticker.Kind.KLIPY -> {}
        }
        save()
    }

    /** A file no decoder can read: the page skips it from now on. */
    @Synchronized fun broken(mark: String) { load(); hide(mark); save() }

    private fun hide(mark: String) {
        hidden += mark
        while (hidden.size > MAX_HIDDEN) hidden.remove(hidden.first())
    }

    // ---------------------------------------------------------------- made with Myna

    fun madeFile(name: String): File? = madeDir?.takeIf { NAME.matches(name) }?.let { File(it, name) }

    /** The saved ones, newest first (one that was only sent is in the recents, not here). */
    fun made(): List<MynaSticker> = madeDir?.listFiles()?.filter { it.name.startsWith(SAVED) && NAME.matches(it.name) }
        ?.sortedByDescending { it.name.removePrefix(SAVED).removeSuffix(".webp").toLongOrNull() ?: 0L }
        ?.map { MynaSticker(MynaSticker.Kind.MADE, it.name) }.orEmpty()

    /** Keeps a made sticker: [saved] in "Mine", else only while it is a recent or a favourite. */
    fun addMade(bytes: ByteArray, saved: Boolean, now: Long = System.currentTimeMillis()): MynaSticker? {
        val name = (if (saved) SAVED else LOOSE) + now + ".webp"
        val f = madeFile(name) ?: return null
        return runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "$name.tmp")
            tmp.writeBytes(bytes)
            check(tmp.renameTo(f))
            MynaSticker(MynaSticker.Kind.MADE, name)
        }.getOrNull()
    }

    private fun dropLooseMade(now: Long) {
        val used = (recents + favourites).filter { it.kind == MynaSticker.Kind.MADE }.map { it.ref }.toSet()
        madeDir?.listFiles()?.forEach { if (!it.name.startsWith(SAVED) && it.name !in used && it.lastModified() < now - LOOSE_KEEP_MS) it.delete() }
    }

    /** "Clear learned data": what was sent and marked goes; the stickers the user saved stay. */
    @Synchronized fun clearLearned() {
        load()
        recents.clear()
        favourites.clear()
        madeDir?.listFiles()?.forEach { if (!it.name.startsWith(SAVED)) it.delete() }
        save()
    }

    // ---------------------------------------------------------------- the file

    private fun load() {
        if (loaded) return
        loaded = true
        val lines = list()?.takeIf { it.isFile }?.let { runCatching { it.readLines() }.getOrNull() }.orEmpty()
        for (l in lines) when {
            l.startsWith("H\t") -> hidden += l.substring(2)
            l.startsWith("R\t") -> parse(l.substring(2))?.let { recents += it }
            l.startsWith("F\t") -> parse(l.substring(2))?.let { favourites += it }
        }
    }

    private fun save() {
        val f = list() ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText((recents.map { "R\t" + line(it) } + favourites.map { "F\t" + line(it) } + hidden.map { "H\t" + clean(it) }).joinToString("\n"))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    companion object {
        const val MAX_RECENTS = 40
        const val MAX_FAVOURITES = 200
        private const val MAX_HIDDEN = 2000
        private const val SAVED = "s"
        private const val LOOSE = "r"
        /** A made sticker that is in no list is deleted, but never while it may still be on its way to an app. */
        private const val LOOSE_KEEP_MS = 60 * 60 * 1000L
        private val NAME = Regex("[sr][0-9]{1,20}[.]webp")

        private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

        fun line(s: MynaSticker): String {
            val k = s.klipy
            return (listOf(s.kind.name, s.ref, s.time.toString(), s.title.take(80)) +
                if (k == null) emptyList() else listOf(k.previewUrl, k.stillUrl.orEmpty(), k.previewWidth.toString(), k.previewHeight.toString(),
                    k.gifUrl, k.gifSize.toString(), k.webpUrl.orEmpty())).joinToString("\t") { clean(it) }
        }

        /** Null for a line that is not whole, or whose addresses are not https. */
        fun parse(line: String): MynaSticker? {
            val p = line.split('\t')
            if (p.size < 4) return null
            val kind = MynaSticker.Kind.entries.firstOrNull { it.name == p[0] } ?: return null
            val time = p[2].toLongOrNull() ?: 0L
            if (kind != MynaSticker.Kind.KLIPY) {
                val ok = if (kind == MynaSticker.Kind.FOLDER) p[1].startsWith("content://") else NAME.matches(p[1])
                return if (ok) MynaSticker(kind, p[1], p[3], null, time) else null
            }
            if (p.size < 11) return null
            fun url(i: Int) = MynaGifJson.secure(p[i].ifEmpty { null })
            val item = MynaGifItem(p[1], p[3], url(4) ?: return null, url(5), p[6].toIntOrNull() ?: 0, p[7].toIntOrNull() ?: 0,
                url(8) ?: return null, p[9].toLongOrNull() ?: 0L, null, url(10))
            return MynaSticker(kind, p[1], p[3], item, time)
        }
    }
}
