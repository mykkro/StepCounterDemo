package com.example.stepcounterdemo.ui.export

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.stepcounterdemo.R
import com.example.stepcounterdemo.StepCounterApplication
import com.example.stepcounterdemo.export.CsvExporter
import com.example.stepcounterdemo.export.CsvGranularity
import com.example.stepcounterdemo.ui.components.formatDateMedium
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate

@Composable
fun CsvExportDialog(from: LocalDate, to: LocalDate, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as StepCounterApplication
    val scope = rememberCoroutineScope()
    var granularity by rememberSaveable { mutableStateOf(CsvGranularity.DAILY) }
    var busy by remember { mutableStateOf(false) }
    val fileName = CsvExporter.fileName(granularity, from, to)

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)!!.bufferedWriter(Charsets.UTF_8).use {
                    app.csvExport.write(granularity, from, to, it)
                }
            }.isSuccess
            busy = false
            toast(context, if (ok) R.string.export_saved else R.string.export_failed)
            if (ok) onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.export_csv)) },
        text = {
            Column {
                Text("${formatDateMedium(from)} – ${formatDateMedium(to)}")
                CsvGranularity.entries.forEach { g ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = g == granularity, onClick = { granularity = g }, role = Role.RadioButton)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = g == granularity, onClick = null)
                        Text(stringResource(g.labelRes()), Modifier.padding(start = 8.dp))
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = { saveLauncher.launch(fileName) }) {
                Text(stringResource(R.string.export_save))
            }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        val result = runCatching { shareCsv(context, app, granularity, from, to, fileName) }
                        busy = false
                        if (result.isSuccess) onDismiss() else toast(context, R.string.export_failed)
                    }
                }) { Text(stringResource(R.string.export_share)) }
                TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
            }
        }
    )
}

@StringRes
private fun CsvGranularity.labelRes(): Int = when (this) {
    CsvGranularity.HOURLY -> R.string.export_hourly
    CsvGranularity.DAILY -> R.string.export_daily
    CsvGranularity.RAW -> R.string.export_raw
}

private suspend fun shareCsv(
    context: Context,
    app: StepCounterApplication,
    granularity: CsvGranularity,
    from: LocalDate,
    to: LocalDate,
    fileName: String,
) {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val file = File(dir, fileName)
    file.bufferedWriter(Charsets.UTF_8).use { app.csvExport.write(granularity, from, to, it) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/csv")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null))
}

private fun toast(context: Context, @StringRes text: Int) =
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
