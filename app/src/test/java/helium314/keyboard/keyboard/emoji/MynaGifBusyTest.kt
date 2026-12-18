// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Myna: a rate-limited GIF service (the shared key's budget) reads as "busy", and LIVE suggestions pause. */
class MynaGifBusyTest {
    @After fun clear() = MynaGifBusy.reset()

    @Test fun rateLimitAnswersAreBusyNotErrors() {
        for (code in listOf(429, 403, 503)) assertEquals("$code", MynaGifBusy.Kind.BUSY, MynaGifBusy.kindOf(MynaGifClient.HttpError(code)))
        for (code in listOf(400, 404, 500, 413)) assertEquals("$code", MynaGifBusy.Kind.ERROR, MynaGifBusy.kindOf(MynaGifClient.HttpError(code)))
        assertEquals(MynaGifBusy.Kind.OFFLINE, MynaGifBusy.kindOf(MynaGifClient.Offline(null)))
        assertEquals(MynaGifBusy.Kind.ERROR, MynaGifBusy.kindOf(MynaGifServiceError()))
        assertEquals(MynaGifBusy.Kind.ERROR, MynaGifBusy.kindOf(IOException("x")))
        assertEquals(MynaGifBusy.Kind.ERROR, MynaGifBusy.kindOf(null))
    }

    @Test fun aBusyAnswerPausesLiveRequestsForTheCoolDown() {
        val t = 1_000_000L
        assertFalse(MynaGifBusy.coolingDown(t))
        MynaGifBusy.note(MynaGifClient.HttpError(500), t)
        assertFalse("an ordinary error does not pause", MynaGifBusy.coolingDown(t + 1))
        MynaGifBusy.note(MynaGifClient.HttpError(429), t)
        assertTrue(MynaGifBusy.coolingDown(t + 1))
        assertTrue(MynaGifBusy.coolingDown(t + MynaGifBusy.COOL_DOWN_MS - 1))
        assertFalse(MynaGifBusy.coolingDown(t + MynaGifBusy.COOL_DOWN_MS))
    }
}
