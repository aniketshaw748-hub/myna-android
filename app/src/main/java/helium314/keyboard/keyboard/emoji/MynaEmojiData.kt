// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.graphics.Paint
import androidx.core.graphics.PaintCompat
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.internal.keyboard_parser.loadEmojiDefaultVersionsAndPopupSpecs
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.splitOnWhitespace
import helium314.keyboard.latin.utils.Log

/**
 * Myna: the emoji panel's sections in Gboard's order, and the emoji in them, read from HeliBoard's lists in
 * `assets/emoji/` (unchanged). Emoji the phone's emoji font cannot draw are left out: those listed as too new for
 * this Android version ([SupportedEmojis], `minApi.txt`) and any the font has no glyph for (checked in the background
 * with the keyboard's emoji font; the result is kept in `cacheDir/myna_emoji_glyphs.txt` per phone build, emoji font
 * and app version, so later starts skip the ~3,700 glyph checks). Text faces (`EMOTICONS.txt`) are not in the panel,
 * as in Gboard. Loading starts when the keyboard first shows ([preload]), not when the panel opens.
 *
 * People and body emoji with skin tones (or other variants) are listed once, by the neutral emoji; [variantsOf] gives
 * the whole set for the long-press popup and [MynaEmojiTones] remembers the one picked.
 */
object MynaEmojiData {
    enum class Section(val file: String?, val headerRes: Int, val iconAttr: Int) {
        // Myna: the emoji for the tone of the sentence just typed (MynaTone); only shown when there is one, no icon
        MESSAGE(null, R.string.myna_emoji_header_for_message, R.styleable.EmojiPalettesView_iconEmojiRecentsTab),
        RECENTS(null, R.string.myna_emoji_header_recents, R.styleable.EmojiPalettesView_iconEmojiRecentsTab),
        SMILEYS("SMILEYS_AND_EMOTION.txt", R.string.myna_emoji_header_smileys, R.styleable.EmojiPalettesView_iconEmojiSmileysTab),
        PEOPLE("PEOPLE_AND_BODY.txt", R.string.myna_emoji_header_people, R.styleable.EmojiPalettesView_iconEmojiPeopleTab),
        NATURE("ANIMALS_AND_NATURE.txt", R.string.myna_emoji_header_nature, R.styleable.EmojiPalettesView_iconEmojiNatureTab),
        FOOD("FOOD_AND_DRINK.txt", R.string.myna_emoji_header_food, R.styleable.EmojiPalettesView_iconEmojiFoodTab),
        TRAVEL("TRAVEL_AND_PLACES.txt", R.string.myna_emoji_header_travel, R.styleable.EmojiPalettesView_iconEmojiTravelPlacesTab),
        ACTIVITIES("ACTIVITIES.txt", R.string.myna_emoji_header_activities, R.styleable.EmojiPalettesView_iconEmojiActivitiesTab),
        OBJECTS("OBJECTS.txt", R.string.myna_emoji_header_objects, R.styleable.EmojiPalettesView_iconEmojiObjectsTab),
        SYMBOLS("SYMBOLS.txt", R.string.myna_emoji_header_symbols, R.styleable.EmojiPalettesView_iconEmojiSymbolsTab),
        FLAGS("FLAGS.txt", R.string.myna_emoji_header_flags, R.styleable.EmojiPalettesView_iconEmojiFlagsTab),
    }

    /** The emoji of every section but Recents, neutral versions for people; set by [load]. */
    @Volatile private var sections: Map<Section, List<String>>? = null
    private val variants = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
    private val lock = Any()

    /** The sections once loaded (Recents empty here: the panel adds the recents itself), else null. */
    fun loadedOrNull(): Map<Section, List<String>>? = sections

    private val loading = java.util.concurrent.atomic.AtomicBoolean(false)
    private val waiting = ArrayList<(Map<Section, List<String>>) -> Unit>()
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    /** Starts reading the lists on a background thread, if not done yet. */
    fun preload(context: Context) {
        if (sections != null || !loading.compareAndSet(false, true)) return
        val app = context.applicationContext ?: context
        Thread({
            val loaded = runCatching { load(app) }.getOrNull()
            loading.set(false)
            if (loaded != null) {
                val callbacks = synchronized(waiting) { ArrayList(waiting).also { waiting.clear() } }
                if (callbacks.isNotEmpty()) main.post { callbacks.forEach { it(loaded) } }
            } else {
                // Myna: failed: the waiting callbacks (they hold the panel and the keyboard) are dropped, not kept forever;
                // the next whenLoaded tries again
                synchronized(waiting) { waiting.clear() }
            }
        }, "MynaEmojiData").apply { isDaemon = true }.start()
    }

    /** Runs [callback] on the main thread once the lists are read (at once when they are). */
    fun whenLoaded(context: Context, callback: (Map<Section, List<String>>) -> Unit) {
        sections?.let { callback(it); return }
        synchronized(waiting) { waiting.add(callback) }
        preload(context)
        sections?.let { loaded -> // finished between the check and the queueing
            val callbacks = synchronized(waiting) { ArrayList(waiting).also { waiting.clear() } }
            main.post { callbacks.forEach { it(loaded) } }
        }
    }

    /** Reads the lists (slow the first time: call it off the main thread). Safe to call again. */
    fun load(context: Context): Map<Section, List<String>> {
        sections?.let { return it }
        synchronized(lock) {
            sections?.let { return it }
            loadEmojiDefaultVersionsAndPopupSpecs(context) // the default skin tone, for MynaEmojiTones.shown
            val paint = Paint()
            KeyboardTypeface.emojiTypeface()?.let { paint.typeface = it }
            // the font's answer, cached on disk per phone build + emoji font + app version (a bad file is just redone)
            val glyphFile = java.io.File(context.cacheDir, GLYPH_FILE)
            val key = glyphKey(context)
            val cachedMissing = runCatching { readMissing(glyphFile, key) }.getOrNull()
            val missing = HashSet<String>()
            fun drawable(emoji: String): Boolean {
                if (SupportedEmojis.isUnsupported(emoji)) return false
                if (cachedMissing != null) return emoji !in cachedMissing
                val ok = runCatching { PaintCompat.hasGlyph(paint, emoji) }.getOrDefault(true)
                if (!ok) missing.add(emoji)
                return ok
            }
            val out = LinkedHashMap<Section, List<String>>()
            for (section in Section.entries) {
                val file = section.file
                if (section == Section.MESSAGE) continue // filled by the panel when it opens
                if (file == null) { out[section] = emptyList(); continue }
                val lines = runCatching { context.assets.open("emoji/$file").reader().use { it.readLines() } }
                    .onFailure { Log.w("MynaEmojiData", "could not read $file") }.getOrDefault(emptyList())
                val list = ArrayList<String>(lines.size)
                for (line in lines) {
                    val all = line.splitOnWhitespace().filter { it.isNotEmpty() }
                    if (all.isEmpty()) continue
                    val neutral = all.first()
                    if (!drawable(neutral)) continue
                    list.add(neutral)
                    if (all.size > 1) {
                        val shown = all.filter { drawable(it) }
                        if (shown.size > 1) {
                            variants[neutral] = shown
                            MynaEmojiTones.learnVariants(neutral, shown)
                        }
                    }
                }
                out[section] = list
            }
            if (out[Section.FLAGS].isNullOrEmpty()) out.remove(Section.FLAGS)
            if (cachedMissing == null) runCatching {
                helium314.keyboard.latin.writeFileAtomically(glyphFile, key + "\n" + missing.joinToString("\n"))
            }
            sections = out
            return out
        }
    }

    private const val GLYPH_FILE = "myna_emoji_glyphs.txt"

    /** What the glyph check depends on: the phone's build (its emoji font), a custom emoji font file, the app version. */
    private fun glyphKey(context: Context): String {
        val custom = runCatching { helium314.keyboard.latin.settings.Settings.getCustomEmojiFontFile(context) }.getOrNull()
        val font = if (custom != null && custom.isFile) "${custom.length()}:${custom.lastModified()}" else "system"
        return "g1|${android.os.Build.FINGERPRINT}|$font|${helium314.keyboard.latin.BuildConfig.VERSION_CODE}"
    }

    /** The emoji the font could not draw, from [f] when it was written for [key]; null: check again. */
    private fun readMissing(f: java.io.File, key: String): Set<String>? {
        if (!f.isFile) return null
        val lines = f.readLines()
        if (lines.firstOrNull() != key) return null
        return lines.drop(1).filter { it.isNotEmpty() }.toHashSet()
    }

    /** All variants of [emoji] (neutral first) when it has skin tones or other forms, else null. */
    fun variantsOf(emoji: String): List<String>? = variants[MynaEmojiTones.neutral(emoji)]

    /** Recents as stored ([RecentEmojis]), without the ones this phone cannot draw. */
    fun recents(): List<String> = RecentEmojis.get().filter { !SupportedEmojis.isUnsupported(it) }
}
