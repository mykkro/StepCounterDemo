package com.example.stepcounterdemo

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.stepcounterdemo.sync.ApiClient
import com.example.stepcounterdemo.sync.SyncScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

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
    var username by mutableStateOf(credentials.username)
    var password by mutableStateOf(credentials.password)

    private val _testState = MutableStateFlow<TestState>(TestState.Idle)
    val testState: StateFlow<TestState> = _testState

    fun testConnection() {
        viewModelScope.launch(Dispatchers.IO) {
            _testState.value = TestState.Loading
            val h = host.trim()
            _testState.value = when (val v = app.apiClient.checkApiVersion(h)) {
                is ApiClient.VersionResult.Incompatible ->
                    TestState.Failure(app.getString(R.string.settings_api_incompatible, v.serverVersion))
                is ApiClient.VersionResult.Failure -> TestState.Failure(v.message)
                ApiClient.VersionResult.Compatible ->
                    when (val a = app.apiClient.authenticate(h, username.trim(), password, app.deviceGuid)) {
                        is ApiClient.AuthResult.Success -> TestState.Success
                        ApiClient.AuthResult.InvalidCredentials -> TestState.Failure(app.getString(R.string.sync_auth_failed))
                        is ApiClient.AuthResult.Failure -> TestState.Failure(a.message)
                    }
            }
        }
    }

    fun save() {
        credentials.host = host.trim()
        credentials.username = username.trim()
        credentials.password = password
        credentials.token = ""
        if (credentials.hasCredentials()) SyncScheduler.schedulePeriodic(app) else SyncScheduler.cancelPeriodic(app)
    }
}
