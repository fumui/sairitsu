package my.fumui.sairitsu.ui

import my.fumui.sairitsu.data.model.LevelItem
import my.fumui.sairitsu.library.LibraryEntry

/**
 * What the downloaded-levels list shows: [entries], the same levels as row [items] (index for index) and their song
 * [groups]. Built off the main thread, as a large library takes a while. Compared by identity, so a state holding
 * thousands of rows stays cheap to compare.
 */
class LibraryRows(val entries: List<LibraryEntry>, val items: List<LevelItem>) {
    val groups: List<LevelGroup> = groupLevels(items)

    /** The entry behind [level], one of [items]. */
    fun entryOf(level: LevelItem): LibraryEntry? {
        val index = items.indexOfFirst { it === level }
        return if (index >= 0) entries[index] else null
    }

    companion object {
        val Empty = LibraryRows(emptyList(), emptyList())
    }
}
