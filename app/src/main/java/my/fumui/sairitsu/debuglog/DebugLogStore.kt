package my.fumui.sairitsu.debuglog

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The kept debug log. [title]: the level's title, or its name until the title is known. */
data class DebugLogInfo(val title: String, val startedAt: Long, val bytes: Long)

/** One recorded play: a directory of files, described by the `key: value` lines of its `session.txt`. */
class DebugSession internal constructor(val dir: File) {
    private val notes = File(dir, "session.txt")

    /**
     * Appends `key: value` (newlines in [value] become spaces). Does nothing once the directory is gone: a newer play
     * replaced it. Never throws.
     */
    fun note(key: String, value: String) {
        try {
            if (dir.isDirectory) write(key, value)
        } catch (e: IOException) {
            // Full storage, or the directory went away: the note is lost.
        }
    }

    @Synchronized
    internal fun write(key: String, value: String) = notes.appendText("$key: ${value.replace(NEWLINES, " ")}\n")

    /** The last value noted for [key], or null. */
    fun read(key: String): String? = readAll(key).lastOrNull()

    /** Every value noted for [key], oldest first. */
    fun readAll(key: String): List<String> = try {
        notes.readLines().filter { it.startsWith("$key: ") }.map { it.removePrefix("$key: ") }
    } catch (e: IOException) {
        emptyList()
    }

    private companion object {
        val NEWLINES = Regex("[\\r\\n]+")
    }
}

/** Keeps the debug log of the latest play under [root], in a directory named after its start (epoch ms). */
class DebugLogStore(private val root: File) {
    /**
     * A new session in `root/<now>`, after which every other session is deleted. With [resume], the latest session is
     * continued instead when it is for the same [server] and [level]. Null when it can't be written.
     */
    @Synchronized
    fun begin(server: String, level: String, pid: Int, now: Long, resume: Boolean = false): DebugSession? {
        if (resume) {
            latest()?.takeIf { it.read("server") == server && it.read("level") == level }?.let { session ->
                session.note("resumed", now.toString())
                session.note("pid", pid.toString())
                return session
            }
        }
        val dir = File(root, now.toString())
        val session = DebugSession(dir)
        try {
            if (!dir.mkdirs() && !dir.isDirectory) return null
            session.write("server", server)
            session.write("level", level)
            session.write("started", now.toString())
            session.write("pid", pid.toString())
        } catch (e: IOException) {
            dir.deleteRecursively()
            return null
        }
        root.listFiles()?.forEach { if (it != dir) it.deleteRecursively() }
        return session
    }

    fun latest(): DebugSession? = root.listFiles()
        ?.filter { it.isDirectory && it.name.toLongOrNull() != null }
        ?.maxByOrNull { it.name.toLong() }
        ?.let(::DebugSession)

    fun info(): DebugLogInfo? {
        val session = latest() ?: return null
        return DebugLogInfo(
            title = session.read("title") ?: session.read("level") ?: "",
            startedAt = session.dir.name.toLong(),
            bytes = files(session).sumOf { it.length() },
        )
    }

    /**
     * Writes a zip with `summary.txt` ([summary] of the session's directory) first, then every file of the latest
     * session. Throws [IOException], also when there is no session.
     */
    fun export(out: OutputStream, summary: (File) -> String) {
        val session = latest() ?: throw IOException("no debug log")
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("summary.txt"))
            zip.write(summary(session.dir).encodeToByteArray())
            for (file in files(session)) {
                zip.putNextEntry(ZipEntry(file.name))
                file.inputStream().use { it.copyTo(zip) }
            }
        }
    }

    private fun files(session: DebugSession): List<File> =
        session.dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
}
