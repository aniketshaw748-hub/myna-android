// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Debug builds only: if files/test.wav exists (16 kHz mono 16-bit), a dictation transcribes that file
 * instead of the microphone. This is how the emulator, which has no usable mic, tests the whole path:
 * model, word fixes, History with audio, and typing. Put the file there with
 *   adb push some.wav /data/local/tmp/t.wav
 *   adb shell run-as com.aniket.voicebubble cp /data/local/tmp/t.wav files/test.wav
 */
internal object TestAudio {
    fun take(c: Context): FloatArray? {
        val f = File(c.filesDir, "test.wav")
        if (!f.exists()) return null
        val bytes = f.readBytes()
        var at = 12                                    // after "RIFF....WAVE": chunks of id, size, body
        while (at + 8 <= bytes.size) {
            val id = String(bytes, at, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, at + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (id == "data") {
                val n = minOf(size, bytes.size - at - 8) / 2
                val shorts = ByteBuffer.wrap(bytes, at + 8, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                return FloatArray(n) { shorts.get(it) / 32768f }
            }
            at += 8 + size + (size and 1)
        }
        return null
    }
}
