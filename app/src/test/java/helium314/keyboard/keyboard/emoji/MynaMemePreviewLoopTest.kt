// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.ColorDrawable
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertSame

/**
 * Myna: a meme preview loops while it is shown, whatever loop count the file carries (QA-device-4: in a Meme Finder
 * lane only one of four previews still moved a minute after loading; the others had played their file's loops).
 */
@RunWith(RobolectricTestRunner::class)
class MynaMemePreviewLoopTest {
    @Test fun anAnimatedPreviewIsSetToRepeatForever() {
        val d = Mockito.mock(AnimatedImageDrawable::class.java)
        assertSame(d, MynaMemePreview.loopForever(d))
        Mockito.verify(d).repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
    }

    @Test fun aStillPreviewIsLeftAlone() {
        val d = ColorDrawable(0)
        assertSame(d, MynaMemePreview.loopForever(d))
    }
}

/** Myna: only previews on screen play, the first MAX_ANIMATING of them (QA-device-4: the visible tiles stood still). */
class MynaMemeFinderPlayingTest {
    @Test fun theTilesOnScreenPlayNotTheLastDecoded() {
        val onScreen = listOf(true, true, false, false, true, false)
        kotlin.test.assertEquals(listOf(true, true, false, false, true, false), MynaMemeFinderView.playingSet(onScreen, 8))
    }

    @Test fun atMostMaxPlay() {
        kotlin.test.assertEquals(listOf(true, true, false, false), MynaMemeFinderView.playingSet(List(4) { true }, 2))
    }
}
