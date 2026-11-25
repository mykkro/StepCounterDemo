package com.example.stepcounterdemo.stats

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class WindowBucketerTest {

    private val prague = ZoneId.of("Europe/Prague")
    private val day = LocalDate.of(2026, 11, 25)

    private fun at(h: Int, m: Int = 0, date: LocalDate = day): Long =
        ZonedDateTime.of(date.year, date.monthValue, date.dayOfMonth, h, m, 0, 0, prague)
            .toInstant().toEpochMilli()

    private fun hourly(vararg w: TimeWindow, date: LocalDate = day) =
        WindowBucketer.hourly(w.toList(), date, date, prague)

    @Test
    fun `window inside one hour lands in that hour`() {
        val buckets = hourly(TimeWindow(at(10, 5), at(10, 10), 42))
        assertEquals(24, buckets.size)
        assertEquals(42, buckets[10].steps)
        assertEquals(42, buckets.sumOf { it.steps })
        assertEquals(10, buckets[10].hourOfDay)
        assertEquals(day, buckets[10].date)
    }

    @Test
    fun `window spanning an hour boundary is split proportionally`() {
        val buckets = hourly(TimeWindow(at(10, 50), at(11, 10), 100))
        assertEquals(50, buckets[10].steps)
        assertEquals(50, buckets[11].steps)
    }

    @Test
    fun `rounding preserves the window total`() {
        val buckets = hourly(TimeWindow(at(10, 0), at(13, 0), 10))
        assertEquals(10, buckets.sumOf { it.steps })
        assertEquals(listOf(4, 3, 3), buckets.subList(10, 13).map { it.steps }.sortedDescending())
    }

    @Test
    fun `only the part of a window inside the day is counted`() {
        val buckets = hourly(TimeWindow(at(23, 30, day.minusDays(1)), at(0, 30), 60))
        assertEquals(30, buckets[0].steps)
        assertEquals(30, buckets.sumOf { it.steps })
    }

    @Test
    fun `zero-step and zero-length windows are ignored`() {
        val buckets = hourly(TimeWindow(at(10), at(11), 0), TimeWindow(at(12), at(12), 5))
        assertEquals(0, buckets.sumOf { it.steps })
    }

    @Test
    fun `spring forward day has 23 hourly buckets`() {
        val buckets = hourly(date = LocalDate.of(2026, 3, 29))
        assertEquals(23, buckets.size)
        assertEquals(listOf(0, 1, 3), buckets.take(3).map { it.hourOfDay })
    }

    @Test
    fun `fall back day has 25 hourly buckets with hour 2 twice`() {
        val buckets = hourly(date = LocalDate.of(2026, 10, 25))
        assertEquals(25, buckets.size)
        assertEquals(listOf(0, 1, 2, 2, 3), buckets.take(5).map { it.hourOfDay })
    }

    @Test
    fun `daily splits a window across midnight`() {
        val days = WindowBucketer.daily(
            listOf(TimeWindow(at(23, 0), at(1, 0, day.plusDays(1)), 80)),
            day, day.plusDays(2), prague
        )
        assertEquals(listOf(40, 40, 0), days.map { it.steps })
        assertEquals(listOf(day, day.plusDays(1), day.plusDays(2)), days.map { it.date })
    }

    @Test
    fun `hourly over several days returns consecutive buckets`() {
        val buckets = WindowBucketer.hourly(emptyList(), day, day.plusDays(1), prague)
        assertEquals(48, buckets.size)
        assertEquals(day.plusDays(1), buckets[24].date)
    }
}
