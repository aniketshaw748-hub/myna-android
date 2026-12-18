// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Myna 2.6.1: the Meme Finder's request budget (the shared test key): cache, one request per search, busy, cancel. */
class MynaMemeLaneLoaderTest {
    private val asked = ArrayList<String>()
    private var answer: (String) -> Result<MynaGifResults> = { Result.success(MynaGifResults(emptyList(), false)) }
    private val queued = ArrayList<() -> Unit>()
    private var deferred = false

    private fun loader(cooling: Boolean = false) = MynaMemeLaneLoader(
        fetch = { a, _ -> asked += a.words; answer(a.words) },
        run = { task -> if (deferred) queued += task else task(); null },
        post = { it() },
        coolingDown = { cooling },
    )
    private fun a(w: String) = MynaMemeAngles.Angle(w, MynaMemeAngles.Source.MOOD)

    @BeforeTest fun clean() { MynaMemeLaneCache.clear(); MynaGifBusy.reset() }
    @AfterTest fun after() { MynaMemeLaneCache.clear(); MynaGifBusy.reset() }

    @Test fun aCachedSearchIsNeverAskedAgain() {
        val l = loader()
        var got = 0
        assertEquals(MynaMemeLaneLoader.Outcome.STARTED, l.load(a("respect bro")) { got++ })
        assertEquals(MynaMemeLaneLoader.Outcome.CACHED, l.load(a("respect bro")) { got++ })
        // a new loader (the panel opened again in the same keyboard session) uses the memory cache too
        assertEquals(MynaMemeLaneLoader.Outcome.CACHED, loader().load(a("respect bro")) { got++ })
        assertEquals(listOf("respect bro"), asked)
        assertEquals(3, got)
        assertEquals(1, l.requests)
    }

    @Test fun oneRequestPerSearchWhileItRuns() {
        deferred = true
        val l = loader()
        assertEquals(MynaMemeLaneLoader.Outcome.STARTED, l.load(a("legend")) {})
        assertEquals(MynaMemeLaneLoader.Outcome.IN_FLIGHT, l.load(a("legend")) {})
        assertTrue(l.isLoading("legend"))
        queued.forEach { it() }
        assertFalse(l.isLoading("legend"))
        assertEquals(listOf("legend"), asked)
    }

    @Test fun busyStopsEveryFurtherRequestQuietly() {
        answer = { Result.failure(MynaGifClient.HttpError(429)) }
        val l = loader()
        var failed = 0
        l.load(a("salute")) { if (it.isFailure) failed++ }
        assertTrue(l.busy)
        assertEquals(MynaMemeLaneLoader.Outcome.BUSY, l.load(a("well played")) {})
        assertEquals(MynaMemeLaneLoader.Outcome.BUSY, l.load(a("proud of you")) {})
        assertEquals(listOf("salute"), asked)
        assertEquals(1, failed)
        // the cool-down from an earlier panel also stops it before any request
        MynaGifBusy.reset()
        assertEquals(MynaMemeLaneLoader.Outcome.BUSY, loader(cooling = true).load(a("bro hug")) {})
        assertEquals(1, asked.size)
        // a tap on a busy lane allows one more try
        l.retry()
        answer = { Result.success(MynaGifResults(emptyList(), false)) }
        assertEquals(MynaMemeLaneLoader.Outcome.STARTED, l.load(a("bro hug")) {})
    }

    @Test fun aLaneScrolledFarPastDropsItsRequest() {
        deferred = true
        val l = loader()
        var done = 0
        l.load(a("hype")) { done++ }
        l.cancel("hype")
        queued.forEach { it() }
        assertEquals(0, done)
        assertEquals(null, MynaMemeLaneCache.get("hype")) // a dropped answer is not kept either
        assertEquals(MynaMemeLaneLoader.Outcome.STARTED, l.load(a("hype")) { done++ })
    }

    @Test fun onlyLanesInViewAreLoadedAtMostSoMany() {
        // ten lanes of 94 px each in a 200 px view
        val tops = IntArray(10) { it * 94 }
        val bottoms = IntArray(10) { it * 94 + 94 }
        val idle = BooleanArray(10) { true }
        assertEquals(listOf(0, 1, 2), MynaMemeLaneLoader.toLoad(tops, bottoms, idle, 0, 200, 0, MynaMemeLaneLoader.OPEN_MAX))
        assertEquals(listOf(0, 1), MynaMemeLaneLoader.toLoad(tops, bottoms, idle, 0, 180, 0, 3))
        idle[0] = false; idle[1] = false
        // scrolled by one lane: one new lane
        assertEquals(listOf(2), MynaMemeLaneLoader.toLoad(tops, bottoms, idle, 94, 274, 0, MynaMemeLaneLoader.SCROLL_MAX))
        assertTrue(MynaMemeLaneLoader.farAway(0, 94, 1000, 1200, 400))
        assertFalse(MynaMemeLaneLoader.farAway(700, 794, 1000, 1200, 400))
    }

    @Test fun theCacheIsBoundedAndExpires() {
        for (i in 0 until MynaMemeLaneCache.MAX_ENTRIES + 5) MynaMemeLaneCache.put("q$i", MynaGifResults(emptyList(), false), now = 1000L)
        assertEquals(MynaMemeLaneCache.MAX_ENTRIES, MynaMemeLaneCache.size())
        assertEquals(null, MynaMemeLaneCache.get("q0", now = 1000L))
        val last = "q${MynaMemeLaneCache.MAX_ENTRIES + 4}"
        assertTrue(MynaMemeLaneCache.get(last, now = 1000L) != null)
        assertEquals(null, MynaMemeLaneCache.get(last, now = 1000L + MynaMemeLaneCache.TTL_MS + 1))
    }
}
