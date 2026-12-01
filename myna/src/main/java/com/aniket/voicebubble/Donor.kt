// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

/**
 * "Help make Myna better": dictations made while sharing is on are queued and sent, on Wi-Fi, to
 * getmyna.pages.dev, which stores them in a private dataset (the write key lives only on that
 * server). Each phone is a random donor id; "Delete everything I shared" removes that id's folder.
 */
object Donor {
    private const val BASE = "https://getmyna.pages.dev"
    private const val TAG = "Myna"
    private fun prefs(c: Context) = c.getSharedPreferences("donor", Context.MODE_PRIVATE)
    @Volatile private var busy = false

    /** This phone's random donor id (32 hex characters), made on first use. */
    fun id(c: Context): String = prefs(c).getString("id", null) ?: run {
        val b = ByteArray(16).also { SecureRandom().nextBytes(it) }
        b.joinToString("") { "%02x".format(it) }.also { prefs(c).edit().putString("id", it).apply() }
    }

    /** How many dictations this phone has shared so far. */
    fun sharedCount(c: Context) = prefs(c).getInt("shared", 0)

    private fun pending(c: Context): MutableList<Long> {
        val a = JSONArray(prefs(c).getString("pending", "[]"))
        return MutableList(a.length()) { a.getLong(it) }
    }
    private fun savePending(c: Context, ids: List<Long>) = prefs(c).edit().putString("pending", JSONArray(ids).toString()).apply()

    /** Called after a dictation is saved to History: queues it if sharing is on, then tries to send. */
    fun queue(c: Context, entryId: Long) {
        if (!Prefs(c).donate) return
        synchronized(this) { savePending(c, (pending(c) + entryId).distinct()) }
        flush(c)
    }

    /** Sharing was turned off: drop anything not sent yet. */
    fun dropQueue(c: Context) = synchronized(this) { savePending(c, emptyList()) }

    /** Sends queued dictations in batches of up to 20, on Wi-Fi only. Safe to call often; runs on its own thread. */
    fun flush(c: Context) {
        val app = c.applicationContext
        if (busy || !Prefs(app).donate || pending(app).isEmpty() || !Updater.isUnmetered(app)) return
        busy = true
        Thread({
            try {
                while (Prefs(app).donate) {
                    val ids = synchronized(this) { pending(app) }.take(20)
                    if (ids.isEmpty()) break
                    val entries = History.all(app).associateBy { it.id }
                    val items = JSONArray()
                    for (id in ids) {
                        val e = entries[id] ?: continue                      // deleted from History before it was sent
                        items.put(JSONObject().put("id", e.id).put("text", e.text).put("heard", e.heard)
                            .put("ms", e.ms).put("model", e.model).apply {
                                e.audio?.let { put("audio", Base64.encodeToString(it.readBytes(), Base64.NO_WRAP)) }
                            })
                    }
                    if (items.length() > 0) {
                        val body = JSONObject().put("donor", id(app)).put("app", BuildConfig.VERSION_NAME)
                            .put("words", JSONArray(Words.list(app))).put("items", items)
                        val (code, text) = post("/v1/donate", body)
                        if (code != 200) { Log.w(TAG, "donate failed $code: $text"); break }
                        prefs(app).edit().putInt("shared", sharedCount(app) + items.length()).apply()
                    }
                    synchronized(this) { savePending(app, pending(app).filterNot { it in ids }) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "donate failed: ${e.message}")
            } finally { busy = false }
        }, "myna-donate").start()
    }

    /** Deletes everything this phone shared. Calls [done] on a background thread with true on success. */
    fun forget(c: Context, done: (Boolean) -> Unit) {
        val app = c.applicationContext
        Thread({
            val ok = runCatching { post("/v1/forget", JSONObject().put("donor", id(app))) }
                .onSuccess { Log.i(TAG, "forget ${it.first}: ${it.second.take(200)}") }
                .onFailure { Log.w(TAG, "forget failed: $it") }
                .getOrNull()?.first == 200
            if (ok) { dropQueue(app); prefs(app).edit().putInt("shared", 0).apply() }
            done(ok)
        }, "myna-forget").start()
    }

    private fun post(path: String, body: JSONObject): Pair<Int, String> {
        val conn = URL(BASE + path).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.doOutput = true
        conn.connectTimeout = 15_000; conn.readTimeout = 60_000
        conn.setRequestProperty("content-type", "application/json")
        conn.setRequestProperty("user-agent", "Myna/${BuildConfig.VERSION_NAME} (Android)")   // the site refuses blank or library user agents
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val text = (if (code < 400) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
        conn.disconnect()
        return code to text
    }
}
