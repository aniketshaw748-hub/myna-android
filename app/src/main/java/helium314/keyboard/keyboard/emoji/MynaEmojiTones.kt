// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import androidx.core.content.edit
import helium314.keyboard.keyboard.internal.keyboard_parser.getEmojiDefaultVersion
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import kotlinx.serialization.json.Json

/**
 * Myna: the skin tone (or other variant) last picked for each emoji with variants, as Gboard does: pick 👍🏽 once from
 * the long-press popup and the panel, search and emoji suggestions show 👍🏽 from then on. Keyed by the neutral emoji
 * (the first one on its line in `assets/emoji/PEOPLE_AND_BODY.txt`). Without a pick the keyboard's default skin tone
 * applies ([getEmojiDefaultVersion]). Kept in the keyboard's preferences, at most [MAX] emoji; not in incognito.
 */
object MynaEmojiTones {
    private const val PREF = "myna_emoji_tones"
    private const val MAX = 300

    private var cache: LinkedHashMap<String, String>? = null
    /** Any variant (toned or not) -> its neutral emoji; filled by [learnVariants] when the panel loads. */
    private val neutralOf = HashMap<String, String>()

    @Synchronized
    fun learnVariants(neutral: String, variants: Collection<String>) {
        neutralOf[neutral] = neutral
        for (v in variants) neutralOf[v] = neutral
    }

    /** The neutral emoji of [emoji] when it is a known variant, else [emoji] itself. */
    @Synchronized
    fun neutral(emoji: String): String = neutralOf[emoji] ?: emoji

    /** What to show for [emoji]: the variant last picked for it, else the default tone; other emoji as they are. */
    @Synchronized
    fun shown(emoji: String): String {
        val neutral = neutralOf[emoji] ?: emoji
        if (neutral != emoji && emoji != getEmojiDefaultVersion(neutral)) return emoji // already a chosen variant
        return load()[neutral] ?: getEmojiDefaultVersion(neutral)
    }

    @Synchronized
    fun remember(neutral: String, picked: String) {
        if (Settings.getValues().mIncognitoModeEnabled) return
        val map = load()
        map.remove(neutral)
        if (picked != getEmojiDefaultVersion(neutral)) map[neutral] = picked
        while (map.size > MAX) map.remove(map.keys.first())
        val context = Settings.getCurrentContext() ?: return
        runCatching { context.prefs().edit { putString(PREF, Json.encodeToString<Map<String, String>>(map)) } }
    }

    private fun load(): LinkedHashMap<String, String> {
        cache?.let { return it }
        val map = LinkedHashMap<String, String>()
        // no settings context yet: an empty answer for now, never cached (a later pick would overwrite the saved tones)
        val context: Context = Settings.getCurrentContext() ?: return map
        val json = runCatching { context.prefs().getString(PREF, null) }.getOrNull()
        if (!json.isNullOrEmpty()) runCatching { map.putAll(Json.decodeFromString<Map<String, String>>(json)) }
        cache = map
        return map
    }
}
