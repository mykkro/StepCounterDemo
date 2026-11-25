package com.example.stepcounterdemo.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class StatsSummaryTest {

    private val today = LocalDate.of(2026, 11, 25)

    @Test
    fun `days summary averages only days up to today`() {
        val days = listOf(
            DayBucket(today.minusDays(1), 4_000),
            DayBucket(today, 6_000),
            DayBucket(today.plusDays(1), 0),
        )
        val s = StatsSummary.days(days, today)
        assertEquals(10_000, s.total)
        assertEquals(5_000, s.averagePerDay)
        assertEquals(DayBucket(today, 6_000), s.best)
    }

    @Test
    fun `days summary of all-zero days`() {
        val s = StatsSummary.days(listOf(DayBucket(today, 0)), today)
        assertEquals(DaysSummary(0, 0, null), s)
    }

    @Test
    fun `days summary of a fully future period`() {
        val s = StatsSummary.days(listOf(DayBucket(today.plusDays(3), 0)), today)
        assertEquals(DaysSummary(0, 0, null), s)
    }

    @Test
    fun `peak hour is null when no steps`() {
        val hours = listOf(HourBucket(0, 1, today, 0, 0), HourBucket(1, 2, today, 1, 0))
        assertNull(StatsSummary.peakHour(hours))
    }

    @Test
    fun `peak hour is the busiest hour`() {
        val hours = listOf(HourBucket(0, 1, today, 7, 10), HourBucket(1, 2, today, 8, 90))
        assertEquals(8, StatsSummary.peakHour(hours)!!.hourOfDay)
    }
}
