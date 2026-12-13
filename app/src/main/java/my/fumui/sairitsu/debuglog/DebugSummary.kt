package my.fumui.sairitsu.debuglog

import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** What held a slow frame up, as far as the app can tell. */
enum class SlowCause(val label: String) {
    CpuWait("waiting for the CPU"),
    Audio("waiting for the sound output"),
    Logic("game logic"),
    Drawing("drawing"),
    Display("waiting for the display or GPU"),
    WokenLate("woken late by the system"),
    Gpu("GPU finished late"),
    ShownLate("shown late by the system"),
    SlowScreen("the screen ran at a lower rate"),
    TimeJump("game time jumped (audio clock)"),
}

/** Slow frames less than 1 s apart: where in the song (ms), how many, the longest, and the cause that cost the most time. */
data class SlowMoment(val timeMs: Long, val frames: Int, val worstMs: Double, val cause: SlowCause)

/** One attempt file. [periodUs]: the usual time between two frames; [lost]: lines the recorder had no room for. */
data class AttemptStats(val frames: Int, val periodUs: Long, val moments: List<SlowMoment>, val lost: Long)

/**
 * Reads a debug log's files into the text at the front of an export. The attempt files' format is described in
 * runtime/src/util/frame_log.h.
 */
object DebugSummary {
    private const val MOMENT_GAP_US = 1_000_000L
    private const val MAX_MOMENTS = 50
    private const val FRAME_COLUMNS = 20 // the kind and 19 values

    private class Frame(
        val number: Long,
        val vsync: Long,
        /** The screen's time between two frames, as it was then; -1 before Android 13. */
        val screen: Long,
        /** When it was expected on screen, after its vsync. Before Android 13 (-1): the attempt's usual delay. */
        var present: Long,
        val late: Long,
        val audio: Long,
        val step: Long,
        val drawing: Long,
        val swap: Long,
        val wait: Long,
        val timeMs: Long,
        val delta: Long,
        /** Nothing broke the run (a pause, lost lines) between the frame before and this one. */
        val follows: Boolean,
    ) {
        var gpuDone = -1L
        var shown = -1L
    }

    private class Slow(val frame: Frame, val us: Long, val cause: SlowCause)

    /** The frames of one attempt file and its slow moments. Lines that don't parse (a crash cut the last one) are skipped. */
    fun analyse(lines: Sequence<String>): AttemptStats {
        val frames = ArrayList<Frame>()
        var lost = 0L
        var follows = false
        for (line in lines) {
            if (line.isEmpty() || line[0] == '#') continue
            val parts = line.split(',')
            when (parts[0]) {
                "F" -> readFrame(parts, follows)?.let {
                    frames += it
                    follows = true
                }
                "P" -> if (parts.size == 4) {
                    val number = parts[1].toLongOrNull()
                    // The times of a frame come a few frames after it.
                    val index = (frames.lastIndex downTo maxOf(0, frames.size - 64)).firstOrNull { frames[it].number == number }
                    if (index != null) {
                        frames[index].gpuDone = parts[2].toLongOrNull() ?: -1
                        frames[index].shown = parts[3].toLongOrNull() ?: -1
                    }
                }
                "E" -> {
                    follows = false
                    if (parts.size == 4 && parts[3] == "lost") lost += parts[2].toLongOrNull() ?: 0
                }
            }
        }
        val pairs = (1 until frames.size).filter { frames[it].follows }
        if (pairs.isEmpty()) return AttemptStats(frames.size, 0, emptyList(), lost)
        val period = pairs.map { frames[it].vsync - frames[it - 1].vsync }.sorted()[pairs.size / 2]
        val delays = frames.filter { it.shown > 0 }.map { it.shown - it.vsync }.sorted()
        if (delays.isNotEmpty()) frames.filter { it.present <= 0 }.forEach { it.present = delays[delays.size / 2] }
        return AttemptStats(frames.size, period, moments(pairs.mapNotNull { slow(frames[it - 1], frames[it], period) }, period), lost)
    }

    private fun readFrame(parts: List<String>, follows: Boolean): Frame? {
        if (parts.size != FRAME_COLUMNS) return null
        fun value(column: Int) = parts[column].toLongOrNull()
        return Frame(
            number = value(1) ?: return null,
            vsync = value(2) ?: return null,
            screen = value(3) ?: return null,
            present = value(4) ?: return null,
            late = value(5) ?: return null,
            audio = value(6) ?: return null,
            step = value(7) ?: return null,
            drawing = (value(8) ?: return null) + (value(9) ?: return null),
            swap = value(10) ?: return null,
            wait = value(12) ?: return null,
            timeMs = value(14) ?: return null,
            delta = value(15) ?: return null,
            follows = follows,
        )
    }

    /** Why frame [b] came late after [a], or null when it didn't. */
    private fun slow(a: Frame, b: Frame, period: Long): Slow? {
        val gap = b.vsync - a.vsync
        val due = maxOf(period, a.screen, b.screen)
        if (2 * gap > 3 * due) return Slow(b, gap, causeOfGap(a, b, gap, due))
        if (a.shown > 0 && b.shown > 0) {
            val shownGap = b.shown - a.shown
            // The screen's gap for a missed refresh can come many frames after the miss, which is counted already. Only a
            // frame that missed its expected time is late on its own.
            if (2 * shownGap > 3 * due && 2 * (b.shown - b.vsync - b.present) > due) {
                return Slow(b, shownGap, if (b.gpuDone - b.vsync > 2 * due) SlowCause.Gpu else SlowCause.ShownLate)
            }
        }
        val jump = abs(b.delta - gap)
        if (b.timeMs >= 0 && jump > due) return Slow(b, jump, SlowCause.TimeJump)
        return if (2 * gap > 3 * period) Slow(b, gap, SlowCause.SlowScreen) else null
    }

    /**
     * The next frame is asked for when one ends, so a frame that ends after the next vsync misses a refresh. Then the
     * longest part of [a] is the cause; when [a] ended in time, the system didn't wake us.
     */
    private fun causeOfGap(a: Frame, b: Frame, gap: Long, due: Long): SlowCause {
        // b's wait covers the time since a began.
        if (2 * b.wait >= gap - due) return SlowCause.CpuWait
        val parts = listOf(
            SlowCause.WokenLate to a.late,
            SlowCause.Audio to a.audio,
            SlowCause.Logic to a.step,
            SlowCause.Drawing to a.drawing,
            SlowCause.Display to a.swap,
        )
        val busy = parts.sumOf { it.second }
        // 9/10: on the tablet, frames that end just before the vsync miss it too.
        return if (10 * busy >= 9 * due && 2 * busy >= gap) parts.maxBy { it.second }.first else SlowCause.WokenLate
    }

    /** A slow screen gets moments of its own: it can last for minutes and would hide a stutter in between. */
    private fun moments(slow: List<Slow>, period: Long): List<SlowMoment> {
        val (screen, others) = slow.partition { it.cause == SlowCause.SlowScreen }
        return (groups(screen) + groups(others)).sortedBy { it.first().frame.vsync }.map { group ->
            val cause = group.groupBy { it.cause }.maxBy { (_, frames) -> frames.sumOf { it.us - period } }.key
            SlowMoment(group.first().frame.timeMs, group.size, group.maxOf { it.us } / 1000.0, cause)
        }
    }

    private fun groups(slow: List<Slow>): List<List<Slow>> {
        val groups = ArrayList<MutableList<Slow>>()
        for (s in slow) {
            val last = groups.lastOrNull()
            if (last != null && s.frame.vsync - last.last().frame.vsync < MOMENT_GAP_US) last += s else groups += mutableListOf(s)
        }
        return groups
    }

    /** The summary of the session in [dir]. A file that can't be read gives a line saying so. */
    fun write(dir: File): String = buildString {
        fun section(file: File, text: () -> String) = try {
            append(text())
        } catch (e: IOException) {
            append("${file.name} can't be read: ${e.message}\n")
        }

        val files = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
        append("Sairitsu debug log\n\n")
        val notes = File(dir, "session.txt")
        section(notes) { notes.readText() }
        append("\nSlow moments: where in the song, the longest frame, how many slow frames, the likely cause\n")
        files.filter { it.name.startsWith("attempt-") }.forEach { file ->
            section(file) { attempt(file.name.filter(Char::isDigit).toInt(), file.useLines(block = ::analyse)) }
        }
        File(dir, "system.csv").takeIf { it.isFile }?.let { file -> section(file) { "\n" + system(file) } }
        files.filter { it.name == "java-crash.txt" || (it.name.startsWith("exit-") && it.extension == "txt") }.forEach { file ->
            section(file) { "\n${file.name}\n${file.readText()}" }
        }
    }

    private fun attempt(number: Int, stats: AttemptStats): String = buildString {
        append("\nAttempt $number: ${count(stats.frames, "frame")}")
        if (stats.periodUs > 0) append(", ${(1_000_000.0 / stats.periodUs).roundToInt()} Hz")
        append(if (stats.moments.isEmpty()) ", no slow moments\n" else ", ${count(stats.moments.size, "slow moment")}\n")
        if (stats.lost > 0) append("  ${count(stats.lost.toInt(), "line")} lost by the recorder\n")
        val worst = stats.moments.sortedByDescending { it.worstMs }.take(MAX_MOMENTS).toSet()
        if (worst.size < stats.moments.size) append("  The worst ${worst.size}:\n")
        stats.moments.filter { it in worst }.forEach {
            append("  ${songTime(it.timeMs)}  ${"%.1f".format(Locale.ROOT, it.worstMs)} ms  ${count(it.frames, "frame")}  ${it.cause.label}\n")
        }
    }

    private fun count(n: Int, what: String) = if (n == 1) "1 $what" else "$n ${what}s"

    /** "1:23.4", from the music time. */
    private fun songTime(ms: Long): String {
        val tenths = abs(ms) / 100
        return "%s%d:%02d.%d".format(Locale.ROOT, if (ms < 0) "-" else "", tenths / 600, tenths / 10 % 60, tenths % 10)
    }

    private fun system(file: File): String = file.useLines { lines ->
        val rows = lines.iterator()
        val columns = if (rows.hasNext()) rows.next().split(',') else emptyList()
        var thermal: Long? = null
        var memory: Long? = null
        var firstGc: Long? = null
        var lastGc: Long? = null
        for (row in rows) {
            val parts = row.split(',')
            fun value(name: String) = parts.getOrNull(columns.indexOf(name))?.toLongOrNull()
            value("thermal_status")?.let { thermal = maxOf(thermal ?: it, it) }
            value("avail_mem_mb")?.let { memory = minOf(memory ?: it, it) }
            value("gc_blocking_count")?.let {
                if (firstGc == null) firstGc = it
                lastGc = it
            }
        }
        buildString {
            thermal?.let { append("Highest thermal status: $it (0 is cool, 3 and up is throttled)\n") }
            memory?.let { append("Lowest free memory: $it MB\n") }
            lastGc?.let { append("Blocking garbage collections: ${it - (firstGc ?: it)}\n") }
        }
    }
}
