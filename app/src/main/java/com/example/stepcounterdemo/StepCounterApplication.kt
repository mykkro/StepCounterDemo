package com.example.stepcounterdemo

import android.app.Application
import android.content.SharedPreferences
import android.util.Log
import com.example.stepcounterdemo.sync.ApiClient
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.stepcounterdemo.data.AppDatabase
import com.example.stepcounterdemo.data.LegacyMigrator
import com.example.stepcounterdemo.data.StepDao
import com.example.stepcounterdemo.export.CsvExportService
import com.example.stepcounterdemo.settings.AppSettings
import com.example.stepcounterdemo.sync.CredentialStore
import com.example.stepcounterdemo.sync.KeystoreCipher
import com.example.stepcounterdemo.sync.SyncEngine
import com.example.stepcounterdemo.sync.SyncScheduler
import com.example.stepcounterdemo.sync.SyncStatusStore
import com.example.stepcounterdemo.stats.StatsRepository
import com.example.stepcounterdemo.tracking.TrackingController
import kotlinx.coroutines.runBlocking
import java.util.UUID

class StepCounterApplication : Application() {

    val prefs: SharedPreferences by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    val database: AppDatabase by lazy { AppDatabase.get(this) }
    val stepDao: StepDao get() = database.stepDao()
    val stats: StatsRepository by lazy { StatsRepository(stepDao) }
    val settings: AppSettings by lazy { AppSettings(prefs) }
    val csvExport: CsvExportService by lazy { CsvExportService(stats) }
    val credentials: CredentialStore by lazy { CredentialStore(prefs, KeystoreCipher()).also { it.migratePlaintext() } }
    val apiClient: ApiClient by lazy { ApiClient() }
    val syncStatus: SyncStatusStore by lazy { SyncStatusStore(prefs) }
    val syncEngine: SyncEngine by lazy { SyncEngine(stepDao, apiClient, credentials, deviceGuid = { deviceGuid }) }
    val deviceGuid: String get() = prefs.getString(KEY_DEVICE_GUID, "") ?: ""

    override fun onCreate() {
        super.onCreate()
        ensureDeviceGuid()
        migrateLegacyData()
        observeUiVisibility()
        if (credentials.hasCredentials()) SyncScheduler.schedulePeriodic(this)
    }

    private fun ensureDeviceGuid() {
        if (deviceGuid.isEmpty()) {
            prefs.edit().putString(KEY_DEVICE_GUID, UUID.randomUUID().toString()).apply()
        }
    }

    /** Runs once after upgrading from v1; the legacy DB holds at most a few thousand rows. */
    private fun migrateLegacyData() {
        try {
            runBlocking { LegacyMigrator(this@StepCounterApplication, stepDao, prefs).migrateIfNeeded() }
        } catch (e: Exception) {
            Log.e(TAG, "Legacy migration failed; will retry on next start", e)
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
        private const val TAG = "StepCounterApp"
    }
}
