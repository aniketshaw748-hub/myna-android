// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Anonymous usage counts, sent to PostHog (on by default, off in Settings > Anonymous usage stats).
 *
 * What it may send: that the app opened, how often the keyboard was shown (one count a day), how long a
 * dictation took and whether it worked, update and onboarding progress, which switch changed, and crash
 * stack frames. Never what anyone typed or said, no audio, no word lists, no clipboard, no contacts and
 * no exception messages (they can hold text). Every property value goes through [safe]: only numbers,
 * true/false and short code-like names pass, so free text cannot slip into an event by accident.
 *
 * The person is a random install id made here (no ad id, no account). Events wait in a small file and
 * go out in batches on any network, on one low-priority thread: the main thread never waits for this.
 */
object Analytics {
    private const val TAG = "Myna"
    private const val SEND_AT = 20                  // queued events that trigger a send
    private const val QUEUE_MAX = 500               // oldest dropped beyond this (a phone offline for weeks)
    private const val PER_DAY_MAX = 300             // per install: keeps a busy phone far inside the free tier
    private const val OPEN_EVERY_MS = 30 * 60_000L  // "app opened" at most once per half hour
    private val SAFE_TEXT = Regex("^[A-Za-z0-9_.:+\\- ]{0,48}$")

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "myna-analytics").apply { priority = Thread.MIN_PRIORITY } }
    @Volatile private var app: Context? = null
    private var keyboardPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null   // held: Android keeps only a weak one

    private fun store(c: Context) = c.getSharedPreferences("analytics", Context.MODE_PRIVATE)   // not in Auto Backup: a reinstall is a new install
    private fun queueFile(c: Context) = File(c.filesDir, "analytics_queue.jsonl")

    /** Once per process (App.onCreate): crash reports, keyboard switch changes, and the first send. */
    fun start(c: Context, keyboardPrefs: SharedPreferences? = null) {
        if (app != null) return
        app = c.applicationContext
        if (BuildConfig.POSTHOG_KEY.isEmpty()) return       // a build without the key (the public source) sends nothing
        catchCrashes()
        keyboardPrefs?.let { p ->
            keyboardPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
                // Keyboard switches (aim assist, Hinglish, swipe...): only on/off values, by their code name.
                val v = key?.let { runCatching { sp.all[it] }.getOrNull() }
                if (v is Boolean) setting("kb_$key", v)
            }.also { p.registerOnSharedPreferenceChangeListener(it) }
        }
        io.execute { noteNewVersion(); flushNow() }
    }

    fun enabled(c: Context) = Prefs(c).analytics

    /** The Settings switch. Off drops anything not yet sent; nothing else leaves the phone after that. */
    fun setEnabled(c: Context, on: Boolean) {
        Prefs(c).analytics = on
        if (!on) io.execute { queueFile(c).delete() }
    }

    // ---- the events ---------------------------------------------------------------------------------------------

    fun appOpened(c: Context) {
        val s = store(c); val now = System.currentTimeMillis()
        if (now - s.getLong("last_open", 0) < OPEN_EVERY_MS) return
        s.edit().putLong("last_open", now).apply()
        track("app_opened", flush = true)
    }

    /** Counted, not sent each time: yesterday's count goes out as one event the first time today. */
    fun keyboardShown(c: Context) {
        val c2 = c.applicationContext
        io.execute {
            val s = store(c2); val today = day()
            val was = s.getString("kb_day", null)
            if (was != null && was != today) {
                val n = s.getInt("kb_count", 0)
                if (n > 0) enqueue(c2, "keyboard_shown_daily", mapOf("count" to n, "day" to was))
                s.edit().putString("kb_day", today).putInt("kb_count", 1).apply()
            } else s.edit().putString("kb_day", today).putInt("kb_count", s.getInt("kb_count", 0) + 1).apply()
        }
    }

    /**
     * One dictation ended. [talkMs] = how long the mic was open, [engineMs] = time spent in the speech model,
     * [waitMs] = from the stop tap to the text. [result] is ok / empty / cancelled / error, [error] a code.
     */
    fun dictation(c: Context, talkMs: Long, engineMs: Long, waitMs: Long, polishMs: Long, result: String, error: String? = null) {
        track("dictation_finished", mapOf(
            "duration_bucket" to bucket(talkMs),
            "talk_s" to (talkMs / 100) / 10.0,
            "transcribe_ms" to engineMs,
            "wait_ms" to waitMs,
            "polish_ms" to polishMs,
            "realtime_factor" to if (talkMs > 0) Math.round(engineMs * 100.0 / talkMs) / 100.0 else null,
            "model" to Updater.modelLabel(c, Updater.modelVersion(c)),
            "model_version" to Updater.modelVersion(c),
            "success" to (result == "ok"),
            "result" to result,
            "error_type" to error,
        ))
    }

    fun updateDownloaded(kind: String, version: Int) = track("update_downloaded", mapOf("kind" to kind, "version" to version))
    fun updateInstalled(kind: String, version: Int, from: Int? = null) =
        track("update_installed", mapOf("kind" to kind, "version" to version, "from_version" to from), flush = true)
    fun updateFailed(kind: String, stage: String, e: Throwable? = null, status: Int? = null) =
        track("update_failed", mapOf("kind" to kind, "stage" to stage, "error_type" to e?.javaClass?.simpleName, "status" to status))

    fun onboardingStep(step: String) = track("onboarding_step", mapOf("step" to step))

    fun setting(name: String, value: Any) = track("setting_changed", mapOf("setting" to name, "value" to value))

    // ---- plumbing -----------------------------------------------------------------------------------------------

    fun track(event: String, props: Map<String, Any?> = emptyMap(), flush: Boolean = false) {
        val c = app ?: return
        if (BuildConfig.POSTHOG_KEY.isEmpty()) return
        io.execute { if (enqueue(c, event, props) || flush) flushNow() }
    }

    /** Hourly from [UpdateJob], so counts from a phone that never opens the app still arrive. */
    fun flush() { if (app != null) io.execute { flushNow() } }

    /** Adds one event to the queue file. Returns true when enough are waiting to send. Runs on [io] (or in a crash). */
    private fun enqueue(c: Context, event: String, props: Map<String, Any?>): Boolean {
        if (!enabled(c)) return false
        val s = store(c); val today = day()
        val sentToday = if (s.getString("cap_day", null) == today) s.getInt("cap_n", 0) else 0
        if (sentToday >= PER_DAY_MAX && event != "\$exception") return false
        s.edit().putString("cap_day", today).putInt("cap_n", sentToday + 1).apply()
        val p = JSONObject()
        for ((k, v) in props) {
            if (k == "\$exception_list" && v is JSONArray) p.put(k, v)   // built by crashProps from code locations only
            else safe(v)?.let { p.put(k, it) }
        }
        common(c, p)
        val line = JSONObject().put("event", event).put("properties", p).put("timestamp", iso(System.currentTimeMillis()))
        val f = queueFile(c)
        f.appendText(line.toString() + "\n")
        return f.length() > 0 && lines(f).size >= SEND_AT
    }

    /** Numbers and true/false pass; text only if it is a short code-like name (a setting key, a model name). */
    private fun safe(v: Any?): Any? = when (v) {
        null -> null
        is Boolean, is Int, is Long -> v
        is Float, is Double -> (v as Number).toDouble().takeIf { it.isFinite() }
        is String -> v.takeIf { SAFE_TEXT.matches(it) }
        else -> null
    }

    private fun common(c: Context, p: JSONObject) {
        p.put("distinct_id", installId(c))
        p.put("\$process_person_profile", false)      // events only: no person profiles are built
        p.put("\$lib", "myna-android")
        p.put("platform", "phone")
        p.put("os", "android")
        p.put("os_version", Build.VERSION.SDK_INT)
        p.put("device_model", Build.MODEL.take(40).filter { it.isLetterOrDigit() || it in " _-" })
        p.put("app_version", BuildConfig.VERSION_NAME)
        p.put("app_build", BuildConfig.VERSION_CODE)
    }

    private fun installId(c: Context): String {
        val s = store(c)
        return s.getString("install_id", null) ?: UUID.randomUUID().toString().also { s.edit().putString("install_id", it).apply() }
    }

    /** Sends what is queued, 100 at a time; whatever fails stays for the next try. Runs on [io] only. */
    private fun flushNow() {
        val c = app ?: return
        val f = queueFile(c)
        if (!enabled(c)) { f.delete(); return }
        var all = lines(f)
        if (all.size > QUEUE_MAX) { all = all.takeLast(QUEUE_MAX); f.writeText(all.joinToString("\n", postfix = "\n")) }
        while (all.isNotEmpty()) {
            val chunk = all.take(100)
            val batch = JSONArray().apply { chunk.forEach { l -> runCatching { put(JSONObject(l)) } } }
            if (!post(JSONObject().put("api_key", BuildConfig.POSTHOG_KEY).put("batch", batch))) return
            all = all.drop(chunk.size)
            if (all.isEmpty()) f.delete() else f.writeText(all.joinToString("\n", postfix = "\n"))
        }
    }

    private fun post(body: JSONObject): Boolean = try {
        val conn = URL(BuildConfig.POSTHOG_HOST.trimEnd('/') + "/batch/").openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000; conn.readTimeout = 15_000
        conn.requestMethod = "POST"; conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val ok = conn.responseCode in 200..299
        conn.disconnect()
        if (!ok) Log.w(TAG, "analytics send: HTTP ${conn.responseCode}")
        ok
    } catch (e: Exception) { false }                  // offline: try again later

    private fun lines(f: File): List<String> = if (!f.exists()) emptyList() else f.readLines().filter { it.isNotBlank() }

    /** The app came back newer than last time: the update installed. */
    private fun noteNewVersion() {
        val c = app ?: return
        val s = store(c)
        val last = s.getInt("last_build", 0)
        if (last == BuildConfig.VERSION_CODE) return
        s.edit().putInt("last_build", BuildConfig.VERSION_CODE).apply()
        if (last == 0) { if (enabled(c)) enqueue(c, "app_installed", emptyMap()) }
        else if (enabled(c)) enqueue(c, "update_installed", mapOf("kind" to "app", "version" to BuildConfig.VERSION_CODE, "from_version" to last))
    }

    // ---- crashes ------------------------------------------------------------------------------------------------

    /** On a crash: the exception's type and stack frames (code locations only, never its message), sent next start. */
    private fun catchCrashes() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { app?.let { c -> if (enabled(c)) enqueue(c, "\$exception", crashProps(e, t)) } }
            before?.uncaughtException(t, e)
        }
    }

    private fun crashProps(e: Throwable, t: Thread): Map<String, Any?> {
        val list = JSONArray()
        var x: Throwable? = e; var depth = 0
        while (x != null && depth < 4) {
            val frames = JSONArray()
            x.stackTrace.take(40).reversed().forEach { f ->       // PostHog wants the innermost frame last
                val frame = JSONObject().put("platform", "java").put("function", f.methodName).put("module", f.className)
                    .put("filename", f.fileName ?: "")
                    .put("in_app", f.className.startsWith("com.aniket.") || f.className.startsWith("helium314."))
                if (f.lineNumber >= 0) frame.put("lineno", f.lineNumber)   // native methods say -2; PostHog rejects negatives
                frames.put(frame)
            }
            list.put(JSONObject().put("type", x.javaClass.name).put("value", "")
                .put("mechanism", JSONObject().put("type", "uncaught").put("handled", false).put("synthetic", false))
                .put("stacktrace", JSONObject().put("type", "raw").put("frames", frames)))
            x = x.cause?.takeIf { it !== x }; depth++
        }
        return mapOf("\$exception_list" to list, "thread" to (if (t.name == "main") "main" else "background"),
            "exception_type" to e.javaClass.simpleName)
    }

    private fun bucket(ms: Long) = when {
        ms < 5_000 -> "0-5s"
        ms < 15_000 -> "5-15s"
        ms < 30_000 -> "15-30s"
        ms < 60_000 -> "30-60s"
        ms < 120_000 -> "1-2m"
        else -> "2m+"
    }

    private fun day() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    private fun iso(ms: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))
}
