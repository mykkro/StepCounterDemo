package com.example.stepcounterdemo.data

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import java.util.UUID

/**
 * One-time import of v1 `step_db.hourly_steps` rows as one-hour windows.
 * Hours at or before v1's `last_synced_hour` watermark are marked synced. The others keep
 * v1's deterministic GUID so a partially sent hour is never double counted on the server.
 */
class LegacyMigrator(
    private val context: Context,
    private val dao: StepDao,
    private val prefs: SharedPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun migrateIfNeeded() {
        val file = context.getDatabasePath(LEGACY_DB_NAME)
        if (!file.exists()) return
        // A previous run may have inserted rows and died before deleting the file.
        if (dao.countWithBootCount(LEGACY_BOOT_COUNT) == 0) {
            val windows = readLegacyWindows(file.path)
            if (windows.isNotEmpty()) dao.insertWindows(windows)
        }
        context.deleteDatabase(LEGACY_DB_NAME)
        prefs.edit().remove(KEY_LAST_SYNCED_HOUR).apply()
    }

    private fun readLegacyWindows(path: String): List<StepWindowEntity> {
        val deviceGuid = prefs.getString("device_guid", "") ?: ""
        val hasWatermark = prefs.contains(KEY_LAST_SYNCED_HOUR)
        val lastSyncedHour = prefs.getLong(KEY_LAST_SYNCED_HOUR, Long.MIN_VALUE)
        val now = clock()
        val rows = mutableListOf<Pair<Long, Int>>()
        try {
            SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { legacy ->
                legacy.rawQuery(
                    "SELECT hourKey, stepCount FROM hourly_steps WHERE stepCount > 0 ORDER BY hourKey",
                    null
                ).use { c ->
                    while (c.moveToNext()) rows += c.getLong(0) to c.getInt(1)
                }
            }
        } catch (e: SQLiteException) {
            // Keep the legacy file and watermark so the next start can retry the import.
            Log.e(TAG, "Legacy database unreadable, import deferred", e)
            throw IllegalStateException("Legacy database unreadable", e)
        }
        return rows.map { (hourKey, steps) ->
            StepWindowEntity(
                startMs = hourKey * HOUR_MS,
                endMs = (hourKey + 1) * HOUR_MS,
                steps = steps,
                bootCount = LEGACY_BOOT_COUNT,
                syncGuid = UUID.nameUUIDFromBytes("$deviceGuid:$hourKey".toByteArray()).toString(),
                syncedAt = if (hasWatermark && hourKey <= lastSyncedHour) now else null,
            )
        }
    }

    companion object {
        const val LEGACY_DB_NAME = "step_db"
        const val LEGACY_BOOT_COUNT = -1
        const val KEY_LAST_SYNCED_HOUR = "last_synced_hour"
        private const val HOUR_MS = 3_600_000L
        private const val TAG = "LegacyMigrator"
    }
}
