package com.example.stepcounterdemo.sync

import com.example.stepcounterdemo.data.StepWindowEntity

/** One server record. [guid] is null until the sync engine assigns and persists one. */
data class UploadUnit(
    val guid: String?,
    val windowIds: List<Long>,
    val startMs: Long,
    val endMs: Long,
    val steps: Int,
)

object WindowCoalescer {

    const val MIN_SPAN_MS = 5 * 60_000L
    const val MAX_GAP_MS = 1_000L

    fun coalesce(windows: List<StepWindowEntity>): List<UploadUnit> {
        val result = mutableListOf<UploadUnit>()

        windows.filter { it.syncGuid != null }
            .groupBy { it.syncGuid!! }
            .forEach { (guid, group) -> result += unitOf(guid, group) }

        var current = mutableListOf<StepWindowEntity>()
        fun close() {
            if (current.isNotEmpty()) {
                result += unitOf(null, current)
                current = mutableListOf()
            }
        }
        for (w in windows.filter { it.syncGuid == null }.sortedBy { it.startMs }) {
            val last = current.lastOrNull()
            if (last != null && (w.bootCount != last.bootCount || w.startMs - last.endMs > MAX_GAP_MS)) close()
            current += w
            if (current.last().endMs - current.first().startMs >= MIN_SPAN_MS) close()
        }
        close()

        return result.sortedBy { it.startMs }
    }

    private fun unitOf(guid: String?, group: List<StepWindowEntity>) = UploadUnit(
        guid = guid,
        windowIds = group.map { it.id },
        startMs = group.minOf { it.startMs },
        endMs = group.maxOf { it.endMs },
        steps = group.sumOf { it.steps },
    )
}
