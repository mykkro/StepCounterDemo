package com.example.stepcounterdemo.ui.history

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.stepcounterdemo.StepCounterApplication
import com.example.stepcounterdemo.stats.DayBucket
import com.example.stepcounterdemo.stats.HourBucket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.time.LocalDate

data class Selection(val tab: HistoryTab, val date: LocalDate, val rangeFrom: LocalDate, val rangeTo: LocalDate)

data class HistoryUiState(
    val selection: Selection,
    val from: LocalDate,
    val to: LocalDate,
    val hours: List<HourBucket>,
    val days: List<DayBucket>,
)

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as StepCounterApplication
    private val selection = MutableStateFlow(
        app.stats.today().let { Selection(HistoryTab.DAY, it, it.minusDays(6), it) }
    )

    val goal: StateFlow<Int?> = app.settings.goal

    val state: StateFlow<HistoryUiState> = selection.flatMapLatest { s ->
        val (from, to) = Periods.period(s.tab, s.date, s.rangeFrom, s.rangeTo)
        if (s.tab == HistoryTab.DAY) {
            app.stats.observeHourly(s.date).map { HistoryUiState(s, from, to, it, emptyList()) }
        } else {
            app.stats.observeDaily(from, to).map { HistoryUiState(s, from, to, emptyList(), it) }
        }
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        selection.value.let { HistoryUiState(it, it.date, it.date, emptyList(), emptyList()) }
    )

    fun today(): LocalDate = app.stats.today()
    fun selectTab(tab: HistoryTab) = selection.update { it.copy(tab = tab) }
    fun shift(delta: Int) = selection.update { it.copy(date = Periods.shift(it.tab, it.date, delta)) }
    fun setDate(date: LocalDate) = selection.update { it.copy(date = date) }
    fun setRange(from: LocalDate, to: LocalDate) = selection.update { it.copy(rangeFrom = from, rangeTo = to) }
}
