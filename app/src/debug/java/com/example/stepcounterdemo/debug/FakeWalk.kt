package com.example.stepcounterdemo.debug

import com.example.stepcounterdemo.tracking.SensorReading

/** Pure generator of fake step-counter readings (debug builds only). */
object FakeWalk {
    private const val MIN_SPACING_MS = 100L

    /**
     * Readings for [steps] steps spread evenly over [durationMs], ending [endedAgoMs] before now.
     * One reading per step, at most one per 100 ms; if steps would exceed that, steps are grouped into
     * fewer readings. Totals are cumulative, starting after [startTotal]; the last total is
     * `startTotal + steps`.
     *
     * Requires steps >= 0, durationMs > 0, endedAgoMs >= 0 and that the walk starts at a positive
     * elapsed time (`nowElapsedMs - endedAgoMs - durationMs >= 0`) so every reading has elapsedMs > 0.
     */
    fun readings(
        startTotal: Long, steps: Int, durationMs: Long, endedAgoMs: Long,
        nowElapsedMs: Long, nowWallMs: Long, bootCount: Int,
    ): List<SensorReading> {
        require(steps >= 0) { "steps must be >= 0" }
        require(durationMs > 0) { "durationMs must be > 0" }
        require(endedAgoMs >= 0) { "endedAgoMs must be >= 0" }
        val endElapsed = nowElapsedMs - endedAgoMs
        require(endElapsed - durationMs >= 0) { "walk would start before boot (elapsed < 0)" }
        if (steps == 0) return emptyList()
        val n = minOf(steps.toLong(), maxOf(1L, durationMs / MIN_SPACING_MS))
        return (1..n).map { i ->
            val elapsed = endElapsed - durationMs + i * durationMs / n
            SensorReading(
                total = startTotal + i * steps / n,
                elapsedMs = elapsed,
                wallMs = nowWallMs - (nowElapsedMs - elapsed),
                bootCount = bootCount,
            )
        }
    }
}
