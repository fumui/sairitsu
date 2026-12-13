package my.fumui.sairitsu.debuglog

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException

/** What ended the app during a recorded play: the stack trace of a Kotlin crash, and Android's own report afterwards. */
object CrashReports {
    private const val TAG = "DebugLog"
    private var installed = false

    /** The session being recorded, which a crash is written into. */
    @Volatile
    var active: DebugSession? = null

    /** Writes the stack trace of an uncaught exception into [active]; the app then crashes as it would without this. */
    @Synchronized
    fun install() {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                active?.let { File(it.dir, "java-crash.txt").writeText("thread: ${thread.name}\n${error.stackTraceToString()}") }
            } catch (e: Throwable) {
                // The crash itself matters more.
            } finally {
                previous?.uncaughtException(thread, error)
            }
        }
    }

    /**
     * Adds Android's report (`exit-<pid>.txt`, and its trace when there is one) about every process that ended while it
     * recorded [store]'s latest session. Cheap when there is nothing to add; off the main thread.
     */
    @Synchronized
    fun collect(context: Context, store: DebugLogStore) {
        if (Build.VERSION.SDK_INT < 30) return
        val session = store.latest() ?: return
        if (session.read("ended") != null) return
        val pids = session.readAll("pid").mapNotNull { it.toIntOrNull() }.filter { it != Process.myPid() }
        if (pids.isEmpty()) return
        try {
            val started = session.dir.name.toLong()
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, 0, 0)
                .filter { it.pid in pids && it.timestamp >= started }
                .forEach { write(session, it) }
        } catch (e: Exception) { // a broken report must not keep the app from starting
            Log.w(TAG, "Could not read why the app ended: $e")
        }
    }

    @RequiresApi(30)
    private fun write(session: DebugSession, info: ApplicationExitInfo) {
        val text = File(session.dir, "exit-${info.pid}.txt")
        if (!text.exists()) {
            text.writeText(
                "reason: ${reason(info.reason)}\nstatus: ${info.status}\nimportance: ${info.importance}\n" +
                    "pss: ${info.pss} kB\nrss: ${info.rss} kB\ntime: ${info.timestamp}\ndescription: ${info.description}\n",
            )
        }
        // Android may add the trace a little after the report.
        val trace = File(session.dir, "exit-${info.pid}-trace.bin")
        if (trace.exists()) return
        try {
            info.traceInputStream?.use { from -> trace.outputStream().use { from.copyTo(it) } }
        } catch (e: IOException) {
            trace.delete()
            throw e
        }
    }

    @RequiresApi(30)
    private fun reason(code: Int): String = when (code) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "reason $code"
    }
}
