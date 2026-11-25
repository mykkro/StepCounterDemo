package com.example.stepcounterdemo.ui.history

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.stepcounterdemo.R
import com.example.stepcounterdemo.stats.StatsSummary
import com.example.stepcounterdemo.ui.components.BarChart
import com.example.stepcounterdemo.ui.components.BarEntry
import com.example.stepcounterdemo.ui.components.RangePickerDialog
import com.example.stepcounterdemo.ui.components.SingleDatePickerDialog
import com.example.stepcounterdemo.ui.components.formatDateMedium
import com.example.stepcounterdemo.ui.components.formatSteps
import com.example.stepcounterdemo.ui.export.CsvExportDialog
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(viewModel: HistoryViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val goal by viewModel.goal.collectAsStateWithLifecycle()
    var showPicker by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    val selection = state.selection
    val today = viewModel.today()

    Column(Modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = selection.tab.ordinal) {
            HistoryTab.entries.forEach { tab ->
                Tab(
                    selected = selection.tab == tab,
                    onClick = { viewModel.selectTab(tab) },
                    text = { Text(stringResource(tab.labelRes())) }
                )
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PeriodHeader(
                text = if (selection.tab == HistoryTab.DAY) formatDateMedium(state.from)
                else "${formatDateMedium(state.from)} – ${formatDateMedium(state.to)}",
                showArrows = selection.tab != HistoryTab.RANGE,
                nextEnabled = state.to.isBefore(today),
                onPrevious = { viewModel.shift(-1) },
                onNext = { viewModel.shift(1) },
                onPick = { showPicker = true }
            )
            if (selection.tab == HistoryTab.DAY) {
                val peak = StatsSummary.peakHour(state.hours)
                SummaryRow(
                    listOf(
                        stringResource(R.string.summary_total) to formatSteps(state.hours.sumOf { it.steps }),
                        stringResource(R.string.summary_peak_hour) to (peak?.let { "%02d:00".format(it.hourOfDay) } ?: "–"),
                    )
                )
                BarChart(
                    entries = state.hours.map { BarEntry("%02d".format(it.hourOfDay), it.steps) },
                    labelEvery = 6,
                    modifier = Modifier.fillMaxWidth().height(240.dp)
                )
            } else {
                val summary = StatsSummary.days(state.days, today)
                SummaryRow(
                    listOf(
                        stringResource(R.string.summary_total) to formatSteps(summary.total),
                        stringResource(R.string.summary_average) to formatSteps(summary.averagePerDay),
                        stringResource(R.string.summary_best) to (summary.best?.let { dayLabel(HistoryTab.RANGE, it.date) } ?: "–"),
                    )
                )
                BarChart(
                    entries = state.days.map { BarEntry(dayLabel(selection.tab, it.date), it.steps) },
                    labelEvery = maxOf(1, state.days.size / 7),
                    goalLine = goal,
                    modifier = Modifier.fillMaxWidth().height(240.dp)
                )
            }
            if (selection.tab == HistoryTab.RANGE) {
                OutlinedButton(onClick = { showExport = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.export_csv))
                }
            }
        }
    }

    if (showPicker) {
        if (selection.tab == HistoryTab.RANGE) {
            RangePickerDialog(selection.rangeFrom, selection.rangeTo, onDismiss = { showPicker = false }, onConfirm = viewModel::setRange)
        } else {
            SingleDatePickerDialog(selection.date, onDismiss = { showPicker = false }, onConfirm = viewModel::setDate)
        }
    }

    if (showExport) {
        val (exportFrom, exportTo) = Periods.period(selection.tab, selection.date, selection.rangeFrom, selection.rangeTo)
        CsvExportDialog(exportFrom, exportTo, onDismiss = { showExport = false })
    }
}

@StringRes
private fun HistoryTab.labelRes(): Int = when (this) {
    HistoryTab.DAY -> R.string.tab_day
    HistoryTab.WEEK -> R.string.tab_week
    HistoryTab.MONTH -> R.string.tab_month
    HistoryTab.RANGE -> R.string.tab_range
}

private fun dayLabel(tab: HistoryTab, date: LocalDate): String = when (tab) {
    HistoryTab.WEEK -> date.format(DateTimeFormatter.ofPattern("EEE"))
    HistoryTab.MONTH -> date.dayOfMonth.toString()
    else -> date.format(DateTimeFormatter.ofPattern("d.M."))
}

@Composable
private fun PeriodHeader(
    text: String,
    showArrows: Boolean,
    nextEnabled: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (showArrows) {
            IconButton(onClick = onPrevious) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.previous_period))
            }
        }
        TextButton(onClick = onPick, modifier = Modifier.weight(1f)) { Text(text) }
        if (showArrows) {
            IconButton(onClick = onNext, enabled = nextEnabled) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.next_period))
            }
        }
    }
}

@Composable
private fun SummaryRow(items: List<Pair<String, String>>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        items.forEach { (label, value) ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
