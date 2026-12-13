package my.fumui.sairitsu.debuglog

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Fills [session] while a level is played, besides the frames the native side writes: the app's own log (from [since],
 * epoch ms, on) and the device's state every second.
 */
class DebugRecorder(private val context: Context, val session: DebugSession, private val since: Long) {
    private val sampler = SystemSampler(context, File(session.dir, "system.csv"))
    private var logcat: java.lang.Process? = null
    private var stopped = false

    @Synchronized
    fun start() {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        session.note("app", "${info.versionName} (${info.versionCode})")
        session.note("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        session.note("android", "${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})")
        // The frames are on the monotonic clock, the app's log on the wall clock.
        session.note("clock", "mono_us=${System.nanoTime() / 1000} wall_ms=${System.currentTimeMillis()}")
        sampler.start()
        startLogcat()
    }

    /** Ends the recording; the files stay. Waits a moment for the last log lines, so not on the main thread. */
    @Synchronized
    fun stop() {
        if (stopped) return
        stopped = true
        sampler.stop()
        logcat?.let {
            Thread.sleep(LOGCAT_TAIL_MS)
            it.destroy()
        }
        session.note("ended", System.currentTimeMillis().toString())
    }

    // An app may read its own lines without a permission. logcat writes the file itself, so a crash of the app loses
    // nothing that was logged.
    private fun startLogcat() {
        val from = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date(since))
        try {
            logcat = ProcessBuilder(
                "logcat", "--pid=${Process.myPid()}", "-b", "main,system,crash", "-v", "threadtime", "-v", "year", "-T", from,
                "-f", File(session.dir, "logcat.txt").path, "-r", "2048", "-n", "3",
            ).redirectErrorStream(true).redirectOutput(File("/dev/null")).start()
        } catch (e: IOException) {
            Log.w(TAG, "No app log in the debug log: $e")
        }
    }

    private companion object {
        const val TAG = "DebugLog"
        const val LOGCAT_TAIL_MS = 300L
    }
}
