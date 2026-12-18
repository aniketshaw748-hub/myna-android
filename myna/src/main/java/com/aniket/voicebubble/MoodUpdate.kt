// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * A newer mood model ([Mood]) over the air, the same way [Updater] fetches the polish model.
 *
 * DORMANT (2026-12-18): nothing is published for it yet, so [ENABLED] is false and [Updater] skips it. To turn it on,
 * publish the files and these manifest keys, then set [ENABLED] (unit tested in MoodUpdateTest):
 *
 *     "mood_version": 2,
 *     "mood_files": { "meme_mood_e5s_w8.npz": {"file": "mood/v2/meme_mood_e5s_w8.npz", "sha256": "..."},
 *                     "tokenizer.json": {...}, "config.json": {...}, "class_phrases.json": {...},
 *                     "sensitive_guard.txt": {...} }
 *
 * Only a version newer than the one bundled in the app ([Mood.BUNDLED_VERSION]) and the one downloaded before is
 * fetched, and only a complete set (every file in [REQUIRED] plus one `.npz`) is installed. Files go to
 * `files/mood-v<version>/`, each checked by SHA-256 by [Updater]'s download; older downloaded versions are deleted.
 */
object MoodUpdate {
    private const val TAG = "VoiceBubble"

    /** Off until the owner publishes a mood model (see the class comment). */
    const val ENABLED = false

    val REQUIRED = setOf("tokenizer.json", "config.json", "class_phrases.json", "sensitive_guard.txt")

    data class FileSpec(val name: String, val path: String, val sha256: String)
    data class Plan(val version: Int, val files: List<FileSpec>)

    private fun prefs(c: Context) = c.getSharedPreferences("updates", Context.MODE_PRIVATE)

    fun downloadedVersion(c: Context) = prefs(c).getInt("mood_version", 0)

    /** The downloaded model's folder, if one newer than the bundled model is complete on the phone. */
    fun downloadedDir(c: Context): File? {
        if (downloadedVersion(c) <= Mood.BUNDLED_VERSION) return null
        val dir = prefs(c).getString("mood_path", null)?.let(::File) ?: return null
        val names = dir.list()?.toSet() ?: return null
        return dir.takeIf { names.containsAll(REQUIRED) && names.any { it.endsWith(".npz") } }
    }

    /** What to fetch for [manifest], or null: nothing newer than [installed] and the bundled model, or a partial set. */
    fun plan(manifest: JSONObject, installed: Int): Plan? {
        val files = manifest.optJSONObject("mood_files") ?: return null
        val live = manifest.optInt("mood_version", 0)
        if (live <= maxOf(installed, Mood.BUNDLED_VERSION)) return null
        val specs = files.keys().asSequence().mapNotNull { name ->
            val f = files.optJSONObject(name) ?: return@mapNotNull null
            val path = f.optString("file")
            val sha = f.optString("sha256")
            // a name with a folder in it, or no checksum, is refused (nothing unchecked lands in files/)
            if (path.isEmpty() || sha.length != 64 || '/' in name || '\\' in name || name.startsWith(".")) null
            else FileSpec(name, path, sha)
        }.toList()
        val names = specs.map { it.name }.toSet()
        if (!names.containsAll(REQUIRED) || names.none { it.endsWith(".npz") } || specs.size != files.length()) return null
        return Plan(live, specs)
    }

    /**
     * Fetches [plan] with [download] (Updater's resumable, SHA-256-checked download: path on the server, target file,
     * sha256) and switches to it.
     */
    fun install(c: Context, plan: Plan, download: (String, File, String) -> Unit) {
        val dir = File(c.filesDir, "mood-v${plan.version}").apply { mkdirs() }
        for (f in plan.files) {
            val target = File(dir, f.name)
            if (target.exists() && Mood.sha256(target) == f.sha256) continue // arrived in an earlier, interrupted run
            download(f.path, target, f.sha256)
        }
        prefs(c).edit().putString("mood_path", dir.path).putInt("mood_version", plan.version).apply()
        Mood.close() // the next use loads the new one
        // older downloads (the bundled copy, mood-v<BUNDLED_VERSION>, stays as the fallback)
        c.filesDir.listFiles { x -> x.isDirectory && x.name.startsWith("mood-v") && x != dir && x.name != Mood.ASSET_DIR }
            ?.forEach { it.deleteRecursively() }
        Log.i(TAG, "mood model v${plan.version} installed")
    }
}
