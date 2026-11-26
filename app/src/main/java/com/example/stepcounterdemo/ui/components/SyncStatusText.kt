package com.example.stepcounterdemo.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.example.stepcounterdemo.R
import com.example.stepcounterdemo.sync.SyncFailure
import com.example.stepcounterdemo.sync.SyncStatus
import com.example.stepcounterdemo.sync.apiErrorMessage

@Composable
fun syncStatusText(status: SyncStatus): String {
    val error = status.lastError
    if (error != null) {
        return when (error) {
            SyncFailure.AUTH_FAILED.name -> stringResource(R.string.sync_auth_failed)
            SyncFailure.DEVICE_REJECTED.name -> stringResource(R.string.sync_device_rejected)
            SyncFailure.INCOMPATIBLE_SERVER.name -> stringResource(R.string.sync_error_incompatible)
            SyncFailure.BAD_REQUEST.name -> stringResource(R.string.sync_bad_request)
            else -> apiErrorMessage(LocalContext.current.resources, error)
                ?: stringResource(R.string.sync_error_network, error)
        }
    }
    return status.lastSuccessAt?.let { stringResource(R.string.sync_last_success, formatDateTimeShort(it)) }
        ?: stringResource(R.string.sync_never)
}
