package com.example.stepcounterdemo.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** The last sensor reading that was turned into a window. Exactly one row (id = 1). */
@Entity(tableName = "sensor_anchor")
data class SensorAnchorEntity(
    @PrimaryKey val id: Int = 1,
    @ColumnInfo(name = "last_total") val lastTotal: Long,
    @ColumnInfo(name = "last_elapsed_ms") val lastElapsedMs: Long,
    @ColumnInfo(name = "last_wall_ms") val lastWallMs: Long,
    @ColumnInfo(name = "boot_count") val bootCount: Int,
)
