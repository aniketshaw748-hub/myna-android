// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Every dictation: when, what the model heard, what was typed, how long, which model, and the
 * recording (AAC in an .m4a, about 0.25 MB a minute). Kept in filesDir/history; old entries are
 * cleared by the "Keep history" setting.
 */
object History {
    data class Entry(
        val id: Long,            // also the start time, ms
        val text: String,        // what was typed
        val heard: String,       // what the model returned, before fillers and your words
        val ms: Long,            // length of the recording
        val model: Int,          // model version
        val audio: File?,        // null when audio saving was off, or the clip was cleared
    )

    private fun dir(c: Context) = File(c.filesDir, "history").apply { mkdirs() }
    private fun index(c: Context) = File(dir(c), "index.json")
    private val lock = Any()

    fun all(c: Context): List<Entry> = synchronized(lock) {
        val f = index(c)
        if (!f.exists()) return emptyList()
        val a = runCatching { JSONArray(f.readText()) }.getOrElse { JSONArray() }
        List(a.length()) { i ->
            val o = a.getJSONObject(i)
            val audio = o.optString("audio").takeIf { it.isNotEmpty() }?.let { File(dir(c), it) }?.takeIf { it.exists() }
            Entry(o.getLong("id"), o.getString("text"), o.optString("heard"), o.optLong("ms"), o.optInt("model"), audio)
        }.sortedByDescending { it.id }
    }

    fun last(c: Context): Entry? = all(c).firstOrNull()

    /** Saves one dictation and returns its id. The audio is encoded on this (background) thread. */
    fun add(c: Context, text: String, heard: String, pcm: FloatArray?, model: Int): Long {
        val id = System.currentTimeMillis()
        val ms = (pcm?.size ?: 0) * 1000L / 16_000
        var audio: String? = null
        if (pcm != null && pcm.isNotEmpty() && Prefs(c).saveAudio) {
            val f = File(dir(c), "$id.m4a")
            if (runCatching { encodeAac(pcm, f) }.onFailure { Log.w("Myna", "audio save failed: ${it.message}") }.isSuccess) audio = f.name
        }
        synchronized(lock) {
            val a = runCatching { JSONArray(index(c).readText()) }.getOrElse { JSONArray() }
            a.put(JSONObject().put("id", id).put("text", text).put("heard", heard).put("ms", ms).put("model", model).put("audio", audio ?: ""))
            index(c).writeText(a.toString())
        }
        prune(c)
        return id
    }

    fun delete(c: Context, id: Long) = rewrite(c) { it.id != id }

    fun clear(c: Context) = synchronized(lock) { dir(c).listFiles()?.forEach { it.delete() } }

    /** Drops entries older than the "Keep history" setting. */
    fun prune(c: Context) {
        val days = Prefs(c).keepDays
        if (days <= 0) return
        val since = System.currentTimeMillis() - days * 86_400_000L
        rewrite(c) { it.id >= since }
    }

    /** Space the recordings take, in bytes. */
    fun audioBytes(c: Context) = dir(c).listFiles { f -> f.name.endsWith(".m4a") }?.sumOf { it.length() } ?: 0L

    private fun rewrite(c: Context, keep: (Entry) -> Boolean) = synchronized(lock) {
        val entries = all(c)
        val a = JSONArray()
        for (e in entries) {
            if (keep(e)) a.put(JSONObject().put("id", e.id).put("text", e.text).put("heard", e.heard).put("ms", e.ms)
                .put("model", e.model).put("audio", e.audio?.name ?: ""))
            else e.audio?.delete()
        }
        index(c).writeText(a.toString())
    }

    /** 16 kHz mono float PCM to AAC-LC in an .m4a (32 kbit/s: clear speech, small files). */
    private fun encodeAac(pcm: FloatArray, out: File) {
        val rate = 16_000
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        val info = MediaCodec.BufferInfo()
        var pos = 0
        var inputDone = false
        try {
            while (true) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        buf.clear(); buf.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        val n = minOf(buf.capacity() / 2, pcm.size - pos)
                        for (k in 0 until n) buf.putShort((pcm[pos + k].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                        val pts = pos * 1_000_000L / rate
                        pos += n
                        if (pos >= pcm.size) { codec.queueInputBuffer(ii, 0, n * 2, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else codec.queueInputBuffer(ii, 0, n * 2, pts, 0)
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(codec.outputFormat); muxer.start() }
                    oi >= 0 -> {
                        val ob = codec.getOutputBuffer(oi)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0) muxer.writeSampleData(track, ob, info)
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }; codec.release()
            runCatching { if (track >= 0) muxer.stop() }; muxer.release()
        }
    }
}
