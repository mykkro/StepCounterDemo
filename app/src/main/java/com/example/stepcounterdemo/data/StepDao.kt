package com.example.stepcounterdemo.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
abstract class StepDao {

    @Insert
    abstract suspend fun insertWindow(window: StepWindowEntity): Long

    @Insert
    abstract suspend fun insertWindows(windows: List<StepWindowEntity>)

    @Query("SELECT * FROM sensor_anchor WHERE id = 1")
    abstract suspend fun getAnchor(): SensorAnchorEntity?

    @Upsert
    abstract suspend fun putAnchor(anchor: SensorAnchorEntity)

    /** Atomically stores an optional new window together with the new anchor. */
    @Transaction
    open suspend fun record(window: StepWindowEntity?, anchor: SensorAnchorEntity) {
        if (window != null) insertWindow(window)
        putAnchor(anchor)
    }

    /** Atomically stores several windows together with the new anchor. */
    @Transaction
    open suspend fun recordAll(windows: List<StepWindowEntity>, anchor: SensorAnchorEntity) {
        if (windows.isNotEmpty()) insertWindows(windows)
        putAnchor(anchor)
    }

    @Query("DELETE FROM sensor_anchor")
    abstract suspend fun deleteAnchor()

    @Query("SELECT * FROM step_window WHERE end_ms > :fromMs AND start_ms < :toMs ORDER BY start_ms")
    abstract fun observeOverlapping(fromMs: Long, toMs: Long): Flow<List<StepWindowEntity>>

    @Query("SELECT * FROM step_window WHERE end_ms > :fromMs AND start_ms < :toMs ORDER BY start_ms")
    abstract suspend fun getOverlapping(fromMs: Long, toMs: Long): List<StepWindowEntity>

    @Query("SELECT COALESCE(SUM(steps), 0) FROM step_window WHERE start_ms >= :fromMs")
    abstract suspend fun sumStepsStartingFrom(fromMs: Long): Long

    @Query("SELECT MIN(start_ms) FROM step_window")
    abstract suspend fun firstStartMs(): Long?

    @Query("SELECT COUNT(*) FROM step_window WHERE boot_count = :bootCount")
    abstract suspend fun countWithBootCount(bootCount: Int): Int

    @Query(
        "SELECT * FROM step_window WHERE synced_at IS NULL AND sync_error IS NULL " +
            "AND end_ms < :closedBeforeMs ORDER BY start_ms"
    )
    abstract suspend fun getUnsyncedClosed(closedBeforeMs: Long): List<StepWindowEntity>

    @Query("UPDATE step_window SET sync_guid = :guid WHERE id IN (:ids)")
    abstract suspend fun assignGuid(ids: List<Long>, guid: String)

    @Query("UPDATE step_window SET synced_at = :syncedAt WHERE sync_guid IN (:guids)")
    abstract suspend fun markSynced(guids: List<String>, syncedAt: Long)

    @Query("UPDATE step_window SET sync_error = :error WHERE sync_guid = :guid")
    abstract suspend fun markRejected(guid: String, error: String)

    @Query("SELECT COUNT(*) FROM step_window WHERE synced_at IS NULL AND sync_error IS NULL")
    abstract fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(DISTINCT sync_guid) FROM step_window WHERE sync_error IS NOT NULL")
    abstract fun observeRejectedCount(): Flow<Int>
}
