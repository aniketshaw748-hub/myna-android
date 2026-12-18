// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

/**
 * Myna: the emoji panel's one continuous list (Gboard's layout), as a plain model without Android so it is unit tested
 * ([MynaEmojiGridTest]). Every section is a header row (full width) followed by its emoji, [columns] per row; an empty
 * section (Recents before the first pick) shows one "empty" row instead.
 *
 * [MynaEmojiPanel] draws it with a RecyclerView + GridLayoutManager: [spanSize] gives the header and empty rows the
 * full width, [sectionAt] tells which category icon to select while scrolling, and [headerPosition] is where a tap
 * on a category icon jumps to.
 */
class MynaEmojiGrid<S>(sections: List<Pair<S, List<String>>>, val columns: Int) {
    sealed class Item<S> {
        abstract val section: S
        data class Header<S>(override val section: S) : Item<S>()
        data class Empty<S>(override val section: S) : Item<S>()
        data class Emoji<S>(override val section: S, val emoji: String) : Item<S>()
    }

    val items: List<Item<S>>
    val sections: List<S> = sections.map { it.first }
    private val headerPositions: IntArray

    init {
        require(columns > 0)
        val list = ArrayList<Item<S>>(sections.sumOf { it.second.size } + sections.size * 2)
        headerPositions = IntArray(sections.size)
        sections.forEachIndexed { i, (section, emojis) ->
            headerPositions[i] = list.size
            list.add(Item.Header(section))
            if (emojis.isEmpty()) list.add(Item.Empty(section))
            else emojis.forEach { list.add(Item.Emoji(section, it)) }
        }
        items = list
    }

    val size: Int get() = items.size

    /** Grid columns taken by the item at [position]: headers and the empty row take the whole row. */
    fun spanSize(position: Int): Int = if (items.getOrNull(position) is Item.Emoji) 1 else columns

    /** Adapter position of the header of [section], or -1 when the section is not shown. */
    fun headerPosition(section: S): Int {
        val i = sections.indexOf(section)
        return if (i < 0) -1 else headerPositions[i]
    }

    /** The section the item at [position] belongs to (clamped to the list), or null for an empty grid. */
    fun sectionAt(position: Int): S? {
        if (items.isEmpty()) return null
        return items[position.coerceIn(0, items.size - 1)].section
    }

    /**
     * The section to mark as selected while the list shows [firstVisible] to [lastVisible]: the section of the top
     * row, except at the very end of the list, where the last section is chosen even if its header scrolled in below
     * the top (so a tap on the last icon, which cannot bring its header to the top, still shows that icon selected).
     */
    fun selectedSection(firstVisible: Int, lastVisible: Int, atEnd: Boolean): S? {
        if (items.isEmpty() || firstVisible < 0) return null
        if (atEnd && lastVisible >= 0) {
            val lastHeader = headerPositions.last()
            if (lastHeader in firstVisible..lastVisible) return sections.last()
        }
        return sectionAt(firstVisible)
    }
}
