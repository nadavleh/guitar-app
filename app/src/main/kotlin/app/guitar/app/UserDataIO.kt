package app.guitar.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.guitar.theory.UserDataBundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Data: "Export my data" / "Import data…" (review E7). One chorect-user-data
 * JSON file ([UserDataBundle]) holding every saved beat, block, phrase, tuning, score, drill
 * item, interval miss, mixer level and setting; the web app reads and writes the same file.
 * Files go through the Storage Access Framework (the system file picker), so no storage
 * permission is needed. Import MERGES: it adds or overwrites by name, never deletes.
 */
@Composable
fun UserDataExportImport(state: AppState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    /** Non-null while the result dialog is up: (message, restart afterwards). */
    var result by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val msg = runCatching {
                val json = state.exportUserDataJson()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                        ?: error("could not open the file")
                }
                "Your data was exported."
            }.getOrElse { "Export failed: ${it.message}" }
            result = msg to false
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val r = runCatching {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                        ?: error("could not open the file")
                }
                state.importUserDataJson(text)
            }.getOrElse { AppState.ImportResult("Import failed: ${it.message}", ok = false, needsRestart = false) }
            result = r.message to r.needsRestart
        }
    }

    Text("Your data", style = MaterialTheme.typography.bodyMedium)
    Text(
        "Saved beats, blocks, phrases, tunings, stats, drill lists, mixer levels and settings " +
            "in one file. Import adds to what you have; it never deletes anything.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            exporter.launch(UserDataBundle.fileName(java.time.LocalDate.now().toString()))
        }) { Text("Export my data") }
        OutlinedButton(onClick = {
            // Some providers report JSON as text/plain or octet-stream: offer all three.
            importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }) { Text("Import data…") }
    }

    result?.let { (msg, restart) ->
        val done = {
            result = null
            // AppState reads settings and mixer levels once, at launch: rebuild it.
            if (restart) context.findActivity()?.recreate()
        }
        AlertDialog(
            onDismissRequest = done,
            title = { Text("Your data") },
            text = { Text(if (restart) "$msg.\n\nThe app reloads to apply the imported settings." else msg) },
            confirmButton = { TextButton(onClick = done) { Text("OK") } },
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
