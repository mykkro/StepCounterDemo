package com.example.stepcounterdemo.ui.today

import android.app.Application
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.stepcounterdemo.StepCounterApplication
import com.example.stepcounterdemo.stats.HourBucket
import com.example.stepcounterdemo.sync.SyncStatus
import com.example.stepcounterdemo.tracking.PowerUtils
import com.example.stepcounterdemo.tracking.Tracking
import com.example.stepcounterdemo.tracking.TrackingStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as StepCounterApplication

    val hours: StateFlow<List<HourBucket>> = app.stats.observeToday()
        .flatMapLatest { app.stats.observeHourly(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val goal: StateFlow<Int?> = app.settings.goal

    private val _status = MutableStateFlow(Tracking.status(application))
    val status: StateFlow<TrackingStatus> = _status

    private val _notificationsEnabled = MutableStateFlow(true)
    val notificationsEnabled: StateFlow<Boolean> = _notificationsEnabled

    val syncStatus: StateFlow<SyncStatus> = app.syncStatus.status

    private val _batteryOptimized = MutableStateFlow(false)
    val batteryOptimized: StateFlow<Boolean> = _batteryOptimized

    private val _syncConfigured = MutableStateFlow(false)
    val syncConfigured: StateFlow<Boolean> = _syncConfigured

    fun refresh() {
        _status.value = Tracking.status(app)
        _notificationsEnabled.value = NotificationManagerCompat.from(app).areNotificationsEnabled()
        _batteryOptimized.value = !PowerUtils.isIgnoringBatteryOptimizations(app)
        _syncConfigured.value = app.credentials.let { it.hasCredentials() || it.needsReentry }
    }
}
