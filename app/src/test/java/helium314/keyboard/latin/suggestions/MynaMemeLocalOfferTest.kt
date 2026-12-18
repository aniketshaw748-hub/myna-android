// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import android.content.Context
import helium314.keyboard.keyboard.emoji.MynaGifItem
import helium314.keyboard.keyboard.emoji.MynaMemeAngles
import helium314.keyboard.keyboard.emoji.MynaMemeFinder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Myna: the strip's LOCAL meme offer never asks the internet, so it may only use memes whose preview is kept on the
 * phone (QA-device-4: a meme sent from the strip had no stored preview and its later offer was an empty grey tile).
 */
@RunWith(RobolectricTestRunner::class)
class MynaMemeLocalOfferTest {
    private fun gif(id: String) = MynaGifItem(id, "Title $id", "https://static.klipy.com/p/$id.webp", null, 100, 100,
        "https://static.klipy.com/g/$id.gif", 1000, null, null)

    @Test fun aLocalOfferUsesOnlyMemesWithAStoredPreview() {
        val c: Context = RuntimeEnvironment.getApplication()
        val cand = MynaMemeStrip.candidate(listOf("happy birthday"), null, MynaMemeAngles.tokens("happy birthday"), emptyList())!!
        val lib = MynaMemeFinder.library(c)
        lib.add(gif("nopreview"), cand.tags, null, favourite = false, previewBytes = null)
        lib.add(gif("kept"), cand.tags, null, favourite = false, previewBytes = byteArrayOf(1, 2, 3))
        MynaMemeStrip.newField()
        MynaMemeStrip.setOffer(c, cand, 0)
        assertEquals(listOf("kept"), MynaMemeStrip.offer!!.local.map { it.item.id })
    }
}
