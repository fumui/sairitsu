package my.fumui.sairitsu.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LevelItemCacheTest {
    private val cache = LevelItemCache { "file:/cache/$it" }

    @Test
    fun convertsAnEntryOnce() {
        val e = entry("a", title = "Alpha").copy(coverKey = "cov")
        val item = cache.itemOf(e)
        assertEquals("Alpha", item.title)
        assertEquals("file:/cache/cov", item.cover?.url)
        assertSame(item, cache.itemOf(e))
    }

    @Test
    fun convertsAnUpdatedEntryAgain() {
        cache.itemOf(entry("a", title = "Alpha"))
        assertEquals("Zeta", cache.itemOf(entry("a", title = "Zeta")).title)
    }

    @Test
    fun sameNameOnAnotherServerIsAnotherItem() {
        cache.itemOf(entry("a", title = "Alpha", server = "one.example"))
        assertEquals("Beta", cache.itemOf(entry("a", title = "Beta", server = "two.example")).title)
        assertEquals("Alpha", cache.itemOf(entry("a", title = "Alpha", server = "one.example")).title)
    }

    @Test
    fun retainDropsTheOtherLevels() {
        val a = entry("a")
        val b = entry("b")
        val itemA = cache.itemOf(a)
        val itemB = cache.itemOf(b)
        cache.retain(setOf(a.key))
        assertSame(itemA, cache.itemOf(a))
        assertNotSame(itemB, cache.itemOf(b))
    }

    @Test
    fun randomCoverKeySkipsLevelsWithoutACover() {
        assertNull(randomCoverKey(emptyList()))
        assertNull(randomCoverKey(listOf(entry("a"))))
        val entries = listOf(entry("a"), entry("b").copy(coverKey = "cov-b"), entry("c").copy(coverKey = "cov-c"))
        repeat(20) { assertTrue(randomCoverKey(entries) in setOf("cov-b", "cov-c")) }
    }
}
