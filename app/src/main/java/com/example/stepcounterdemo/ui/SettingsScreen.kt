package com.example.stepcounterdemo.ui

import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.stepcounterdemo.LocaleManager
import com.example.stepcounterdemo.R
import com.example.stepcounterdemo.SettingsViewModel
import com.example.stepcounterdemo.TestState
import com.example.stepcounterdemo.tracking.PowerUtils
import com.example.stepcounterdemo.ui.components.Banner
import com.example.stepcounterdemo.ui.components.syncStatusText
import com.example.stepcounterdemo.ui.export.CsvExportDialog

@Composable
fun SettingsScreen(viewModel: SettingsViewModel = viewModel()) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val testState by viewModel.testState.collectAsStateWithLifecycle()
    val goal by viewModel.goal.collectAsStateWithLifecycle()
    val syncStatus by viewModel.syncStatus.collectAsStateWithLifecycle()
    val pending by viewModel.pendingCount.collectAsStateWithLifecycle()
    val rejected by viewModel.rejectedCount.collectAsStateWithLifecycle()
    val otherUser by viewModel.otherUserCount.collectAsStateWithLifecycle()
    val syncRunning by viewModel.syncRunning.collectAsStateWithLifecycle()
    val batteryOptimized by viewModel.batteryOptimized.collectAsStateWithLifecycle()
    val paused by viewModel.paused.collectAsStateWithLifecycle()
    val exportRange by viewModel.exportRange.collectAsStateWithLifecycle()
    val saved by viewModel.saved.collectAsStateWithLifecycle()
    var showExport by remember { mutableStateOf(false) }
    var showToken by remember { mutableStateOf(false) }

    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SectionHeader(R.string.section_tracking)
        SwitchRow(R.string.pause_tracking, paused, viewModel::setPaused)
        if (batteryOptimized) {
            Banner(R.string.battery_optimized_warning, R.string.fix) {
                PowerUtils.openBatterySettings(context)
            }
        } else {
            Text(stringResource(R.string.battery_ok), style = MaterialTheme.typography.bodySmall)
        }

        SectionHeader(R.string.section_goal)
        SwitchRow(R.string.goal_enabled, goal != null, viewModel::setGoalEnabled)
        if (goal != null) {
            OutlinedTextField(
                value = viewModel.goalInput,
                onValueChange = { viewModel.goalInput = it.filter(Char::isDigit).take(6) },
                label = { Text(stringResource(R.string.goal_value)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { viewModel.commitGoalValue() }),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) viewModel.commitGoalValue() }
            )
        }

        SectionHeader(R.string.section_server)
        OutlinedTextField(
            value = viewModel.host,
            onValueChange = { viewModel.host = it },
            label = { Text(stringResource(R.string.settings_host)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = viewModel.apiToken,
            onValueChange = { viewModel.apiToken = it },
            label = { Text(stringResource(R.string.settings_api_token)) },
            visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                TextButton(onClick = { showToken = !showToken }) {
                    Text(stringResource(if (showToken) R.string.settings_hide_token else R.string.settings_show_token))
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (viewModel.needsReentry) {
            Text(
                stringResource(R.string.settings_token_reentry_hint),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = viewModel::testConnection, enabled = testState !is TestState.Loading) {
                Text(stringResource(R.string.settings_test_connection))
            }
            Button(onClick = viewModel::save) { Text(stringResource(R.string.save)) }
            if (saved) Text(stringResource(R.string.settings_saved), color = MaterialTheme.colorScheme.primary)
        }
        when (val s = testState) {
            is TestState.Loading -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            is TestState.Success -> Text(stringResource(R.string.settings_connection_ok), color = MaterialTheme.colorScheme.primary)
            is TestState.Failure -> Text(s.message, color = MaterialTheme.colorScheme.error)
            else -> Unit
        }

        SectionHeader(R.string.section_sync)
        Text(syncStatusText(syncStatus), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.sync_pending, pending), style = MaterialTheme.typography.bodySmall)
        if (rejected > 0) {
            Text(stringResource(R.string.sync_rejected, rejected), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (otherUser > 0) {
            Text(stringResource(R.string.sync_other_user, otherUser), style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = viewModel::syncNow, enabled = viewModel.hasCredentials && !syncRunning) {
            if (syncRunning) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Text(stringResource(R.string.sync_now))
        }

        SectionHeader(R.string.section_export)
        OutlinedButton(onClick = { showExport = true }, enabled = exportRange != null) {
            Text(stringResource(R.string.export_all))
        }

        SectionHeader(R.string.section_language)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { LocaleManager.setLocale(context, "cs"); activity?.recreate() }) { Text("Čeština") }
            OutlinedButton(onClick = { LocaleManager.setLocale(context, "en"); activity?.recreate() }) { Text("English") }
        }
    }

    if (showExport) {
        exportRange?.let { (from, to) -> CsvExportDialog(from, to, onDismiss = { showExport = false }) }
    }
}

@Composable
private fun SectionHeader(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 16.dp)
    )
}

@Composable
private fun SwitchRow(@StringRes text: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(text), Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
