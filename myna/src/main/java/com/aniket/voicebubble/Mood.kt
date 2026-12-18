// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.util.Log
import java.io.File
import java.security.MessageDigest

/**
 * The keyboard's mood model (meme-intel, `design/gboard-parity/meme-intel/ship/MODEL_CARD.md`): a fine-tuned
 * multilingual e5-small that reads one chat message (English or Hinglish in Latin letters) on the phone and gives 10
 * mood probabilities and p(a reaction meme is welcome). Run by the native library built from `myna/polish`
 * (`src/mood/`, int8 weights kept int8 in memory, about 30 MB). Nothing leaves the phone.
 *
 * Files: bundled with the app in `assets/mood-v1/` ([FILES], checked by size and SHA-256) and copied once, at the
 * first use, to `files/mood-v1/` (a check and an atomic rename, so a half copy is never loaded). A newer model from
 * the update server ([MoodUpdate], not published yet) would be used instead once it is there.
 *
 * All calls block: the keyboard calls them on its one mood thread (MynaMood), never on the typing thread.
 */
object Mood {
    private const val TAG = "VoiceBubble"

    /** The bundled model's version (its folder is `mood-v<version>`). A downloaded one counts if it is newer. */
    const val BUNDLED_VERSION = 1
    const val ASSET_DIR = "mood-v$BUNDLED_VERSION"

    /** The bundled files: name to (bytes, SHA-256). The same numbers are in the model card. */
    val FILES: Map<String, Pair<Long, String>> = linkedMapOf(
        "meme_mood_e5s_w8.npz" to (28_137_544L to "6b51c300d2a1ac9e3e02e1c54d068c37a1f5ce692bbf9bc15caa71e0166c33e1"),
        "tokenizer.json" to (843_574L to "18f690773cfd2f19b411d8148ec496c00b1df32f09a5642f0914acb5dc89d162"),
        "config.json" to (1_022L to "a262c9923dc0e43310a4bb90ed78166806403294555b6874e8be73eaee7fb6b2"),
        "class_phrases.json" to (839L to "c3c0f4403a930db85c6ed4756b7e70119f2bef9f9c595bb4f8fb2f022835f2f7"),
        "sensitive_guard.txt" to (1_006L to "f44b152d2c12c543ff10a913ce78b15612571d19afb4d41c94a9ba2b023c1242"),
    )

    private val hasLibrary by lazy {
        runCatching { System.loadLibrary("mynapolish") }
            .onFailure { Log.w(TAG, "no mood library in this build: ${it.message}") }.isSuccess
    }

    private external fun nativeLoad(dir: String, wide: Boolean): Long
    private external fun nativeRead(handle: Long, text: String): FloatArray?
    private external fun nativeFree(handle: Long)

    private val lock = Object()
    private var handle = 0L
    private var loadedDir: String? = null
    @Volatile var lastLoadMs = 0L; private set

    /** The model can run here: its files are in the app (or downloaded) and the native library is in the build. */
    fun installed(c: Context): Boolean = hasLibrary && (MoodUpdate.downloadedDir(c) != null || bundled(c))

    /** The model is in memory now. */
    val loaded: Boolean get() = handle != 0L

    private fun bundled(c: Context): Boolean =
        runCatching { c.assets.list(ASSET_DIR)?.toSet()?.containsAll(FILES.keys) == true }.getOrDefault(false)

    /** Loads the model if needed (a fraction of a second the first time, plus a one-time copy of the files). */
    fun open(c: Context): Boolean = synchronized(lock) {
        if (!hasLibrary) return false
        val dir = (MoodUpdate.downloadedDir(c) ?: installBundled(c))?.path ?: return false
        if (handle != 0L && loadedDir == dir) return true
        if (handle != 0L) { nativeFree(handle); handle = 0L }
        val t0 = System.currentTimeMillis()
        handle = nativeLoad(dir, false)
        lastLoadMs = System.currentTimeMillis() - t0
        loadedDir = if (handle != 0L) dir else null
        Log.i(TAG, "mood model open ${handle != 0L} in $lastLoadMs ms")
        handle != 0L
    }

    /**
     * 11 numbers for [text]: the 10 mood probabilities (sarcastic, joking, annoyed, sad, affectionate, celebrating,
     * grateful, shocked, awkward, neutral) and p(meme welcome); null when the model is not loaded. Never logged.
     */
    fun read(text: String): FloatArray? = synchronized(lock) {
        if (handle == 0L) null else nativeRead(handle, text)?.takeIf { it.size == 11 }
    }

    fun close() = synchronized(lock) {
        if (handle != 0L) { nativeFree(handle); handle = 0L; loadedDir = null; Log.i(TAG, "mood model unloaded") }
    }

    /** A small text file of the model in use ([FILES], e.g. the sensitive-topic guard list): downloaded, else bundled. */
    fun text(c: Context, name: String): String? = runCatching {
        MoodUpdate.downloadedDir(c)?.let { File(it, name) }?.takeIf { it.exists() }?.readText()
            ?: c.assets.open("$ASSET_DIR/$name").use { String(it.readBytes()) }
    }.getOrNull()

    /** The bundled files, copied to `files/mood-v1` once (checked, then renamed into place); null if not bundled. */
    private fun installBundled(c: Context): File? {
        val dir = File(c.filesDir, ASSET_DIR)
        if (File(dir, OK_MARKER).exists() && FILES.all { (name, v) -> File(dir, name).length() == v.first }) return dir
        if (!bundled(c)) return null
        val part = File(c.filesDir, "$ASSET_DIR.part")
        part.deleteRecursively()
        part.mkdirs()
        try {
            for ((name, v) in FILES) {
                val target = File(part, name)
                c.assets.open("$ASSET_DIR/$name").use { input -> target.outputStream().use { input.copyTo(it, 1 shl 16) } }
                if (target.length() != v.first || sha256(target) != v.second) throw IllegalStateException("$name is damaged")
            }
            File(part, OK_MARKER).writeText("$BUNDLED_VERSION\n")
            dir.deleteRecursively()
            if (!part.renameTo(dir)) throw IllegalStateException("could not move the mood model into place")
            Log.i(TAG, "mood model v$BUNDLED_VERSION installed from the app")
            return dir
        } catch (e: Exception) {
            Log.w(TAG, "mood model not installed: ${e.message}")
            part.deleteRecursively()
            return null
        }
    }

    private const val OK_MARKER = ".ok"

    internal fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val r = s.read(b); if (r < 0) break; md.update(b, 0, r) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
