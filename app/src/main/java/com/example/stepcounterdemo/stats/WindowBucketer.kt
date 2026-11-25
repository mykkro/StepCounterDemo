package com.example.stepcounterdemo.stats

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.floor

data class TimeWindow(val startMs: Long, val endMs: Long, val steps: Int)

data class HourBucket(val startMs: Long, val endMs: Long, val date: LocalDate, val hourOfDay: Int, val steps: Int)

data class DayBucket(val date: LocalDate, val steps: Int)

object WindowBucketer {

    fun hourly(windows: List<TimeWindow>, from: LocalDate, toInclusive: LocalDate, zone: ZoneId): List<HourBucket> {
        require(!toInclusive.isBefore(from)) { "toInclusive before from" }
        val end = toInclusive.plusDays(1).atStartOfDay(zone).toInstant()
        val bounds = ArrayList<Long>()
        var t = from.atStartOfDay(zone).toInstant()
        while (t.isBefore(end)) {
            bounds += t.toEpochMilli()
            t = t.plus(1, ChronoUnit.HOURS)
        }
        bounds += end.toEpochMilli()
        val arr = bounds.toLongArray()
        val steps = distribute(windows, arr)
        return steps.indices.map { i ->
            val local = Instant.ofEpochMilli(arr[i]).atZone(zone)
            HourBucket(arr[i], arr[i + 1], local.toLocalDate(), local.hour, steps[i])
        }
    }

    fun daily(windows: List<TimeWindow>, from: LocalDate, toInclusive: LocalDate, zone: ZoneId): List<DayBucket> {
        require(!toInclusive.isBefore(from)) { "toInclusive before from" }
        val dates = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(toInclusive) }.toList()
        val bounds = (dates + toInclusive.plusDays(1))
            .map { it.atStartOfDay(zone).toInstant().toEpochMilli() }
            .toLongArray()
        val steps = distribute(windows, bounds)
        return dates.mapIndexed { i, d -> DayBucket(d, steps[i]) }
    }

    /** Buckets are [boundaries[i], boundaries[i+1]); boundaries must be ascending. */
    internal fun distribute(windows: List<TimeWindow>, boundaries: LongArray): IntArray {
        val out = IntArray(boundaries.size - 1)
        for (w in windows) {
            val duration = w.endMs - w.startMs
            if (w.steps <= 0 || duration <= 0) continue
            val indices = ArrayList<Int>()
            val exact = ArrayList<Double>()
            var i = firstBucketIndex(boundaries, w.startMs)
            while (i < out.size && boundaries[i] < w.endMs) {
                val overlap = minOf(w.endMs, boundaries[i + 1]) - maxOf(w.startMs, boundaries[i])
                if (overlap > 0) {
                    indices += i
                    exact += w.steps.toDouble() * overlap / duration
                }
                i++
            }
            if (indices.isEmpty()) continue
            val target = Math.round(exact.sum()).toInt()
            val shares = IntArray(indices.size) { floor(exact[it]).toInt() }
            var remaining = target - shares.sum()
            for (k in indices.indices.sortedByDescending { exact[it] - shares[it] }) {
                if (remaining <= 0) break
                shares[k]++
                remaining--
            }
            indices.forEachIndexed { k, bucket -> out[bucket] += shares[k] }
        }
        return out
    }

    private fun firstBucketIndex(boundaries: LongArray, t: Long): Int {
        val pos = boundaries.binarySearch(t)
        val index = if (pos >= 0) pos else -pos - 2
        return index.coerceAtLeast(0)
    }
}
