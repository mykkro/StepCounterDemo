package com.example.stepcounterdemo.tracking

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Process-wide signal: is any app UI visible? The service switches to live sensor delivery while true. */
object TrackingController {
    private val _uiVisible = MutableStateFlow(false)
    val uiVisible: StateFlow<Boolean> = _uiVisible

    fun setUiVisible(visible: Boolean) {
        _uiVisible.value = visible
    }
}
