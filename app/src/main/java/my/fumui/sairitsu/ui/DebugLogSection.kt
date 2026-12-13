package my.fumui.sairitsu.ui

import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import my.fumui.sairitsu.debuglog.CrashReports
import my.fumui.sairitsu.debuglog.DebugLogInfo
import my.fumui.sairitsu.debuglog.DebugLogStore
import my.fumui.sairitsu.debuglog.DebugSummary
import my.fumui.sairitsu.gameplay.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Settings section: the "Debug log" switch and, once a play was recorded, the export of its log. */
@Composable
fun DebugLogSection(settings: SettingsStore, logs: DebugLogStore, onMessage: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val on by settings.debugLog.collectAsState(initial = false)
    var info by remember { mutableStateOf<DebugLogInfo?>(null) }
    var exporting by remember { mutableStateOf(false) }

    LifecycleResumeEffect(logs) {
        val job = scope.launch { info = withContext(Dispatchers.IO) { logs.info() } }
        onPauseOrDispose { job.cancel() }
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        exporting = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    CrashReports.collect(context, logs) // in case Android's report came after the app had started again
                    val out = context.contentResolver.openOutputStream(uri) ?: throw IOException("no output stream")
                    out.use { logs.export(it, DebugSummary::write) }
                    true
                } catch (e: Exception) { // storage, or whatever the chosen app does
                    Log.w("DebugLog", "The export failed: $e")
                    false
                }
            }
            exporting = false
            onMessage(if (ok) "Log exported" else "Couldn't export the log")
        }
    }

    SettingsSection("Troubleshooting") {
        SwitchRow(
            "Debug log",
            on,
            "Records each level you play, so a stutter or crash can be looked at later. Only the last play is kept, with its retries.",
        ) { next -> scope.launch { settings.setDebugLog(next) } }
        info?.let { log ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 16.dp)) {
                    Text("Last log", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "${log.title} · ${stamp("yyyy-MM-dd HH:mm", log.startedAt)} · ${megabytes(log.bytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = { save.launch("sairitsu-log-${stamp("yyyyMMdd-HHmm", log.startedAt)}.zip") },
                    enabled = !exporting,
                ) { Text("Export") }
            }
        }
    }
}

private fun stamp(pattern: String, at: Long) = SimpleDateFormat(pattern, Locale.ROOT).format(Date(at))
