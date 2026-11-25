package com.example.stepcounterdemo.ui.today

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.stepcounterdemo.R
import com.example.stepcounterdemo.tracking.TrackingStatus
import com.example.stepcounterdemo.ui.components.BarChart
import com.example.stepcounterdemo.ui.components.BarEntry
import com.example.stepcounterdemo.ui.components.Banner
import com.example.stepcounterdemo.ui.components.formatSteps
import com.example.stepcounterdemo.ui.components.syncStatusText
import com.example.stepcounterdemo.tracking.PowerUtils

@Composable
fun TodayScreen(viewModel: TodayViewModel = viewModel()) {
    val hours by viewModel.hours.collectAsStateWithLifecycle()
    val goal by viewModel.goal.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val notificationsEnabled by viewModel.notificationsEnabled.collectAsStateWithLifecycle()
    val syncStatus by viewModel.syncStatus.collectAsStateWithLifecycle()
    val batteryOptimized by viewModel.batteryOptimized.collectAsStateWithLifecycle()
    val syncConfigured by viewModel.syncConfigured.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    if (status == TrackingStatus.NO_SENSOR) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.status_no_sensor),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    val total = hours.sumOf { it.steps }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        when (status) {
            TrackingStatus.NO_PERMISSION -> Banner(R.string.status_no_permission, R.string.open_settings) {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                )
            }
            TrackingStatus.PAUSED -> Banner(R.string.status_paused)
            else -> Unit
        }
        if (status == TrackingStatus.ACTIVE && !notificationsEnabled) Banner(R.string.status_notifications_off)
        if (status == TrackingStatus.ACTIVE && batteryOptimized) {
            Banner(R.string.battery_optimized_warning, R.string.fix) {
                PowerUtils.openBatterySettings(context)
            }
        }

        StepTotal(total, goal)

        Text(
            stringResource(R.string.today_hourly_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.fillMaxWidth()
        )
        BarChart(
            entries = hours.map { BarEntry("%02d".format(it.hourOfDay), it.steps) },
            labelEvery = 6,
            modifier = Modifier.fillMaxWidth().height(220.dp)
        )
        if (syncConfigured) {
            Text(
                syncStatusText(syncStatus),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StepTotal(total: Int, goal: Int?) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(220.dp)) {
        if (goal != null) {
            CircularProgressIndicator(
                progress = { (total.toFloat() / goal).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxSize(),
                strokeWidth = 12.dp,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(formatSteps(total), style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.steps))
            if (goal != null) {
                Text(stringResource(R.string.goal_progress, total * 100 / goal), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
