package my.fumui.sairitsu.debuglog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DebugSummaryTest {
    @get:Rule
    val temp = TemporaryFolder()

    /** A frame 8333 µs after the one before, with 1000 µs in each part of its work, unless a test changes it. */
    private data class Frame(
        val number: Int,
        var vsync: Long,
        var timeMs: Long,
        var late: Long = 300,
        var audio: Long = 0,
        var step: Long = 1000,
        var build: Long = 1000,
        var draw: Long = 1000,
        var swap: Long = 1000,
        var wait: Long = 0,
        var delta: Long = PERIOD,
        var period: Long = PERIOD,
        var present: Long = 16_000,
    ) {
        fun line() = "F,$number,$vsync,$period,$present,$late,$audio,$step,$build,$draw,$swap,3000,$wait,5,$timeMs,$delta,400,0,0,0"
    }

    private fun steady(count: Int, fromMs: Long = 0) =
        List(count) { i -> Frame(i + 1, 1_000_000 + i * PERIOD, fromMs + i * PERIOD / 1000) }

    /** Puts [gap] µs before frame [index]; the later frames keep their distance and the game time follows the clock. */
    private fun List<Frame>.gapBefore(index: Int, gap: Long) = apply {
        for (i in index until size) {
            this[i].vsync += gap - PERIOD
            this[i].timeMs += (gap - PERIOD) / 1000
        }
        this[index].delta = gap
    }

    private fun analyse(lines: List<String>) = DebugSummary.analyse(HEADER.asSequence() + lines)

    private fun analyseFrames(frames: List<Frame>) = analyse(frames.map { it.line() })

    @Test
    fun aSteadyRunHasNoMoments() {
        assertEquals(AttemptStats(600, PERIOD, emptyList(), 0), analyseFrames(steady(600)))
    }

    @Test
    fun namesTheCauseOfALongFrame() {
        fun cause(change: (before: Frame, long: Frame) -> Unit): SlowMoment {
            val frames = steady(600).gapBefore(300, 50_000)
            change(frames[299], frames[300])
            return analyseFrames(frames).moments.single()
        }
        val atMs = steady(600).gapBefore(300, 50_000)[300].timeMs
        assertEquals(SlowMoment(atMs, 1, 50.0, SlowCause.CpuWait), cause { _, b -> b.wait = 30_000 })
        assertEquals(SlowMoment(atMs, 1, 50.0, SlowCause.Audio), cause { a, _ -> a.audio = 40_000 })
        assertEquals(SlowMoment(atMs, 1, 50.0, SlowCause.Logic), cause { a, _ -> a.step = 40_000 })
        assertEquals(SlowMoment(atMs, 1, 50.0, SlowCause.Drawing), cause { a, _ -> a.draw = 40_000 })
        assertEquals(SlowMoment(atMs, 1, 50.0, SlowCause.Display), cause { a, _ -> a.swap = 40_000 })
        assertEquals(SlowMoment(atMs, 1, 50.0, SlowCause.WokenLate), cause { _, _ -> })
    }

    @Test
    fun aFrameOverItsTimeIsOurs() {
        fun cause(change: (Frame) -> Unit): SlowCause {
            val frames = steady(600).gapBefore(300, 2 * PERIOD)
            change(frames[299])
            return analyseFrames(frames).moments.single().cause
        }
        // 9.1 ms in all, no single part long.
        assertEquals(SlowCause.Drawing, cause { it.late = 500; it.step = 3600; it.build = 1800; it.draw = 2200 })
        // 6.3 ms: done in time, so the missed refresh isn't the game logic's.
        assertEquals(SlowCause.WokenLate, cause { it.step = 4500; it.build = 250; it.draw = 250 })
    }

    @Test
    fun groupsSlowFramesIntoMoments() {
        val frames = steady(3000)
        frames.gapBefore(1200, 30_000).gapBefore(1260, 40_000).gapBefore(2400, 20_000) // 10 s, 10.5 s, 20 s
        frames[1259].step = 35_000
        val moments = analyseFrames(frames).moments
        assertEquals(listOf(2, 1), moments.map { it.frames })
        assertEquals(listOf(frames[1200].timeMs, frames[2400].timeMs), moments.map { it.timeMs })
        assertEquals(listOf(40.0, 20.0), moments.map { it.worstMs })
        assertEquals(listOf(SlowCause.Logic, SlowCause.WokenLate), moments.map { it.cause })
    }

    @Test
    fun aMomentTakesTheCauseThatCostTheMostTime() {
        val frames = steady(600)
        for (i in 300..306 step 2) frames.gapBefore(i, 2 * PERIOD)
        frames[299].swap = 9000
        for (i in listOf(301, 303, 305)) frames[i].step = 9000
        assertEquals(
            listOf(SlowMoment(frames[300].timeMs, 4, 16.666, SlowCause.Logic)),
            analyseFrames(frames).moments,
        )
    }

    @Test
    fun saysWhenTheScreenSlowedDown() {
        val frames = steady(600)
        for (i in 300 until 360) frames.gapBefore(i, 2 * PERIOD)[i].period = 2 * PERIOD
        assertEquals(
            listOf(SlowMoment(frames[300].timeMs, 60, 16.666, SlowCause.SlowScreen)),
            analyseFrames(frames).moments,
        )
    }

    @Test
    fun aSlowScreenDoesNotHideAStutter() {
        val frames = steady(600)
        for (i in 200 until 400) frames.gapBefore(i, if (i == 300) 100_000 else 2 * PERIOD)[i].period = 2 * PERIOD
        frames[299].step = 90_000
        assertEquals(
            listOf(
                SlowMoment(frames[200].timeMs, 199, 16.666, SlowCause.SlowScreen),
                SlowMoment(frames[300].timeMs, 1, 100.0, SlowCause.Logic),
            ),
            analyseFrames(frames).moments,
        )
    }

    @Test
    fun aPauseIsNotAStutter() {
        val frames = steady(600).gapBefore(300, 60_000_000)
        frames[300].delta = PERIOD
        val lines = frames.map { it.line() }.toMutableList()
        lines.addAll(300, listOf("E,3500000,2491,pause", "E,63400000,2491,resume"))
        assertEquals(AttemptStats(600, PERIOD, emptyList(), 0), analyse(lines))
    }

    @Test
    fun findsFramesShownLate() {
        fun run(gpuAfter: Long): List<SlowMoment> {
            val lines = mutableListOf<String>()
            val frames = steady(600)
            // Shown 20 ms after the vsync; from frame 300 on two frames later than before.
            fun shown(i: Int) = frames[i].vsync + 20_000 + if (i >= 300) 16_667 else 0
            frames.forEachIndexed { i, frame ->
                lines += frame.line()
                if (i >= 4) lines += "P,${frames[i - 4].number},${frames[i - 4].vsync + if (i - 4 == 300) gpuAfter else 5000L},${shown(i - 4)}"
            }
            return analyse(lines).moments
        }
        val atMs = steady(600)[300].timeMs
        assertEquals(listOf(SlowMoment(atMs, 1, 25.0, SlowCause.ShownLate)), run(gpuAfter = 5000))
        assertEquals(listOf(SlowMoment(atMs, 1, 25.0, SlowCause.Gpu)), run(gpuAfter = 20_000))
    }

    @Test
    fun aMissedRefreshCountsOnce() {
        val frames = steady(600).gapBefore(300, 2 * PERIOD)
        frames[299].step = 9000
        // The frames after the miss reach the screen a refresh early, until the screen's own gap follows at frame 305.
        val lines = frames.flatMapIndexed { i, f ->
            listOf(f.line(), "P,${f.number},${f.vsync + 5000},${f.vsync + 16_000 - if (i in 300 until 305) PERIOD else 0}")
        }
        assertEquals(listOf(SlowMoment(frames[300].timeMs, 1, 16.666, SlowCause.Logic)), analyse(lines).moments)
    }

    @Test
    fun anOlderAndroidDoesNotTellTheScreensTimes() {
        val frames = steady(600).gapBefore(300, 2 * PERIOD)
        frames[299].step = 9000
        frames.forEach { it.period = -1; it.present = -1 }
        // Frame 305 is the miss seen on the screen; frame 500 reaches it late on its own.
        val lines = frames.flatMapIndexed { i, f ->
            val off = if (i in 300 until 305) -PERIOD else if (i >= 500) PERIOD else 0
            listOf(f.line(), "P,${f.number},${f.vsync + 5000},${f.vsync + 24_000 + off}")
        }
        assertEquals(
            listOf(
                SlowMoment(frames[300].timeMs, 1, 16.666, SlowCause.Logic),
                SlowMoment(frames[500].timeMs, 1, 16.666, SlowCause.ShownLate),
            ),
            analyse(lines).moments,
        )
    }

    @Test
    fun unknownShownTimesAreIgnored() {
        val lines = steady(600).flatMap { listOf(it.line(), "P,${it.number},-1,-1") }
        assertEquals(emptyList<SlowMoment>(), analyse(lines).moments)
    }

    @Test
    fun findsAGameTimeJump() {
        val playing = steady(600, fromMs = 5000)
        playing[300].delta = 40_000
        val moment = analyseFrames(playing).moments.single()
        assertEquals(SlowCause.TimeJump, moment.cause)
        assertEquals(31.667, moment.worstMs, 0.001)

        val beforeTheSong = steady(100, fromMs = -1500) // the clock settles while the music hasn't begun
        beforeTheSong[50].delta = 40_000
        assertEquals(emptyList<SlowMoment>(), analyseFrames(beforeTheSong).moments)
    }

    @Test
    fun ignoresATornLastLine() {
        val lines = steady(600).map { it.line() }.toMutableList()
        lines[599] = "F,600,12"
        assertEquals(AttemptStats(599, PERIOD, emptyList(), 0), analyse(lines))
    }

    @Test
    fun countsLostLines() {
        val lines = steady(600).map { it.line() }.toMutableList()
        lines.add(300, "E,5,37,lost")
        assertEquals(AttemptStats(600, PERIOD, emptyList(), 37), analyse(lines))
    }

    @Test
    fun anAttemptWithoutFramesHasNoPeriod() {
        assertEquals(AttemptStats(0, 0, emptyList(), 0), analyse(listOf("E,5,-2000,start")))
    }

    @Test
    fun writesTheWholeSession() {
        fun file(name: String, lines: List<String>) = File(temp.root, name).writeText(lines.joinToString("\n", postfix = "\n"))
        file("session.txt", listOf("level: lvl", "title: 夜に駆ける"))
        file("attempt-001.csv", HEADER + steady(600).map { it.line() })
        val second = steady(600, fromMs = 80_000).gapBefore(300, 50_000)
        second[299].step = 40_000
        second[300].timeMs = 83_400
        file("attempt-002.csv", HEADER + second.map { it.line() })
        file(
            "system.csv",
            listOf("mono_us,wall_ms,thermal_status,avail_mem_mb,gc_blocking_count", "1,1,0,900,3", "2,2,2,700,3", "3,3,1,,5"),
        )
        file("exit-12.txt", listOf("reason: CRASH_NATIVE"))

        val text = DebugSummary.write(temp.root)
        assertTrue(text, "title: 夜に駆ける" in text)
        assertTrue(text, "Attempt 1: 600 frames, 120 Hz, no slow moments" in text)
        assertTrue(text, "Attempt 2: 600 frames, 120 Hz, 1 slow moment" in text)
        assertTrue(text, "1:23.4  50.0 ms  1 frame  game logic" in text)
        assertTrue(text, "Highest thermal status: 2" in text)
        assertTrue(text, "Lowest free memory: 700 MB" in text)
        assertTrue(text, "Blocking garbage collections: 2" in text)
        assertTrue(text, "reason: CRASH_NATIVE" in text)
    }

    private companion object {
        const val PERIOD = 8333L
        val HEADER = listOf(
            "#F,frame,vsync_us,period_us,present_us,late_us,audio_us,step_us,build_us,draw_us,swap_us,cpu_us,wait_us,core,time_ms," +
                "delta_us,sprites,touches,xruns,dropped",
            "#P,frame,gpu_done_us,shown_us",
            "#E,mono_us,time_ms,what",
        )
    }
}
