// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.net.URLEncoder

/**
 * Myna: GIF services behind one small interface. Pure Kotlin (URL building and JSON parsing), unit tested against the
 * services' documented sample responses ([MynaGifProviderTest]); the network itself is [MynaGifClient].
 *
 * Status of the services as of December 2026 (sources in `design/gboard-parity/research/gif-services.md`):
 * Tenor's API was shut off on 2026-06-30, so it is not here. KLIPY is the primary (free, trending, memes and stickers,
 * no user id needed; "Search KLIPY" must be the search field's placeholder), GIPHY the fallback ("Powered By GIPHY"
 * must show). Neither gets a user id, advertising id, device id, locale or any analytics ping from Myna.
 */
interface MynaGifProvider {
    /** Shown in Settings and the privacy sentence. */
    val name: String
    /** The search field's placeholder (KLIPY requires "Search KLIPY"). */
    val searchHint: String
    /** The attribution line the service requires (shown on the GIF page). */
    val attribution: String

    /** The URL of one page of search results. [page] counts from 0. */
    fun searchUrl(key: String, query: String, limit: Int, page: Int, rating: Rating): String
    /** The URL of one page of trending GIFs. */
    fun trendingUrl(key: String, limit: Int, page: Int, rating: Rating): String
    /** Parses a search or trending response; a response that says it failed throws [MynaGifServiceError]. */
    fun parse(json: String): MynaGifResults
    /** A media URL served by this service (recent GIFs are shown per service, never mixed). */
    fun ownsUrl(url: String): Boolean
    /** Preview bytes may be kept on disk (KLIPY's terms: no storing or mirroring, so memory only there). */
    val diskCache: Boolean

    /** The content level: the strictest, G, by default ([MynaGif.rating]). */
    enum class Rating(val pref: String) {
        G("g"), PG("pg"), PG13("pg13");
        companion object { fun of(pref: String?) = entries.firstOrNull { it.pref == pref } ?: G }
    }
}

/** One GIF: a small preview to show, a still for the data saver, the file sent, and their sizes. */
data class MynaGifItem(
    val id: String,
    val title: String,
    val previewUrl: String,
    val stillUrl: String?,
    val previewWidth: Int,
    val previewHeight: Int,
    /** The GIF that is sent: the largest rendition under [MynaGifFormats.MAX_SEND_BYTES] when sizes are known. */
    val gifUrl: String,
    val gifSize: Long,
    /** Noted for later (smaller to download), not used: apps take GIF files from keyboards, rarely videos. */
    val mp4Url: String?,
    val webpUrl: String?,
)

data class MynaGifResults(val items: List<MynaGifItem>, val hasMore: Boolean)

/** The service answered, but with a failure (KLIPY's `"result": false`): shown as an error, not as "no GIFs". */
class MynaGifServiceError : java.io.IOException("the service reported a failure")

/** Rendition choice shared by the providers. */
object MynaGifFormats {
    /** A GIF over this is not sent when a smaller rendition exists (messaging apps refuse or recompress big files). */
    const val MAX_SEND_BYTES = 2_000_000L

    /** A preview at least this many pixels on its shorter side is sharp enough in a grid cell. */
    const val PREVIEW_MIN_SIDE = 140
    /** A preview over this is not downloaded (the cache does not keep it either). */
    const val MAX_PREVIEW_BYTES = 1_500_000L
    /** The longer side of a GIF sent when no size is known: a big file is likely above it. */
    private const val UNKNOWN_SIZE_MAX_SIDE = 500
    /** The search text sent is cut to this many characters (GIPHY's limit; KLIPY gets the same). */
    const val MAX_QUERY_CHARS = 50

    data class Rendition(val url: String, val width: Int, val height: Int, val size: Long) {
        val area: Long get() = width.toLong() * height
    }

    /**
     * The GIF to send from [candidates], ranked by their real pixel size and bytes (the services' size labels are not
     * reliable: KLIPY's "hd" can be smaller than its "md"): the most pixels among those under [MAX_SEND_BYTES] (fewer
     * bytes on a tie), else the smallest file; with no sizes known, the most pixels up to 500 px, else the fewest.
     */
    fun pickForSending(candidates: List<Rendition>): Rendition? {
        val known = candidates.filter { it.url.isNotEmpty() }
        if (known.isEmpty()) return null
        known.filter { it.size in 1..MAX_SEND_BYTES }
            .maxWithOrNull(compareBy<Rendition> { it.area }.thenByDescending { it.size })?.let { return it }
        known.filter { it.size > 0 }.minByOrNull { it.size }?.let { return it }
        return known.filter { maxOf(it.width, it.height) in 1..UNKNOWN_SIZE_MAX_SIDE }.maxByOrNull { it.area }
            ?: known.minByOrNull { if (it.area > 0) it.area else Long.MAX_VALUE }
    }

    /**
     * The preview for a grid cell from [candidates] (GIF and animated WebP renditions): the fewest bytes among those
     * at least [PREVIEW_MIN_SIDE] px on the shorter side and under [MAX_PREVIEW_BYTES], else the most pixels under the
     * cap, else the first candidate (the caller lists them in its preferred order).
     */
    fun pickPreview(candidates: List<Rendition>): Rendition? {
        val known = candidates.filter { it.url.isNotEmpty() }
        if (known.isEmpty()) return null
        val sized = known.filter { it.size > 0 && it.width > 0 && it.height > 0 && it.size <= MAX_PREVIEW_BYTES }
        sized.filter { minOf(it.width, it.height) >= PREVIEW_MIN_SIDE }
            .minWithOrNull(compareBy<Rendition> { it.size }.thenByDescending { it.area })?.let { return it }
        sized.maxByOrNull { it.area }?.let { return it }
        return known.first()
    }

    /** A sticker's preview is shown whole, so its longer side counts: the fewest bytes at least this long. */
    private const val STICKER_PREVIEW_SIDE = 160
    /** From this size on a WebP becomes a WhatsApp sticker without being encoded again ([MynaStickerFit]), up to these bytes. */
    private const val STICKER_SIDE = 380
    private const val STICKER_BYTES = 500_000L

    fun pickStickerPreview(candidates: List<Rendition>): Rendition? =
        candidates.filter { maxOf(it.width, it.height) >= STICKER_PREVIEW_SIDE && it.size in 1..MAX_PREVIEW_BYTES }.minByOrNull { it.size }
            ?: candidates.filter { it.size <= MAX_PREVIEW_BYTES }.maxByOrNull { it.area }

    /**
     * The WebP a WhatsApp sticker is made of: a big one that is light enough to go as it is (the most pixels, then the
     * fewest bytes), else the lightest big one, else the biggest there is.
     */
    fun pickStickerFile(webps: List<Rendition>): Rendition? {
        val big = webps.filter { maxOf(it.width, it.height) in STICKER_SIDE..MynaStickerWebp.SIDE && it.size > 0 }
        return big.filter { it.size <= STICKER_BYTES }.maxWithOrNull(compareBy<Rendition> { it.area }.thenByDescending { it.size })
            ?: big.minByOrNull { it.size } ?: webps.maxWithOrNull(compareBy<Rendition> { it.area }.thenByDescending { it.size })
    }
}

/** Shared JSON helpers: numbers may come as numbers or as strings (GIPHY's older responses). */
internal object MynaGifJson {
    val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun obj(e: JsonElement?): JsonObject? = e as? JsonObject
    fun JsonObject.o(key: String): JsonObject? = this[key] as? JsonObject
    fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
    fun JsonObject.num(key: String): Long = (this[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong() ?: 0L
    fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.contentOrNull?.toBooleanStrictOrNull() }
    fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

    /** https only: an http URL is upgraded (both services serve https), anything else is dropped. */
    fun secure(url: String?): String? = when {
        url == null -> null
        url.startsWith("https://") -> url
        url.startsWith("http://") -> "https://" + url.removePrefix("http://")
        else -> null
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}

/**
 * KLIPY (https://docs.klipy.com): `https://api.klipy.com/api/v1/{app_key}/gifs/search?q=&page=&per_page=&content_filter=`.
 * No `customer_id` (optional on search and trending), no locale, no ad parameters.
 */
object MynaKlipyProvider : MynaGifProvider {
    override val name = "KLIPY"
    override val searchHint = "Search KLIPY"
    override val attribution = "Powered by KLIPY"
    override val diskCache = false // KLIPY's terms: results are not stored or mirrored, so previews stay in memory
    private const val BASE = "https://api.klipy.com/api/v1/"

    override fun ownsUrl(url: String) = url.startsWith("https://") && url.substringAfter("://").substringBefore('/')
        .let { it == "klipy.com" || it.endsWith(".klipy.com") }

    private fun filter(r: MynaGifProvider.Rating) = when (r) {
        MynaGifProvider.Rating.G -> "high"
        MynaGifProvider.Rating.PG -> "medium"
        MynaGifProvider.Rating.PG13 -> "low"
    }

    private fun perPage(limit: Int) = limit.coerceIn(8, 50) // the API's own bounds

    override fun searchUrl(key: String, query: String, limit: Int, page: Int, rating: MynaGifProvider.Rating) =
        BASE + MynaGifJson.enc(key) + "/gifs/search?q=" + MynaGifJson.enc(query.trim().take(MynaGifFormats.MAX_QUERY_CHARS)) +
            "&page=" + (page + 1) + "&per_page=" + perPage(limit) + "&content_filter=" + filter(rating) + "&format_filter=gif,webp,jpg"

    override fun trendingUrl(key: String, limit: Int, page: Int, rating: MynaGifProvider.Rating) =
        BASE + MynaGifJson.enc(key) + "/gifs/trending?page=" + (page + 1) + "&per_page=" + perPage(limit) +
            "&content_filter=" + filter(rating) + "&format_filter=gif,webp,jpg"

    /**
     * Myna 2.6.1: KLIPY's text memes (`static-memes/search`, "Baburao Dev Manush Nikla": Hinglish text already on the
     * picture), a kind of result the GIF search does not return (`research/gif-providers-2.md`). The Meme Finder shows
     * them in a lane of their own, never mixed into a GIF lane.
     */
    fun memesUrl(key: String, query: String, limit: Int, page: Int, rating: MynaGifProvider.Rating) =
        BASE + MynaGifJson.enc(key) + "/static-memes/search?q=" + MynaGifJson.enc(query.trim().take(MynaGifFormats.MAX_QUERY_CHARS)) +
            "&page=" + (page + 1) + "&per_page=" + perPage(limit) + "&content_filter=" + filter(rating)

    /** A text-memes response: pictures (PNG to send, WebP to preview), in the service's order. */
    fun parseMemes(json: String): MynaGifResults = with(MynaGifJson) {
        val root = obj(this.json.parseToJsonElement(json)) ?: return MynaGifResults(emptyList(), false)
        if (root.bool("result") == false) throw MynaGifServiceError()
        val data = root.o("data") ?: return MynaGifResults(emptyList(), false)
        val items = data.arr("data")?.mapNotNull { e ->
            val it = obj(e) ?: return@mapNotNull null
            if (it.str("type").let { t -> t != null && t != "static_meme" }) return@mapNotNull null // an ad
            val file = it.o("file") ?: return@mapNotNull null
            fun r(q: String, f: String) = file.o(q)?.o(f)?.let { x ->
                secure(x.str("url"))?.let { u -> MynaGifFormats.Rendition(u, x.num("width").toInt(), x.num("height").toInt(), x.num("size")) }
            }
            val preview = MynaGifFormats.pickPreview(listOfNotNull(r("sm", "webp"), r("sm", "png"), r("md", "webp"), r("md", "png"),
                r("hd", "webp"), r("hd", "png"))) ?: return@mapNotNull null
            val send = MynaGifFormats.pickForSending(listOfNotNull(r("hd", "png"), r("md", "png"), r("sm", "png")))
                ?: return@mapNotNull null
            val id = it.str("slug") ?: it.str("id") ?: return@mapNotNull null
            MynaGifItem(id, it.str("title") ?: "", preview.url, preview.url, preview.width, preview.height, send.url, send.size,
                null, (r("md", "webp") ?: r("sm", "webp"))?.url)
        } ?: emptyList()
        MynaGifResults(items, data.bool("has_next") ?: false)
    }

    /** Myna 2.7: KLIPY's stickers (see-through animations and pictures), for the Stickers page's Memes ([MynaStickers.LANES]). */
    fun stickersUrl(key: String, query: String, limit: Int, page: Int, rating: MynaGifProvider.Rating) =
        BASE + MynaGifJson.enc(key) + "/stickers/search?q=" + MynaGifJson.enc(query.trim().take(MynaGifFormats.MAX_QUERY_CHARS)) +
            "&page=" + (page + 1) + "&per_page=" + perPage(limit) + "&content_filter=" + filter(rating) + "&format_filter=gif,webp,png"

    /** A sticker response, in the service's order. webpUrl: the file a WhatsApp sticker is made of; gifUrl: for other apps. */
    fun parseStickers(json: String): MynaGifResults = with(MynaGifJson) {
        val root = obj(this.json.parseToJsonElement(json)) ?: return MynaGifResults(emptyList(), false)
        if (root.bool("result") == false) throw MynaGifServiceError()
        val data = root.o("data") ?: return MynaGifResults(emptyList(), false)
        val items = data.arr("data")?.mapNotNull { e ->
            val it = obj(e) ?: return@mapNotNull null
            if (it.str("type").let { t -> t != null && t != "sticker" }) return@mapNotNull null // an ad
            val file = it.o("file") ?: return@mapNotNull null
            fun r(q: String, f: String) = file.o(q)?.o(f)?.let { x ->
                secure(x.str("url"))?.let { u -> MynaGifFormats.Rendition(u, x.num("width").toInt(), x.num("height").toInt(), x.num("size")) }
            }
            val webps = listOf("hd", "md", "sm", "xs").mapNotNull { q -> r(q, "webp") }
            val gifs = listOf("hd", "md", "sm", "xs").mapNotNull { q -> r(q, "gif") }
            val preview = MynaGifFormats.pickStickerPreview(webps + gifs) ?: return@mapNotNull null
            val gif = MynaGifFormats.pickForSending(gifs) ?: return@mapNotNull null
            val id = it.str("slug") ?: it.str("id") ?: return@mapNotNull null
            MynaGifItem(id, it.str("title") ?: "", preview.url, (r("sm", "png") ?: r("md", "png"))?.url, preview.width, preview.height,
                gif.url, gif.size, null, MynaGifFormats.pickStickerFile(webps)?.url)
        } ?: emptyList()
        MynaGifResults(items, data.bool("has_next") ?: false)
    }

    override fun parse(json: String): MynaGifResults = with(MynaGifJson) {
        val root = obj(this.json.parseToJsonElement(json)) ?: return MynaGifResults(emptyList(), false)
        if (root.bool("result") == false) throw MynaGifServiceError()
        val data = root.o("data") ?: return MynaGifResults(emptyList(), false)
        val items = data.arr("data")?.mapNotNull { e ->
            val it = obj(e) ?: return@mapNotNull null
            if (it.str("type").let { t -> t != null && t != "gif" }) return@mapNotNull null // an ad or another kind
            val file = it.o("file") ?: return@mapNotNull null
            fun r(q: String, f: String) = file.o(q)?.o(f)?.let { x ->
                secure(x.str("url"))?.let { u -> MynaGifFormats.Rendition(u, x.num("width").toInt(), x.num("height").toInt(), x.num("size")) }
            }
            // the lightest sharp-enough animated rendition (WebP is about half a GIF), by real pixels and bytes
            val preview = MynaGifFormats.pickPreview(listOfNotNull(r("sm", "webp"), r("sm", "gif"), r("xs", "webp"),
                r("xs", "gif"), r("md", "webp"), r("md", "gif"), r("hd", "webp"), r("hd", "gif"))) ?: return@mapNotNull null
            val send = MynaGifFormats.pickForSending(listOfNotNull(r("hd", "gif"), r("md", "gif"), r("sm", "gif"), r("xs", "gif")))
                ?: return@mapNotNull null
            val id = it.str("slug") ?: it.str("id") ?: return@mapNotNull null
            MynaGifItem(id, it.str("title") ?: "", preview.url, (r("sm", "jpg") ?: r("xs", "jpg"))?.url,
                preview.width, preview.height, send.url, send.size,
                (r("sm", "mp4") ?: r("md", "mp4"))?.url, (r("md", "webp") ?: r("sm", "webp"))?.url)
        } ?: emptyList()
        MynaGifResults(items, data.bool("has_next") ?: false)
    }
}

/**
 * GIPHY (https://developers.giphy.com/docs/api): `https://api.giphy.com/v1/gifs/search?api_key=&q=&limit=&offset=&rating=`.
 * No `random_id` / `customer_id`, no `lang`, no analytics pingbacks.
 */
object MynaGiphyProvider : MynaGifProvider {
    override val name = "GIPHY"
    override val searchHint = "Search GIPHY"
    override val attribution = "Powered By GIPHY"
    override val diskCache = true
    private const val BASE = "https://api.giphy.com/v1/gifs/"

    override fun ownsUrl(url: String) = url.startsWith("https://") && url.substringAfter("://").substringBefore('/')
        .let { it == "giphy.com" || it.endsWith(".giphy.com") }

    private fun rating(r: MynaGifProvider.Rating) = when (r) {
        MynaGifProvider.Rating.G -> "g"
        MynaGifProvider.Rating.PG -> "pg"
        MynaGifProvider.Rating.PG13 -> "pg-13"
    }

    private fun limit(l: Int) = l.coerceIn(1, 50) // beta keys: at most 50

    override fun searchUrl(key: String, query: String, limit: Int, page: Int, rating: MynaGifProvider.Rating) =
        BASE + "search?api_key=" + MynaGifJson.enc(key) + "&q=" + MynaGifJson.enc(query.trim().take(50)) +
            "&limit=" + limit(limit) + "&offset=" + (page * limit(limit)).coerceAtMost(4999) + "&rating=" + rating(rating)

    override fun trendingUrl(key: String, limit: Int, page: Int, rating: MynaGifProvider.Rating) =
        BASE + "trending?api_key=" + MynaGifJson.enc(key) + "&limit=" + limit(limit) +
            "&offset=" + (page * limit(limit)).coerceAtMost(4999) + "&rating=" + rating(rating)

    override fun parse(json: String): MynaGifResults = with(MynaGifJson) {
        val root = obj(this.json.parseToJsonElement(json)) ?: return MynaGifResults(emptyList(), false)
        val items = root.arr("data")?.mapNotNull { e ->
            val it = obj(e) ?: return@mapNotNull null
            val images = it.o("images") ?: return@mapNotNull null
            fun r(name: String) = images.o(name)?.let { x ->
                secure(x.str("url"))?.let { u -> MynaGifFormats.Rendition(u, x.num("width").toInt(), x.num("height").toInt(), x.num("size")) }
            }
            val preview = r("fixed_width_small") ?: r("fixed_width_downsampled") ?: r("preview_gif") ?: r("fixed_width")
                ?: return@mapNotNull null
            val send = MynaGifFormats.pickForSending(listOfNotNull(r("original"), r("downsized_medium"), r("downsized"),
                r("fixed_width"))) ?: return@mapNotNull null
            val still = r("fixed_width_small_still") ?: r("fixed_width_still")
            val id = it.str("id") ?: return@mapNotNull null
            MynaGifItem(id, it.str("title") ?: "", preview.url, still?.url, preview.width, preview.height,
                send.url, send.size, secure(images.o("fixed_width")?.str("mp4")), secure(images.o("fixed_width")?.str("webp")))
        } ?: emptyList()
        val p = root.o("pagination")
        val hasMore = p != null && (p.num("offset") + p.num("count")) < p.num("total_count")
        MynaGifResults(items, hasMore)
    }
}
