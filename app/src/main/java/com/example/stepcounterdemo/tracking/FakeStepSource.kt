package com.example.stepcounterdemo.tracking

import android.content.Context
import com.example.stepcounterdemo.BuildConfig
import com.example.stepcounterdemo.StepCounterApplication
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Debug-only fake step input. Never active in release builds (guarded by BuildConfig.DEBUG). */
object FakeStepSource {
    private const val KEY_ENABLED = "debug_fake_sensor"

    fun isEnabled(context: Context): Boolean =
        BuildConfig.DEBUG &&
            context.getSharedPreferences(StepCounterApplication.PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        if (!BuildConfig.DEBUG) return
        context.getSharedPreferences(StepCounterApplication.PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).commit()
    }

    private val _readings = MutableSharedFlow<List<SensorReading>>(extraBufferCapacity = 64)
    val readings: SharedFlow<List<SensorReading>> = _readings

    /** True while a consumer (the tracking service in fake mode) is collecting [readings]. */
    val hasCollector: Boolean get() = _readings.subscriptionCount.value > 0

    fun emit(batch: List<SensorReading>) {
        if (BuildConfig.DEBUG) _readings.tryEmit(batch)
    }
}
