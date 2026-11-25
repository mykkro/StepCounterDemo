package com.example.stepcounterdemo

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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
            try {
                val versionResult = app.syncRepository.checkApiVersion(host.trim())
                if (versionResult is SyncRepository.VersionCheckResult.Incompatible) {
                    _testState.value = TestState.Failure(
                        app.getString(R.string.settings_api_incompatible, versionResult.serverVersion)
                    )
                    return@launch
                }
                if (versionResult is SyncRepository.VersionCheckResult.Failure) {
                    _testState.value = TestState.Failure(versionResult.message)
                    return@launch
                }
                _testState.value = when (val result = app.syncRepository.authenticate(host.trim(), username.trim(), password, app.deviceGuid)) {
                    is SyncRepository.AuthResult.Success -> TestState.Success
                    is SyncRepository.AuthResult.Failure -> TestState.Failure(result.message)
                }
            } catch (e: Exception) {
                _testState.value = TestState.Failure(e.message ?: "Unexpected error")
            }
        }
    }

    fun save() {
        credentials.host = host.trim()
        credentials.username = username.trim()
        credentials.password = password
        credentials.token = ""
    }
}
