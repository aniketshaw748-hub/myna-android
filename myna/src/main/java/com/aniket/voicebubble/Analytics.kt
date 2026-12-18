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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Anonymous usage counts, sent to PostHog (on by default, off in Settings > Anonymous usage stats).
 *
 * What it may send: that the app opened, how often the keyboard was shown (one count a day), how long a
 * dictation took and whether it worked, update and onboarding progress, which known switch changed, and
 * crash stack frames. Never what anyone typed or said, no audio, no word lists, no clipboard, no contacts,
 * no exception messages and no preference names that came from outside Myna's code. Every property value
 * goes through [safe]: only numbers, true/false and short code-like names pass. Events ask PostHog not to
 * look up a location ($geoip_disable), and the project discards IP addresses.
 *
 * The person is a random install id made here (no ad id, no account). Events wait in a small file and go
 * out in batches on one low-priority thread; every task there catches its own errors, so a full disk or a
 * broken file can never take the keyboard down. A build without the key (the public source) does nothing.
 */
object Analytics {
    private const val TAG = "Myna"
    private const val SEND_AT = 20                  // queued events that trigger a send
    private const val QUEUE_MAX = 500               // oldest dropped beyond this (a phone offline for weeks)
    private const val PER_DAY_MAX = 150             // per install; the org is on PostHog's free plan, which stops at its quota
    private const val CRASH_FILE_MAX = 16_000L      // bytes: one or two crash reports wait for the next start, no more
    private const val PENDING_MAX = 64              // tasks waiting for the worker; more are dropped
    private const val OPEN_EVERY_MS = 30 * 60_000L  // "app opened" at most once per half hour
    private const val KEYBOARD_SAVE_MS = 60_000L    // keyboard counts are kept in memory and saved at most once a minute
    private val SAFE_TEXT = Regex("^[A-Za-z0-9_.:+\\- ]{0,48}$")
    private val KEY: String = BuildConfig.POSTHOG_KEY

    /** The keyboard switches worth counting, by HeliBoard key, with the fixed label sent. Nothing else is ever reported. */
    private val KEYBOARD_SWITCHES = mapOf(
        "auto_cap" to "kb_auto_capitals",
        "auto_correction" to "kb_autocorrect",
        "show_suggestions" to "kb_suggestions",
        "gesture_input" to "kb_swipe_typing",
        "vibrate_on" to "kb_vibrate",
        "sound_on" to "kb_sound",
        "show_number_row" to "kb_number_row",
        "popup_on" to "kb_key_popup",
        "myna_aim_assist" to "kb_aim_assist",
        "myna_bigger_likely_keys" to "kb_bigger_likely_keys",
    )

    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "myna-analytics").apply { priority = Thread.MIN_PRIORITY } }
    private val pending = AtomicInteger()
    @Volatile private var app: Context? = null
    @Volatile private var optedIn = false           // mirrors Prefs.analytics; read without touching storage
    private val generation = AtomicInteger()        // bumped on every switch change: older work stops sending
    @Volatile private var sending: HttpURLConnection? = null
    private val keyboardShows = AtomicInteger()     // not yet saved
    private val keyboardSaveQueued = AtomicBoolean()
    private var queued = 0                          // lines in the queue file (worker thread only)
    private var nextSendAt = 0L                     // after a failed send: wait before trying again (worker only)
    private var runningGen = -1                     // the switch generation of the task now running (worker only)
    private var failures = 0
    private var keyboardPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null   // held: Android keeps only a weak one

    private fun store(c: Context) = c.getSharedPreferences("analytics", Context.MODE_PRIVATE)   // not in Auto Backup: a reinstall is a new install
    private fun queueFile(c: Context) = File(c.filesDir, "analytics_queue.jsonl")
    private fun crashFile(c: Context) = File(c.filesDir, "analytics_crash.jsonl")

    /** Once per process (App.onCreate): crash reports, keyboard switch changes, and the first send. Nothing at all without the key. */
    fun start(c: Context, keyboardPrefs: SharedPreferences? = null) {
        if (KEY.isEmpty() || app != null) return
        if (Build.FINGERPRINT == "robolectric") return     // unit tests run App.onCreate too: they must never send
        val a = c.applicationContext
        app = a
        catchCrashes()
        keyboardPrefs?.let { p ->
            keyboardPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
                val label = KEYBOARD_SWITCHES[key] ?: return@OnSharedPreferenceChangeListener
                runCatching { sp.getBoolean(key, false) }.getOrNull()?.let { setting(label, it) }
            }.also { p.registerOnSharedPreferenceChangeListener(it) }
        }
        submit {
            optedIn = Prefs(a).analytics
            if (!optedIn) { forget(a); return@submit }
            queued = lines(queueFile(a)).size
            adoptCrashes(a)
            noteNewVersion(a)
            flushNow(a)
        }
    }

    /** For the Settings row. */
    fun enabled(c: Context) = Prefs(c).analytics

    /**
     * The Settings switch. Off stops a send in progress, deletes the queue, any waiting crash report and the day's
     * counts; nothing leaves the phone after that. On starts counting from zero.
     */
    fun setEnabled(c: Context, on: Boolean) {
        Prefs(c).analytics = on
        optedIn = on
        generation.incrementAndGet()
        keyboardShows.set(0)
        if (!on) runCatching { sending?.disconnect() }
        val a = c.applicationContext
        // The purge never goes through the bounded queue: it is always accepted, and runs after anything already waiting.
        if (app != null) runCatching { io.execute { guarded { forget(a) } } }
    }

    // ---- the events ---------------------------------------------------------------------------------------------

    fun appOpened() = submit { c ->
        val s = store(c); val now = System.currentTimeMillis()
        if (now - s.getLong("last_open", 0) < OPEN_EVERY_MS) return@submit
        s.edit().putLong("last_open", now).apply()
        enqueue(c, "app_opened", emptyMap())
        flushNow(c)                                 // opening the app is a good moment to send
    }

    /** Counted in memory and saved at most once a minute; yesterday's count goes out as one event the first time today. */
    fun keyboardShown() {
        if (app == null || !optedIn) return
        keyboardShows.incrementAndGet()
        if (!keyboardSaveQueued.compareAndSet(false, true)) return
        runCatching {
            io.schedule({ guarded { c -> keyboardSaveQueued.set(false); saveKeyboardShows(c) } }, KEYBOARD_SAVE_MS, TimeUnit.MILLISECONDS)
        }.onFailure { keyboardSaveQueued.set(false) }
    }

    /**
     * One dictation ended. [talkMs] = how long the mic was open, [engineMs] = time spent in the speech model,
     * [waitMs] = from the stop tap to the text. [result] is ok / empty / cancelled / error, [error] a code.
     */
    fun dictation(c: Context, talkMs: Long, engineMs: Long, waitMs: Long, polishMs: Long, result: String, error: String? = null) {
        if (app == null || !optedIn) return
        submit { a ->                               // the model name is read here, off the caller's thread
            val version = Updater.modelVersion(a)
            val props = mapOf(
                "duration_bucket" to bucket(talkMs),
                "talk_s" to (talkMs / 100) / 10.0,
                "transcribe_ms" to engineMs,
                "wait_ms" to waitMs,
                "polish_ms" to polishMs,
                "realtime_factor" to if (talkMs > 0) Math.round(engineMs * 100.0 / talkMs) / 100.0 else null,
                "model" to Updater.modelLabel(a, version),
                "model_version" to version,
                "success" to (result == "ok"),
                "result" to result,
                "error_type" to error,
            )
            if (enqueue(a, "dictation_finished", props)) flushNow(a)
        }
    }

    fun updateDownloaded(kind: String, version: Int) = track("update_downloaded", mapOf("kind" to kind, "version" to version))
    fun updateInstalled(kind: String, version: Int, from: Int? = null) =
        track("update_installed", mapOf("kind" to kind, "version" to version, "from_version" to from), flush = true)
    fun updateFailed(kind: String, stage: String, e: Throwable? = null, status: Int? = null) =
        track("update_failed", mapOf("kind" to kind, "stage" to stage, "error_type" to e?.javaClass?.simpleName, "status" to status))

    fun onboardingStep(step: String) = track("onboarding_step", mapOf("step" to step))

    /** [name] must be a fixed label written in Myna's code, never a name read from somewhere else. */
    fun setting(name: String, value: Any) = track("setting_changed", mapOf("setting" to name, "value" to value))

    // ---- plumbing -----------------------------------------------------------------------------------------------

    fun track(event: String, props: Map<String, Any?> = emptyMap(), flush: Boolean = false) {
        if (app == null || !optedIn) return
        submit { c -> if (enqueue(c, event, props) || flush) flushNow(c) }
    }

    /** Hourly from [UpdateJob], so counts from a phone that rarely opens the app still arrive. */
    fun flush() = submit { c -> saveKeyboardShows(c); flushNow(c) }

    /** Runs [work] on the analytics thread. Drops it when too much is waiting; never lets an error escape. */
    private fun submit(work: (Context) -> Unit) {
        if (app == null) return
        if (pending.incrementAndGet() > PENDING_MAX) { pending.decrementAndGet(); return }
        val gen = generation.get()                  // work from before a switch change is dropped, even after a quick off/on
        runCatching { io.execute { try { if (generation.get() == gen) { runningGen = gen; guarded(work) } } finally { runningGen = -1; pending.decrementAndGet() } } }
            .onFailure { pending.decrementAndGet() }
    }

    private fun guarded(work: (Context) -> Unit) {
        val c = app ?: return
        try { work(c) } catch (e: Exception) { Log.w(TAG, "analytics: ${e.javaClass.simpleName}") }   // telemetry is dropped, the app goes on
    }

    /** Adds one event to the queue file. Returns true when enough are waiting to send. Worker thread only. */
    private fun enqueue(c: Context, event: String, props: Map<String, Any?>, uncapped: Boolean = false): Boolean {
        if (!optedIn) return false
        val s = store(c); val today = day()
        val sentToday = if (s.getString("cap_day", null) == today) s.getInt("cap_n", 0) else 0
        if (sentToday >= PER_DAY_MAX && !uncapped) return false
        s.edit().putString("cap_day", today).putInt("cap_n", sentToday + 1).apply()
        val line = JSONObject().put("event", event).put("properties", properties(c, props)).put("timestamp", iso(System.currentTimeMillis()))
        queueFile(c).appendText(line.toString() + "\n")
        queued++
        return queued >= SEND_AT
    }

    private fun properties(c: Context, props: Map<String, Any?>): JSONObject {
        val p = JSONObject()
        for ((k, v) in props) {
            if (k == "\$exception_list" && v is JSONArray) p.put(k, v)   // built by crashProps from code locations only
            else safe(v)?.let { p.put(k, it) }
        }
        p.put("distinct_id", installId(c))
        p.put("\$process_person_profile", false)      // events only: no person profiles are built
        p.put("\$geoip_disable", true)                // no location lookup from the IP
        p.put("\$lib", "myna-android")
        p.put("platform", "phone")
        p.put("os", "android")
        p.put("os_version", Build.VERSION.SDK_INT)
        p.put("device_model", Build.MODEL.take(40).filter { it.isLetterOrDigit() || it in " _-" })
        p.put("app_version", BuildConfig.VERSION_NAME)
        p.put("app_build", BuildConfig.VERSION_CODE)
        p.put("build_type", if (BuildConfig.DEBUG) "debug" else "release")   // the dashboard leaves debug builds out
        return p
    }

    /** Numbers and true/false pass; text only if it is a short code-like name (an error code, a model name). */
    private fun safe(v: Any?): Any? = when (v) {
        null -> null
        is Boolean, is Int, is Long -> v
        is Float, is Double -> (v as Number).toDouble().takeIf { it.isFinite() }
        is String -> v.takeIf { SAFE_TEXT.matches(it) }
        else -> null
    }

    private fun installId(c: Context): String {
        val s = store(c)
        return s.getString("install_id", null) ?: UUID.randomUUID().toString().also { s.edit().putString("install_id", it).apply() }
    }

    /** Off: everything waiting is deleted, with the day's counters. Worker thread only. */
    private fun forget(c: Context) {
        queueFile(c).delete(); crashFile(c).delete(); queued = 0
        store(c).edit().remove("kb_day").remove("kb_count").remove("cap_day").remove("cap_n").apply()
        nextSendAt = 0; failures = 0
    }

    private fun saveKeyboardShows(c: Context) {
        val n = keyboardShows.getAndSet(0)
        if (!optedIn) return
        val s = store(c); val today = day()
        val was = s.getString("kb_day", null)
        if (was != null && was != today) {
            val count = s.getInt("kb_count", 0)
            s.edit().putString("kb_day", today).putInt("kb_count", n).apply()
            if (count > 0) enqueue(c, "keyboard_shown_daily", mapOf("count" to count, "day" to was))
        } else if (n > 0) s.edit().putString("kb_day", today).putInt("kb_count", s.getInt("kb_count", 0) + n).apply()
    }

    /**
     * Sends what is queued, 100 at a time; whatever fails stays for later, with a growing wait (1 min up to 1 h).
     * Stops before each batch if the switch was turned off; turning it off also cuts a send in progress.
     */
    private fun flushNow(c: Context) {
        // The generation this task was submitted under, not the current one: after a quick off/on, a task that
        // started before the off must not pick up the new generation and send the old queue before the purge.
        val gen = runningGen
        if (!optedIn || generation.get() != gen) return
        if (System.currentTimeMillis() < nextSendAt) return
        val f = queueFile(c)
        var all = lines(f)
        if (all.size > QUEUE_MAX) { all = all.takeLast(QUEUE_MAX); rewrite(f, all) }
        queued = all.size
        while (all.isNotEmpty()) {
            if (!optedIn || generation.get() != gen) return
            val chunk = all.take(100)
            val batch = JSONArray().apply { chunk.forEach { l -> runCatching { put(JSONObject(l)) } } }
            if (!post(JSONObject().put("api_key", KEY).put("batch", batch), gen)) {
                failures++
                nextSendAt = System.currentTimeMillis() + minOf(60_000L shl minOf(failures - 1, 6), 3_600_000L)
                return
            }
            failures = 0; nextSendAt = 0
            if (!optedIn || generation.get() != gen) { forget(c); return }
            all = all.drop(chunk.size)
            rewrite(f, all); queued = all.size
        }
    }

    private fun rewrite(f: File, all: List<String>) { if (all.isEmpty()) f.delete() else f.writeText(all.joinToString("\n", postfix = "\n")) }

    private fun post(body: JSONObject, gen: Int): Boolean {
        val conn = URL(BuildConfig.POSTHOG_HOST.trimEnd('/') + "/batch/").openConnection() as HttpURLConnection
        sending = conn
        return try {
            if (!optedIn || generation.get() != gen) return false
            conn.connectTimeout = 10_000; conn.readTimeout = 15_000
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            val bytes = body.toString().toByteArray()
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.connect()
            // Switched off while connecting: nothing has been written yet. (Off after this cuts the connection.)
            if (!optedIn || generation.get() != gen) return false
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            if (code !in 200..299) Log.w(TAG, "analytics send: HTTP $code")
            code in 200..299
        } catch (e: Exception) { false }               // offline, or cut off by the switch: try again later
        finally { sending = null; conn.disconnect() }
    }

    private fun lines(f: File): List<String> = if (!f.exists()) emptyList() else f.readLines().filter { it.isNotBlank() }

    /** The app came back newer than last time: the update installed. */
    private fun noteNewVersion(c: Context) {
        val s = store(c)
        val last = s.getInt("last_build", 0)
        if (last == BuildConfig.VERSION_CODE) return
        s.edit().putInt("last_build", BuildConfig.VERSION_CODE).apply()
        if (last == 0) enqueue(c, "app_installed", emptyMap())
        else enqueue(c, "update_installed", mapOf("kind" to "app", "version" to BuildConfig.VERSION_CODE, "from_version" to last))
    }

    // ---- crashes ------------------------------------------------------------------------------------------------

    /**
     * On a crash: one small append to its own file (no reading, no queue rewrite), then HeliBoard's handler.
     * The report is the exception's type and stack frames (code locations only, never its message); it moves
     * into the queue at the next start. The file is capped, so a crash loop cannot grow it.
     */
    private fun catchCrashes() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val c = app
                if (c != null && optedIn) {
                    val f = crashFile(c)
                    if (f.length() < CRASH_FILE_MAX) {
                        val line = JSONObject().put("props", JSONObject(crashProps(e, t).mapValues { it.value ?: JSONObject.NULL }))
                            .put("at", System.currentTimeMillis())
                        f.appendText(line.toString() + "\n")
                    }
                }
            } catch (_: Throwable) {}
            before?.uncaughtException(t, e)
        }
    }

    /** Crash reports from the last run join the queue (they don't count against the daily cap). Worker thread only. */
    private fun adoptCrashes(c: Context) {
        val f = crashFile(c)
        if (!f.exists()) return
        val all = lines(f).take(3)
        f.delete()
        for (l in all) runCatching {
            val o = JSONObject(l)
            val p = o.getJSONObject("props")
            val props = p.keys().asSequence().associateWith { k -> p.get(k).takeIf { it != JSONObject.NULL } }
            val line = JSONObject().put("event", "\$exception").put("properties", properties(c, props)).put("timestamp", iso(o.getLong("at")))
            queueFile(c).appendText(line.toString() + "\n"); queued++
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
