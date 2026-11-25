package com.example.stepcounterdemo.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Steps counted between [startMs] and [endMs] (wall-clock epoch ms). Unit of storage and sync. */
@Entity(
    tableName = "step_window",
    indices = [Index("start_ms"), Index("synced_at"), Index("sync_guid")]
)
data class StepWindowEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "start_ms") val startMs: Long,
    @ColumnInfo(name = "end_ms") val endMs: Long,
    val steps: Int,
    @ColumnInfo(name = "boot_count") val bootCount: Int,
    @ColumnInfo(name = "sync_guid") val syncGuid: String? = null,
    @ColumnInfo(name = "synced_at") val syncedAt: Long? = null,
    @ColumnInfo(name = "sync_error") val syncError: String? = null,
)
