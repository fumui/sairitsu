package my.fumui.sairitsu.debuglog

import android.content.Context
import android.os.Process
import android.util.Log
import java.io.File

/**
 * The debug log of one gameplay screen. [begin] and [end] may come in any order and from any thread: the screen can be
 * left while its level still loads, and nothing may start after that.
 */
class PlayRecording(
    private val context: Context,
    private val store: DebugLogStore,
    private val server: String,
    private val level: String,
    /** When the screen opened (epoch ms). */
    private val since: Long,
    /** Android ended the app and now reopens this screen: the log goes on where it was. */
    private val resume: Boolean,
) {
    private var recorder: DebugRecorder? = null
    private var ended = false

    /**
     * Starts recording, once; [frames] gets the directory for the frame files. Never throws: the level plays on
     * without a log. Off the main thread.
     */
    @Synchronized
    fun begin(frames: (File) -> Unit) {
        if (ended || recorder != null) return
        try {
            val session = store.begin(server, level, Process.myPid(), since, resume)
            if (session == null) {
                Log.w(TAG, "The debug log can't be written; playing without it")
                return
            }
            CrashReports.install()
            CrashReports.active = session
            frames(session.dir)
            val next = DebugRecorder(context, session, since)
            recorder = next // before it starts: end() stops whatever part of it runs
            next.start()
        } catch (e: Exception) {
            Log.w(TAG, "The debug log did not start: $e")
        }
    }

    @Synchronized
    fun title(title: String) {
        recorder?.session?.note("title", title)
    }

    /** The screen is gone and the native side closed. Off the main thread. */
    @Synchronized
    fun end() {
        ended = true
        val recorder = recorder ?: return
        recorder.stop()
        if (CrashReports.active === recorder.session) CrashReports.active = null
    }

    private companion object {
        const val TAG = "DebugLog"
    }
}
