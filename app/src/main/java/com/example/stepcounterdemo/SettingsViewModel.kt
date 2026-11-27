package com.example.stepcounterdemo

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.stepcounterdemo.sync.ApiClient
import com.example.stepcounterdemo.sync.ApiErrorKind
import com.example.stepcounterdemo.sync.apiErrorCode
import com.example.stepcounterdemo.sync.apiErrorMessage
import com.example.stepcounterdemo.sync.SyncScheduler
import com.example.stepcounterdemo.sync.SyncStatus
import com.example.stepcounterdemo.tracking.PowerUtils
import com.example.stepcounterdemo.tracking.Tracking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

sealed class TestState {
    object Idle : TestState()
    object Loading : TestState()
    object Success : TestState()
    data class Failure(val message: String) : TestState()
}

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as StepCounterApplication
    private val credentials = app.credentials

    var host by mutableStateOf(credentials.host)
    var apiToken by mutableStateOf(credentials.apiToken)
    var needsReentry by mutableStateOf(credentials.needsReentry)
        private set
    var goalInput by mutableStateOf(app.settings.goalValue.toString())
    var hasCredentials by mutableStateOf(credentials.hasCredentials())
        private set

    private val _testState = MutableStateFlow<TestState>(TestState.Idle)
    val testState: StateFlow<TestState> = _testState

    private val _saved = MutableStateFlow(false)
    val saved: StateFlow<Boolean> = _saved

    private val _batteryOptimized = MutableStateFlow(false)
    val batteryOptimized: StateFlow<Boolean> = _batteryOptimized

    private val _paused = MutableStateFlow(Tracking.isPaused(application))
    val paused: StateFlow<Boolean> = _paused

    private val _exportRange = MutableStateFlow<Pair<LocalDate, LocalDate>?>(null)
    val exportRange: StateFlow<Pair<LocalDate, LocalDate>?> = _exportRange

    val goal: StateFlow<Int?> = app.settings.goal
    val syncStatus: StateFlow<SyncStatus> = app.syncStatus.status
    val pendingCount: StateFlow<Int> = app.stepDao.observePendingCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val rejectedCount: StateFlow<Int> = app.stepDao.observeRejectedCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val otherUserCount: StateFlow<Int> = app.stepDao.observeOtherUserCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val syncRunning: StateFlow<Boolean> = SyncScheduler.observeSyncNowRunning(application)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun refresh() {
        _batteryOptimized.value = !PowerUtils.isIgnoringBatteryOptimizations(app)
        _paused.value = Tracking.isPaused(app)
        viewModelScope.launch {
            val today = app.stats.today()
            _exportRange.value = (app.stats.firstDate() ?: today) to today
        }
    }

    private fun connectionError(kind: ApiErrorKind, detail: String): String {
        Log.w("Settings", "Connection test failed: $kind ($detail)")
        return apiErrorMessage(app.resources, apiErrorCode(kind, detail)) ?: detail
    }

    fun testConnection() {
        viewModelScope.launch(Dispatchers.IO) {
            _testState.value = TestState.Loading
            val h = host.trim()
            _testState.value = when (val v = app.apiClient.checkApiVersion(h)) {
                is ApiClient.VersionResult.Incompatible ->
                    TestState.Failure(app.getString(R.string.settings_api_incompatible, v.serverVersion))
                is ApiClient.VersionResult.Failure -> TestState.Failure(connectionError(v.kind, v.detail))
                ApiClient.VersionResult.Compatible ->
                    when (val a = app.apiClient.authenticate(h, apiToken.trim(), app.deviceGuid)) {
                        is ApiClient.AuthResult.Success -> TestState.Success
                        ApiClient.AuthResult.InvalidToken -> TestState.Failure(app.getString(R.string.sync_auth_failed))
                        ApiClient.AuthResult.DeviceRejected -> TestState.Failure(app.getString(R.string.sync_device_rejected))
                        is ApiClient.AuthResult.Failure -> TestState.Failure(connectionError(a.kind, a.detail))
                    }
            }
        }
    }

    fun save() {
        credentials.host = host.trim()
        credentials.apiToken = apiToken
        apiToken = credentials.apiToken
        credentials.jwt = ""
        hasCredentials = credentials.hasCredentials()
        needsReentry = credentials.needsReentry
        if (hasCredentials) SyncScheduler.schedulePeriodic(app) else SyncScheduler.cancelPeriodic(app)
        _saved.value = true
    }

    fun setGoalEnabled(enabled: Boolean) {
        app.settings.setGoal(enabled, goalInput.toIntOrNull() ?: app.settings.goalValue)
        goalInput = app.settings.goalValue.toString()
    }

    fun commitGoalValue() {
        goalInput.toIntOrNull()?.let { app.settings.setGoal(goal.value != null, it) }
        goalInput = app.settings.goalValue.toString()
    }

    fun syncNow() = SyncScheduler.syncNow(app)

    fun setPaused(paused: Boolean) {
        Tracking.setPaused(app, paused)
        _paused.value = paused
    }
}
