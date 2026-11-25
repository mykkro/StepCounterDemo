package com.example.stepcounterdemo

import android.app.Application
import android.content.SharedPreferences
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.stepcounterdemo.data.AppDatabase
import com.example.stepcounterdemo.data.StepDao
import com.example.stepcounterdemo.data.StepDatabase
import com.example.stepcounterdemo.tracking.TrackingController
import java.util.UUID

class StepCounterApplication : Application() {

    val prefs: SharedPreferences by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    val database: AppDatabase by lazy { AppDatabase.get(this) }
    val stepDao: StepDao get() = database.stepDao()
    val deviceGuid: String get() = prefs.getString(KEY_DEVICE_GUID, "") ?: ""

    // v1 stack, removed in Task 9
    val legacyDatabase: StepDatabase by lazy { StepDatabase.getInstance(this) }
    val repository: StepRepository by lazy { StepRepository(legacyDatabase.hourlyStepDao()) }
    val syncRepository: SyncRepository by lazy { SyncRepository() }

    override fun onCreate() {
        super.onCreate()
        ensureDeviceGuid()
        observeUiVisibility()
    }

    private fun ensureDeviceGuid() {
        if (deviceGuid.isEmpty()) {
            prefs.edit().putString(KEY_DEVICE_GUID, UUID.randomUUID().toString()).apply()
        }
    }

    private fun observeUiVisibility() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> TrackingController.setUiVisible(true)
                Lifecycle.Event.ON_STOP -> TrackingController.setUiVisible(false)
                else -> Unit
            }
        })
    }

    companion object {
        const val PREFS = "app_prefs"
        const val KEY_DEVICE_GUID = "device_guid"
    }
}
