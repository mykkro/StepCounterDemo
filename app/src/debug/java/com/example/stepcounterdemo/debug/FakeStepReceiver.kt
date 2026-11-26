package com.example.stepcounterdemo.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.example.stepcounterdemo.StepCounterApplication
import com.example.stepcounterdemo.tracking.FakeStepSource
import com.example.stepcounterdemo.tracking.StepTrackingService
import com.example.stepcounterdemo.tracking.Tracking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug-only receiver driving the real tracking pipeline without a step sensor.
 *
 * ```
 * adb shell am broadcast -n com.example.stepcounterdemo/.debug.FakeStepReceiver -a com.example.stepcounterdemo.debug.FAKE_SENSOR --ez enabled true
 * adb shell am broadcast -n com.example.stepcounterdemo/.debug.FakeStepReceiver -a com.example.stepcounterdemo.debug.FAKE_WALK --ei steps 600 --el duration_ms 600000 --el ended_ago_ms 3600000
 * ```
 * FAKE_WALK extras: `steps` (int, required), `duration_ms` (long, default steps*500), `ended_ago_ms` (long, default 0).
 */
class FakeStepReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_SENSOR -> onSensor(context, intent)
            ACTION_WALK -> onWalk(context, intent)
        }
    }

    private fun onSensor(context: Context, intent: Intent) {
        val enabled = intent.getBooleanExtra("enabled", false)
        FakeStepSource.setEnabled(context, enabled)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                context.stopService(Intent(context, StepTrackingService::class.java))
                val started = Tracking.startIfAllowed(context)
                Log.i(TAG, "Fake sensor enabled=$enabled (effective=${FakeStepSource.isEnabled(context)}), service started=$started")
            } catch (e: Exception) {
                Log.e(TAG, "FAKE_SENSOR failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private fun onWalk(context: Context, intent: Intent) {
        if (!intent.hasExtra("steps")) {
            Log.w(TAG, "FAKE_WALK needs --ei steps <n>")
            return
        }
        val steps = intent.getIntExtra("steps", 0)
        val duration = intent.getLongExtra("duration_ms", steps * 500L)
        val endedAgo = intent.getLongExtra("ended_ago_ms", 0L)
        if (!FakeStepSource.isEnabled(context) || !FakeStepSource.hasCollector) {
            Log.w(TAG, "Fake mode is off or the tracking service is not running; the walk will be dropped")
        }
        val prefs = context.getSharedPreferences(StepCounterApplication.PREFS, Context.MODE_PRIVATE)
        val startTotal = prefs.getLong(KEY_TOTAL, 1000L)
        val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
        val batch = try {
            FakeWalk.readings(
                startTotal, steps, duration, endedAgo,
                SystemClock.elapsedRealtime(), System.currentTimeMillis(), bootCount,
            )
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "FAKE_WALK rejected: ${e.message}")
            return
        }
        if (batch.isEmpty()) {
            Log.i(TAG, "FAKE_WALK with 0 steps: nothing to emit")
            return
        }
        val lastEnd = prefs.getLong(KEY_LAST_END, 0L)
        if (batch.first().elapsedMs <= lastEnd) {
            Log.w(TAG, "Walk overlaps or precedes the previous fake walk; its readings older than the anchor will be ignored")
        }
        prefs.edit().putLong(KEY_LAST_END, batch.last().elapsedMs).apply()
        prefs.edit().putLong(KEY_TOTAL, startTotal + steps).apply()
        FakeStepSource.emit(batch)
        Log.i(TAG, "Emitted ${batch.size} readings, elapsed ${batch.first().elapsedMs}..${batch.last().elapsedMs}, total ${batch.last().total}")
    }

    companion object {
        private const val TAG = "FakeStepReceiver"
        private const val KEY_TOTAL = "debug_fake_total"
        private const val KEY_LAST_END = "debug_fake_last_end"
        const val ACTION_SENSOR = "com.example.stepcounterdemo.debug.FAKE_SENSOR"
        const val ACTION_WALK = "com.example.stepcounterdemo.debug.FAKE_WALK"
    }
}
