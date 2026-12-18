// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Myna (2.6.1): the Meme Finder's results for one search, kept IN MEMORY for the keyboard's session (KLIPY's terms: no
 * disk cache of results; the previews' own cache is [MynaGifCache], as before). A search already answered is never
 * asked again while it is here: [MAX_ENTRIES] searches, each for [TTL_MS].
 */
object MynaMemeLaneCache {
    const val MAX_ENTRIES = 48
    const val TTL_MS = 30 * 60_000L

    private class Entry(val results: MynaGifResults, val at: Long)
    private val map = object : LinkedHashMap<String, Entry>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > MAX_ENTRIES
    }

    @Synchronized fun get(query: String, now: Long = System.currentTimeMillis()): MynaGifResults? {
        val e = map[query] ?: return null
        if (now - e.at > TTL_MS) { map.remove(query); return null }
        return e.results
    }

    @Synchronized fun put(query: String, results: MynaGifResults, now: Long = System.currentTimeMillis()) { map[query] = Entry(results, now) }

    /** Memory is short, or "Recent GIFs" / learned data were cleared. */
    @Synchronized fun clear() = map.clear()

    @Synchronized fun size() = map.size
}

/**
 * Myna (2.6.1): loads the Meme Finder's lanes with the shared test key's budget in mind (about 100 requests an hour for
 * all users): every lane is one request, made only when the lane is on screen or about to be ([toLoad]), never for a
 * search in [MynaMemeLaneCache], at most one at a time per search, cancelled when the lane was scrolled far past
 * before the answer came ([cancel]). After a "busy" answer (403, 429, 503: [MynaGifBusy]) or during its cool-down, no
 * new request is made ([busy]): the lanes that could not load say so, the ones already shown stay.
 *
 * [fetch] does the request (on the worker [run] gives it; tests run it at once), [post] brings the answer to the main
 * thread. Everything else runs on the main thread.
 */
class MynaMemeLaneLoader(
    private val fetch: (MynaMemeAngles.Angle, () -> Boolean) -> Result<MynaGifResults>,
    private val run: (() -> Unit) -> Future<*>?,
    private val post: (() -> Unit) -> Unit,
    private val coolingDown: () -> Boolean = { MynaGifBusy.coolingDown() },
    private val cache: MynaMemeLaneCache = MynaMemeLaneCache,
) {
    enum class Outcome { CACHED, STARTED, IN_FLIGHT, BUSY }

    /** Requests made through this loader (the panel's opening and scrolling; the tests count them). */
    var requests = 0
        private set

    /** A busy answer came (or the cool-down runs): no new request until [retry]. */
    var busy = false
        private set

    private class Flight(val cancelled: AtomicBoolean, var future: Future<*>?)
    private val inFlight = HashMap<String, Flight>()

    fun isLoading(query: String) = query in inFlight

    /**
     * Results for [angle]: from the cache at once ([Outcome.CACHED], [onDone] already called), a request started, one
     * already running, or none because the service is busy (the lane says so).
     */
    fun load(angle: MynaMemeAngles.Angle, onDone: (Result<MynaGifResults>) -> Unit): Outcome {
        val key = keyOf(angle)
        cache.get(key)?.let { onDone(Result.success(it)); return Outcome.CACHED }
        if (key in inFlight) return Outcome.IN_FLIGHT
        if (busy || coolingDown()) { busy = true; return Outcome.BUSY }
        requests++
        val flight = Flight(AtomicBoolean(false), null)
        inFlight[key] = flight
        val f = run {
            val r = runCatching { fetch(angle) { flight.cancelled.get() } }.getOrElse { Result.failure(it) }
            post {
                if (inFlight[key] === flight) inFlight.remove(key)
                if (flight.cancelled.get()) return@post
                r.onSuccess { cache.put(key, it) }
                r.exceptionOrNull()?.let { MynaGifBusy.note(it); if (MynaGifBusy.isBusy(it)) busy = true }
                onDone(r)
            }
        }
        if (inFlight[key] === flight) flight.future = f
        return Outcome.STARTED
    }

    /** The lane of [query] went far out of view before its answer: the request is dropped (it can be made again). */
    fun cancel(query: String) {
        val f = inFlight.remove(query) ?: return
        f.cancelled.set(true)
        f.future?.cancel(true)
    }

    fun cancelAll() { inFlight.keys.toList().forEach(::cancel) }

    /** The user tapped a "busy" lane: one more try is allowed. */
    fun retry() { busy = false }

    companion object {
        /** The cache and request key of a lane: its words, and the kind of result (GIFs or text memes). Pure. */
        fun keyOf(angle: MynaMemeAngles.Angle): String =
            if (angle.source == MynaMemeAngles.Source.MEMES) "memes:" + angle.words else angle.words

        /** Lanes loaded when the panel opens (the visible ones, at most). */
        const val OPEN_MAX = 3
        /** New lanes per settled scroll: one by one as they come into view. */
        const val SCROLL_MAX = 2
        /** The scroll must rest this long before lanes in view are asked for (a fling past them asks nothing). */
        const val DWELL_MS = 220L

        /**
         * The lanes to load now: those not loaded yet ([idle]) whose box ([tops], [bottoms]) meets the view
         * [viewTop]..[viewBottom] (+[ahead] below it: about to be seen), top to bottom, at most [max]. Pure.
         */
        fun toLoad(tops: IntArray, bottoms: IntArray, idle: BooleanArray, viewTop: Int, viewBottom: Int, ahead: Int, max: Int): List<Int> {
            val out = ArrayList<Int>()
            for (i in tops.indices) {
                if (out.size >= max) break
                if (idle[i] && bottoms[i] > viewTop && tops[i] < viewBottom + ahead) out.add(i)
            }
            return out
        }

        /** A lane this far from the view (more than [far] above or below it) is not worth its request any more. Pure. */
        fun farAway(top: Int, bottom: Int, viewTop: Int, viewBottom: Int, far: Int): Boolean =
            bottom < viewTop - far || top > viewBottom + far
    }
}
