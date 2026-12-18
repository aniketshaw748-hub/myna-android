// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Over-the-air updates from the private Hugging Face repo.
 * manifest.json says which speech model, polish model and app version are live; this downloads
 * anything newer (resumable, checked by SHA-256) and swaps it in.
 */
object Updater {
    private const val TAG = "VoiceBubble"
    private const val CHECK_EVERY_MS = 60 * 60 * 1000L
    private const val BASE = "https://huggingface.co/${BuildConfig.HF_REPO}/resolve/main/"

    enum class Phase { IDLE, CHECKING, DOWNLOADING_MODEL, DOWNLOADING_APP, ERROR }

    data class State(
        val phase: Phase = Phase.IDLE,
        val progress: Float = 0f,
        val message: String = "",
        val liveModelVersion: Int = 0,
        val liveModelName: String = "",           // what people see for the live model ("Myna 4.4"); "" = not given
        val liveAppVersion: Int = 0,
    )

    @Volatile var state = State(); private set
    private val listeners = mutableSetOf<(State) -> Unit>()
    @Volatile private var busy = false

    fun listen(l: (State) -> Unit) = synchronized(listeners) { listeners += l }
    fun unlisten(l: (State) -> Unit) = synchronized(listeners) { listeners -= l }
    private fun set(s: State) { state = s; synchronized(listeners) { listeners.toList() }.forEach { it(s) } }

    private fun prefs(c: Context) = c.getSharedPreferences("updates", Context.MODE_PRIVATE)

    /** The model file in use, or null before the first download finishes. */
    fun modelFile(c: Context): File? =
        prefs(c).getString("model_path", null)?.let(::File)?.takeIf { it.exists() }

    fun modelVersion(c: Context) = prefs(c).getInt("model_version", 0)

    /**
     * The name people see for model [version] ("Myna 4.4"), the same one Myna for desktop shows. The manifest's
     * model_names says it (remembered from the last check); before a manifest had names the known ones are below;
     * anything else is shown as "Myna <version>" like before. [version] 0 = no model yet: just "Myna".
     */
    fun modelLabel(c: Context, version: Int): String {
        if (version <= 0) return "Myna"
        val saved = runCatching { JSONObject(prefs(c).getString("model_names", "{}")!!).optString(version.toString()) }.getOrNull()
        return saved?.takeIf { it.isNotBlank() } ?: KNOWN_MODEL_NAMES[version] ?: "Myna $version"
    }

    /** Model versions published before the manifest carried their names (publish.py names every new one). */
    private val KNOWN_MODEL_NAMES = mapOf(4 to "Myna 4", 5 to "Myna 4.1", 6 to "Myna 4.4")

    /** The folder with the polish model's files ([Polish]), or null before they are downloaded. */
    fun polishDir(c: Context): File? =
        prefs(c).getString("polish_path", null)?.let(::File)?.takeIf { File(it, "polish.bin").exists() }

    fun polishVersion(c: Context) = prefs(c).getInt("polish_version", 0)

    /** A downloaded, checked APK that is newer than this app, ready to install. */
    fun pendingApk(c: Context): File? {
        val p = prefs(c)
        val code = p.getInt("apk_code", 0)
        val f = File(c.cacheDir, "update.apk")
        return if (code > BuildConfig.VERSION_CODE && f.exists()) f else null
    }

    /** The user asked for the speech model (setup's Download): from now on it downloads by itself, see [run]. */
    fun wantModel(c: Context) = prefs(c).edit().putBoolean("model_wanted", true).apply()

    /** The user asked for the speech model, or has one. */
    fun modelWanted(c: Context) = modelFile(c) != null || prefs(c).getBoolean("model_wanted", false)

    private fun isOnline(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    fun isUnmetered(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Called often (app open, the keyboard showing, bubble events); only actually checks once an hour. */
    fun maybeCheck(c: Context) {
        val last = prefs(c).getLong("last_check", 0)
        if (System.currentTimeMillis() - last < CHECK_EVERY_MS) return
        run(c, force = false)
    }

    /**
     * Makes Android wake Myna about once an hour, on any network and after a restart too, to look for
     * an update ([UpdateJob]). Safe to call at every start: an existing schedule is left alone.
     */
    fun schedule(c: Context) {
        val jobs = c.getSystemService(JobScheduler::class.java) ?: return
        if (jobs.getPendingJob(UpdateJob.ID) != null) return
        val job = JobInfo.Builder(UpdateJob.ID, ComponentName(c, UpdateJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(CHECK_EVERY_MS)
            .setPersisted(true)
            .build()
        runCatching { jobs.schedule(job) }.onFailure { Log.w(TAG, "could not schedule update checks: ${it.message}") }
    }

    /**
     * Check the manifest and download whatever is newer, on a background thread; [done] runs when it is over.
     * App updates (a few MB) come down on any network. A new speech model is hundreds of MB, so on mobile
     * data it waits for Wi-Fi unless the user allowed it in Settings or tapped a button ([force]).
     */
    fun run(c: Context, force: Boolean, done: () -> Unit = {}) {
        if (busy) { done(); return }
        busy = true
        val app = c.applicationContext
        Thread({
            var kind = "manifest"                   // what was being fetched, for the failure count
            try {
                set(state.copy(phase = Phase.CHECKING, message = "Checking for updates…"))
                val m = JSONObject(String(fetchBytes(BASE + "manifest.json")))
                prefs(app).edit().putLong("last_check", System.currentTimeMillis()).apply()
                val liveModel = m.optInt("model_version", 0)
                val liveApp = m.optInt("app_version_code", 0)
                m.optJSONObject("model_names")?.let { prefs(app).edit().putString("model_names", it.toString()).apply() }
                val liveName = m.optString("model_name").ifBlank { modelLabel(app, liveModel) }
                set(state.copy(liveModelVersion = liveModel, liveModelName = liveName, liveAppVersion = liveApp))

                val bigDownloadOk = force || isUnmetered(app) || Prefs(app).modelOnMobileData
                // The first model waits for the user's tap on Download in setup ([wantModel]); updates to it don't.
                val wanted = force || modelFile(app) != null || prefs(app).getBoolean("model_wanted", false)
                if (force) wantModel(app)
                if ((liveModel > modelVersion(app) || modelFile(app) == null) && bigDownloadOk && wanted) {
                    kind = "model"
                    val fromModel = modelVersion(app).takeIf { it > 0 }
                    val target = File(app.filesDir, "model-v$liveModel.gguf")
                    download(m.getString("model_file"), target, m.optString("model_sha256"), Phase.DOWNLOADING_MODEL,
                        "Downloading $liveName")
                    val old = modelFile(app)
                    prefs(app).edit().putString("model_path", target.path).putInt("model_version", liveModel).apply()
                    if (old != null && old != target) { Engine.close(); old.delete() }
                    Log.i(TAG, "model v$liveModel installed")
                    Analytics.updateDownloaded("model", liveModel)
                    Analytics.updateInstalled("model", liveModel, from = fromModel)
                }
                if (liveApp > BuildConfig.VERSION_CODE && m.has("apk_file")) {
                    kind = "app"
                    val target = File(app.cacheDir, "update.apk")
                    download(m.getString("apk_file"), target, m.optString("apk_sha256"), Phase.DOWNLOADING_APP,
                        "Downloading app update")
                    prefs(app).edit().putInt("apk_code", liveApp).apply()
                    Analytics.updateDownloaded("app", liveApp)   // "installed" is counted when the new version first starts
                    InstallReceiver.installQuietly(app)   // silent self-update; falls back to the notification
                }
                // The polish model (punctuation and paragraphs): 63 MB, so the same rule as the speech model.
                // polish_drop_* (polish-3, which also leaves out false starts, 12 outputs) is read from app 27 on;
                // older apps read polish_version / polish_files, because the newer model does not load in their code.
                val drop = m.optJSONObject("polish_drop_files")
                val livePolish = if (drop != null) m.optInt("polish_drop_version", 0) else m.optInt("polish_version", 0)
                val files = drop ?: m.optJSONObject("polish_files")
                if (files != null && (livePolish > polishVersion(app) || polishDir(app) == null) && bigDownloadOk && wanted) {
                    kind = "polish"
                    val dir = File(app.filesDir, "polish-v$livePolish").apply { mkdirs() }
                    for (name in files.keys()) {
                        val f = files.getJSONObject(name)
                        val target = File(dir, name)
                        val sha = f.optString("sha256")
                        // A file that arrived in an earlier, interrupted run is not fetched again.
                        if (target.exists() && sha.isNotEmpty() && sha256(target) == sha) continue
                        download(f.getString("file"), target, sha, Phase.DOWNLOADING_MODEL, "Downloading punctuation model")
                    }
                    prefs(app).edit().putString("polish_path", dir.path).putInt("polish_version", livePolish).apply()
                    // Older versions, and folders an interrupted download of one left behind.
                    val stale = app.filesDir.listFiles { x -> x.isDirectory && x.name.startsWith("polish-v") && x != dir }
                    if (!stale.isNullOrEmpty()) { Polish.close(); stale.forEach { it.deleteRecursively() } }
                    Log.i(TAG, "polish v$livePolish installed")
                    Analytics.updateInstalled("polish", livePolish)
                }
                // The keyboard's mood model (29 MB, bundled in the app). DORMANT until the owner publishes one:
                // MoodUpdate.ENABLED is false and the manifest has no mood_version / mood_files yet (see MoodUpdate).
                if (MoodUpdate.ENABLED && bigDownloadOk) {
                    MoodUpdate.plan(m, MoodUpdate.downloadedVersion(app))?.let { plan ->
                        kind = "mood"
                        MoodUpdate.install(app, plan) { path, target, sha ->
                            download(path, target, sha, Phase.DOWNLOADING_MODEL, "Downloading mood model")
                        }
                    }
                }
                set(state.copy(phase = Phase.IDLE, progress = 0f, message = ""))
            } catch (e: Exception) {
                Log.e(TAG, "update failed", e)
                if (kind != "manifest" || isOnline(app)) Analytics.updateFailed(kind, "download", e)   // offline checks are not failures
                set(state.copy(phase = Phase.ERROR, message = e.message ?: "Update failed"))
            } finally {
                busy = false
                done()
            }
        }, "vb-update").start()
    }

    private fun download(path: String, target: File, sha: String, phase: Phase, label: String) {
        val part = File(target.path + ".part")
        var have = if (part.exists()) part.length() else 0L
        val conn = open(BASE + path, rangeFrom = have)
        val code = conn.responseCode
        // 416 with a part on disk: the part already holds the whole file (the app was stopped between the
        // last byte and the rename), so there is nothing left to ask for. The checksum below settles it.
        val complete = code == 416 && have > 0
        if (code == 200) have = 0L else if (code != 206 && !complete) throw IllegalStateException("Download failed ($code)")
        val total = have + conn.contentLengthLong.coerceAtLeast(0)
        if (complete) conn.disconnect() else conn.inputStream.use { input ->
            FileOutputStream(part, have > 0).use { out ->
                val buf = ByteArray(1 shl 16)
                var done = have
                var lastPost = 0L
                while (true) {
                    val r = input.read(buf); if (r < 0) break
                    out.write(buf, 0, r); done += r
                    val now = System.currentTimeMillis()
                    if (now - lastPost > 300) {
                        lastPost = now
                        val mb = "%.0f / %.0f MB".format(done / 1e6, total / 1e6)
                        set(state.copy(phase = phase, progress = if (total > 0) done.toFloat() / total else 0f,
                            message = "$label · $mb"))
                    }
                }
            }
        }
        set(state.copy(phase = phase, progress = 1f, message = "$label · checking file"))
        if (sha.isNotEmpty() && sha256(part) != sha) { part.delete(); throw IllegalStateException("Downloaded file was damaged; will retry") }
        target.delete()
        if (!part.renameTo(target)) throw IllegalStateException("Couldn't save the download")
    }

    private fun fetchBytes(url: String): ByteArray {
        val conn = open(url, 0)
        if (conn.responseCode != 200) throw IllegalStateException("Update server said ${conn.responseCode}")
        return conn.inputStream.use { it.readBytes() }
    }

    /** GET with the token on huggingface.co only; follows redirects to the file CDN by hand. */
    private fun open(start: String, rangeFrom: Long): HttpURLConnection {
        var url = URL(start)
        repeat(6) {
            val c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            // The update repo is public since app 8; a token is only sent by builds that still carry one.
            if (BuildConfig.HF_READ_TOKEN.isNotEmpty() && url.host.endsWith("huggingface.co")) c.setRequestProperty("Authorization", "Bearer ${BuildConfig.HF_READ_TOKEN}")
            if (rangeFrom > 0) c.setRequestProperty("Range", "bytes=$rangeFrom-")
            if (c.responseCode in 300..399) {
                url = URL(url, c.getHeaderField("Location")); c.disconnect()
            } else return c
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val r = s.read(b); if (r < 0) break; md.update(b, 0, r) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
