// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context

/** Release builds never dictate from a file. The debug build's version of this reads files/test.wav. */
internal object TestAudio {
    fun take(c: Context): FloatArray? = null
}
