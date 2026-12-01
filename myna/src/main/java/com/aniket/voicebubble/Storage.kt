// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import java.io.File

/**
 * Myna's own files inside the app's files folder: the speech model(s) and the dictation history.
 * For code that empties or swaps that folder (the keyboard's "restore a backup").
 */
object Storage {
    /** Moves Myna's files from one files folder to another, leaving everything else where it is. */
    @JvmStatic
    fun move(from: File, to: File) {
        to.mkdirs()
        from.listFiles { f -> f.name == "history" || (f.name.startsWith("model-") && f.name.endsWith(".gguf")) }
            ?.forEach { it.renameTo(File(to, it.name)) }
    }
}
