// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import java.io.File
import java.security.MessageDigest

/**
 * Myna: the GIF previews' bytes, in memory and in a small folder under `cacheDir/gif/previews` (Android clears it with
 * the app's cache; caches are never in backups). Both are bounded by bytes, oldest out first; the bound logic is pure
 * and unit tested ([MynaGifCacheTest]). Thread-safe.
 */
class MynaGifCache(private val dir: File?, private val memoryBytes: Long = MEMORY_BYTES, private val diskBytes: Long = DISK_BYTES) {
    private val memory = BoundedBytes(memoryBytes)
    @Volatile private var puts = 0

    fun get(url: String): ByteArray? {
        memory.get(url)?.let { return it }
        val f = file(url) ?: return null
        if (!f.isFile) return null
        return runCatching { f.readBytes() }.getOrNull()?.also {
            f.setLastModified(System.currentTimeMillis()) // used: kept longer
            memory.put(url, it)
        }
    }

    fun put(url: String, bytes: ByteArray) {
        if (bytes.size > MAX_ITEM_BYTES) return
        memory.put(url, bytes)
        val f = file(url) ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            if (++puts % TRIM_EVERY == 0) trimDisk() // a listing of the folder per few downloads, not per download
        }
    }

    /** The file that holds [url]'s preview on disk (it may not exist). */
    fun file(url: String): File? = dir?.let { File(it, key(url)) }

    fun clearMemory() = memory.clear()

    fun clearAll() {
        memory.clear()
        dir?.listFiles()?.forEach { it.delete() }
    }

    private fun trimDisk() {
        val d = dir ?: return
        val files = d.listFiles()?.filter { it.isFile } ?: return
        val entries = files.map { Entry(it.name, it.length(), it.lastModified()) }
        val drop = toDelete(entries, diskBytes).toSet()
        files.filter { it.name in drop }.forEach { it.delete() }
    }

    data class Entry(val name: String, val size: Long, val lastUsed: Long)

    /** In-memory bytes by URL, at most [maxBytes] in all, least recently used out first. */
    class BoundedBytes(private val maxBytes: Long) {
        private val map = LinkedHashMap<String, ByteArray>(32, 0.75f, true)
        var size = 0L
            private set

        @Synchronized fun get(key: String): ByteArray? = map[key]

        @Synchronized fun put(key: String, value: ByteArray) {
            if (value.size > maxBytes) return
            map.remove(key)?.let { size -= it.size }
            map[key] = value
            size += value.size
            val it = map.entries.iterator()
            while (size > maxBytes && it.hasNext()) {
                val e = it.next()
                if (e.key == key) continue
                size -= e.value.size
                it.remove()
            }
        }

        @Synchronized fun count() = map.size
        @Synchronized fun clear() { map.clear(); size = 0 }
    }

    companion object {
        const val MEMORY_BYTES = 8L * 1024 * 1024
        const val DISK_BYTES = 20L * 1024 * 1024
        /** A "preview" bigger than this is not kept (a service sent a full GIF as preview). */
        const val MAX_ITEM_BYTES = 1_500_000
        private const val TRIM_EVERY = 8

        /** The files to delete so the rest fits in [maxBytes]: the least recently used first. Pure. */
        fun toDelete(entries: List<Entry>, maxBytes: Long): List<String> {
            var total = entries.sumOf { it.size }
            if (total <= maxBytes) return emptyList()
            val out = ArrayList<String>()
            for (e in entries.sortedBy { it.lastUsed }) {
                if (total <= maxBytes) break
                out.add(e.name)
                total -= e.size
            }
            return out
        }

        /** A file name for a URL: a hash, so nothing of the URL shows on disk. */
        fun key(url: String): String =
            MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
    }
}
