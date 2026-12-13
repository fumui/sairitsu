package my.fumui.sairitsu.debuglog

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.util.Log
import android.view.Display
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Writes the device's state into [file] once a second, on its own background thread: heat, battery, memory, garbage
 * collections, refresh rate, CPU speeds. What the device doesn't tell is an empty field.
 */
class SystemSampler(context: Context, private val file: File) {
    private val context = context.applicationContext
    private val power = this.context.getSystemService(PowerManager::class.java)
    private val activities = this.context.getSystemService(ActivityManager::class.java)
    private val display = this.context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private val battery = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
    private val cpus = List(MAX_CPU_POLICIES) { File("/sys/devices/system/cpu/cpufreq/policy$it/scaling_cur_freq") }
        .filter { readOrNull(it) != null }

    private var headroom = ""
    private var worker: Thread? = null

    fun start() {
        worker = thread(name = "debug-sampler", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try {
                file.appendText(HEADER + "\n")
                var second = 0
                while (!Thread.currentThread().isInterrupted) {
                    file.appendText(row(second++) + "\n")
                    Thread.sleep(1000)
                }
            } catch (e: InterruptedException) {
                // stop()
            } catch (e: Exception) { // full storage, or a system service that failed: the level goes on without samples
                Log.w(TAG, "The system samples stopped: $e")
            }
        }
    }

    fun stop() {
        worker?.interrupt()
        worker = null
    }

    private fun row(second: Int): String {
        // The platform limits how often the forecast may be asked for.
        if (Build.VERSION.SDK_INT >= 30 && second % HEADROOM_EVERY == 0) {
            headroom = power.getThermalHeadroom(HEADROOM_SECONDS).takeUnless { it.isNaN() }?.let { "%.3f".format(Locale.ROOT, it) } ?: ""
        }
        val charge = context.registerReceiver(null, battery)
        val memory = ActivityManager.MemoryInfo().also(activities::getMemoryInfo)
        val java = Runtime.getRuntime()
        return listOf(
            System.nanoTime() / 1000,
            System.currentTimeMillis(),
            if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else "",
            headroom,
            charge?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: "",
            charge?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: "",
            charge?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { if (it != 0) 1 else 0 } ?: "",
            if (power.isPowerSaveMode) 1 else 0,
            memory.availMem / (1024 * 1024),
            if (memory.lowMemory) 1 else 0,
            (java.totalMemory() - java.freeMemory()) / 1024,
            Debug.getNativeHeapAllocatedSize() / 1024,
            Debug.getRuntimeStat("art.gc.gc-count") ?: "",
            Debug.getRuntimeStat("art.gc.gc-time") ?: "",
            Debug.getRuntimeStat("art.gc.blocking-gc-count") ?: "",
            Debug.getRuntimeStat("art.gc.blocking-gc-time") ?: "",
            display?.refreshRate?.let { "%.1f".format(Locale.ROOT, it) } ?: "",
            cpus.joinToString("|") { readOrNull(it) ?: "" },
        ).joinToString(",")
    }

    private fun readOrNull(file: File): String? = try {
        file.readText().trim()
    } catch (e: IOException) {
        null
    }

    private companion object {
        const val TAG = "DebugLog"
        const val MAX_CPU_POLICIES = 16
        const val HEADROOM_EVERY = 10
        const val HEADROOM_SECONDS = 10
        const val HEADER = "mono_us,wall_ms,thermal_status,thermal_headroom,battery_temp_dc,battery_pct,charging,power_save," +
            "avail_mem_mb,low_memory,java_heap_kb,native_heap_kb,gc_count,gc_time_ms,gc_blocking_count,gc_blocking_ms,refresh_hz,cpu_khz"
    }
}
