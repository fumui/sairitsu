package my.fumui.sairitsu.debuglog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

class DebugLogStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val root by lazy { File(temp.root, "debuglog") }
    private val store by lazy { DebugLogStore(root) }

    private fun begin(now: Long, level: String = "lvl", pid: Int = 1, resume: Boolean = false) =
        store.begin("https://a.example", level, pid, now, resume)

    private fun sessions() = root.list()!!.sorted()

    @Test
    fun beginReplacesTheLastSession() {
        File(begin(now = 1)!!.dir, "attempt-001.csv").writeText("old")
        begin(now = 2)
        assertEquals(listOf("2"), sessions())
        assertEquals(2L, store.info()!!.startedAt)
    }

    @Test
    fun resumeContinuesTheSameLevel() {
        val first = begin(now = 1, pid = 1)!!
        File(first.dir, "attempt-001.csv").writeText("kept")
        val second = begin(now = 2, pid = 2, resume = true)!!
        assertEquals(listOf("1"), sessions())
        assertEquals("kept", File(second.dir, "attempt-001.csv").readText())
        assertEquals(listOf("1", "2"), second.readAll("pid"))
    }

    @Test
    fun resumeOfAnotherLevelStartsOver() {
        begin(now = 1, level = "one")
        begin(now = 2, level = "two", resume = true)
        assertEquals(listOf("2"), sessions())
    }

    @Test
    fun anOldSessionCannotWriteIntoTheNewOne() {
        val old = begin(now = 1)!!
        val new = begin(now = 2)!!
        old.note("ended", "x")
        assertEquals(listOf("2"), sessions())
        assertNull(new.read("ended"))
    }

    @Test
    fun titleFallsBackToTheLevelName() {
        val session = begin(now = 1)!!
        assertEquals("lvl", store.info()!!.title)
        session.note("title", "夜に\n駆ける")
        assertEquals("夜に 駆ける", store.info()!!.title)
    }

    @Test
    fun exportHoldsTheSummaryAndEveryFile() {
        val session = begin(now = 1)!!
        File(session.dir, "logcat.txt").writeText("log")
        File(session.dir, "attempt-001.csv").writeText("frames")
        val out = ByteArrayOutputStream()
        store.export(out) { "summary of ${it.name}" }
        val entries = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            while (true) entries[(zip.nextEntry ?: break).name] = zip.readBytes().decodeToString()
        }
        assertEquals(listOf("summary.txt", "attempt-001.csv", "logcat.txt", "session.txt"), entries.keys.toList())
        assertEquals("summary of 1", entries["summary.txt"])
        assertEquals("frames", entries["attempt-001.csv"])
        assertEquals("log", entries["logcat.txt"])
        assertEquals(File(session.dir, "session.txt").readText(), entries["session.txt"])
        assertEquals(store.info()!!.bytes, session.dir.listFiles()!!.sumOf { it.length() })
    }

    @Test
    fun exportWithoutASessionFails() {
        assertThrows(IOException::class.java) { store.export(ByteArrayOutputStream()) { "" } }
        assertNull(store.info())
    }

    @Test
    fun anUnwritableRootGivesNoSession() {
        root.writeText("a file where the directory should be")
        assertNull(begin(now = 1))
        assertNull(store.info())
        assertFalse(root.isDirectory)
    }
}
