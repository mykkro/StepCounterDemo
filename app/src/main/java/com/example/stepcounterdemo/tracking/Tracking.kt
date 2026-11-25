package com.example.stepcounterdemo.tracking

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.stepcounterdemo.StepCounterApplication
import kotlinx.coroutines.runBlocking

enum class TrackingStatus { ACTIVE, PAUSED, NO_PERMISSION, NO_SENSOR }

object Tracking {

    private const val KEY_PAUSED = "tracking_paused"
    private const val TAG = "Tracking"

    fun status(context: Context): TrackingStatus {
        val sensorManager = context.getSystemService(SensorManager::class.java)
        return when {
            sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) == null -> TrackingStatus.NO_SENSOR
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) !=
                PackageManager.PERMISSION_GRANTED -> TrackingStatus.NO_PERMISSION
            isPaused(context) -> TrackingStatus.PAUSED
            else -> TrackingStatus.ACTIVE
        }
    }

    fun isPaused(context: Context): Boolean = prefs(context).getBoolean(KEY_PAUSED, false)

    fun setPaused(context: Context, paused: Boolean) {
        prefs(context).edit().putBoolean(KEY_PAUSED, paused).apply()
        if (paused) {
            context.stopService(Intent(context, StepTrackingService::class.java))
            deleteAnchor(context) // after the service's final flush, so steps since boot are not counted later
        } else {
            deleteAnchor(context) // first reading after resume becomes a fresh baseline
            startIfAllowed(context)
        }
    }

    /** Drops the stored sensor anchor so the next reading only establishes a new baseline. Completes before returning. */
    private fun deleteAnchor(context: Context) {
        val dao = (context.applicationContext as? StepCounterApplication)?.stepDao ?: return
        try {
            runBlocking { dao.deleteAnchor() }
        } catch (e: Exception) {
            Log.w(TAG, "Could not delete sensor anchor", e)
        }
    }

    /** Starts the foreground service when status is ACTIVE. Safe to call repeatedly. */
    fun startIfAllowed(context: Context): Boolean {
        if (status(context) != TrackingStatus.ACTIVE) return false
        return try {
            ContextCompat.startForegroundService(context, Intent(context, StepTrackingService::class.java))
            true
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException extends IllegalStateException
            Log.w(TAG, "Tracking service cannot be started right now", e)
            false
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(StepCounterApplication.PREFS, Context.MODE_PRIVATE)
}
