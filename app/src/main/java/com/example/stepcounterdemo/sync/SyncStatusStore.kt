package com.example.stepcounterdemo.sync

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class SyncStatus(val lastSuccessAt: Long?, val lastError: String?)

class SyncStatusStore(private val prefs: SharedPreferences) {

    private val _status = MutableStateFlow(read())
    val status: StateFlow<SyncStatus> = _status

    fun record(outcome: SyncOutcome, now: Long = System.currentTimeMillis()) {
        val edit = prefs.edit()
        when (outcome) {
            is SyncOutcome.Success -> edit.putLong(K_LAST_SUCCESS, now).remove(K_LAST_ERROR)
            is SyncOutcome.Retry -> edit.putString(K_LAST_ERROR, outcome.reason)
            is SyncOutcome.Failed -> edit.putString(K_LAST_ERROR, outcome.failure.name)
            SyncOutcome.NotConfigured -> Unit
        }
        edit.apply()
        _status.value = read()
    }

    private fun read() = SyncStatus(
        lastSuccessAt = prefs.getLong(K_LAST_SUCCESS, 0L).takeIf { it > 0 },
        lastError = prefs.getString(K_LAST_ERROR, null),
    )

    private companion object {
        const val K_LAST_SUCCESS = "sync_last_success"
        const val K_LAST_ERROR = "sync_last_error"
    }
}
