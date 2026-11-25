package com.example.stepcounterdemo.tracking

/** One TYPE_STEP_COUNTER event. [elapsedMs] is time since boot; [wallMs] its wall-clock equivalent. */
data class SensorReading(val total: Long, val elapsedMs: Long, val wallMs: Long, val bootCount: Int)

data class Anchor(val lastTotal: Long, val lastElapsedMs: Long, val lastWallMs: Long, val bootCount: Int)

data class RecordedWindow(val startMs: Long, val endMs: Long, val steps: Int, val bootCount: Int)

data class RecordResult(val window: RecordedWindow?, val anchor: Anchor, val clamped: Boolean = false)

/** Turns a sensor reading plus the previous anchor into an optional window and a new anchor. */
object StepRecorder {

    const val MAX_STEPS_PER_SECOND = 5
    private const val MIN_DURATION_MS = 1_000L

    fun record(reading: SensorReading, anchor: Anchor?): RecordResult {
        val newAnchor = Anchor(reading.total, reading.elapsedMs, reading.wallMs, reading.bootCount)
        if (anchor == null) return RecordResult(null, newAnchor)

        if (reading.bootCount != anchor.bootCount) {
            if (reading.total <= 0) return RecordResult(null, newAnchor)
            val bootWallMs = reading.wallMs - reading.elapsedMs
            val start = maxOf(bootWallMs, anchor.lastWallMs)
            val w = window(start, reading.wallMs, reading.total, reading.bootCount)
            return RecordResult(w, newAnchor, clamped = w.steps < reading.total)
        }

        val delta = reading.total - anchor.lastTotal
        if (delta <= 0) return RecordResult(null, newAnchor)

        val durationMs = maxOf(reading.elapsedMs - anchor.lastElapsedMs, MIN_DURATION_MS)
        val start = reading.wallMs - durationMs
        val w = window(start, reading.wallMs, delta, reading.bootCount)
        return RecordResult(w, newAnchor, clamped = w.steps < delta)
    }

    private fun window(startMs: Long, endMs: Long, steps: Long, bootCount: Int): RecordedWindow {
        val durationMs = maxOf(endMs - startMs, MIN_DURATION_MS)
        val start = endMs - durationMs
        val maxSteps = maxOf(1L, durationMs * MAX_STEPS_PER_SECOND / 1_000)
        return RecordedWindow(start, endMs, minOf(steps, maxSteps).toInt(), bootCount)
    }
}
