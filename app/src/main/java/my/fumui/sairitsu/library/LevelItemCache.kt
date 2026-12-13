package my.fumui.sairitsu.library

import my.fumui.sairitsu.data.LevelKey
import my.fumui.sairitsu.data.model.LevelItem
import java.util.concurrent.ConcurrentHashMap

/**
 * Each downloaded level's [LevelItem], converted once and kept while the app runs: converting a library of thousands
 * takes long enough to notice every time Play opens. [uriOf] gives a resource key's `file:` URI. Safe from any thread.
 */
class LevelItemCache(private val uriOf: (String) -> String) {
    private class Cached(val entry: LibraryEntry, val item: LevelItem)

    private val items = ConcurrentHashMap<LevelKey, Cached>()

    /** [entry] as a list row; the same instance until the entry changes. */
    fun itemOf(entry: LibraryEntry): LevelItem {
        val key = entry.key
        items[key]?.let { if (it.entry == entry) return it.item }
        return entry.toLevelItem(uriOf).also { items[key] = Cached(entry, it) }
    }

    /** Drops every level not in [keys] (deleted ones). */
    fun retain(keys: Set<LevelKey>) {
        items.keys.retainAll(keys)
    }
}
