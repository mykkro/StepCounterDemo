package com.example.stepcounterdemo.ui.history

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class PeriodsTest {

    private val wed = LocalDate.of(2026, 11, 25)
    private val r1 = LocalDate.of(2026, 1, 1)
    private val r2 = LocalDate.of(2026, 1, 10)

    @Test
    fun `day period is the date itself`() {
        assertEquals(wed to wed, Periods.period(HistoryTab.DAY, wed, r1, r2))
    }

    @Test
    fun `week period runs Monday to Sunday`() {
        assertEquals(LocalDate.of(2026, 11, 23) to LocalDate.of(2026, 11, 29), Periods.period(HistoryTab.WEEK, wed, r1, r2))
    }

    @Test
    fun `month period covers the calendar month`() {
        val feb = LocalDate.of(2026, 2, 10)
        assertEquals(LocalDate.of(2026, 2, 1) to LocalDate.of(2026, 2, 28), Periods.period(HistoryTab.MONTH, feb, r1, r2))
    }

    @Test
    fun `range period is the chosen range`() {
        assertEquals(r1 to r2, Periods.period(HistoryTab.RANGE, wed, r1, r2))
    }

    @Test
    fun `shift moves by the tab's unit`() {
        assertEquals(wed.minusDays(1), Periods.shift(HistoryTab.DAY, wed, -1))
        assertEquals(LocalDate.of(2026, 11, 18), Periods.shift(HistoryTab.WEEK, wed, -1))
        assertEquals(LocalDate.of(2026, 2, 28), Periods.shift(HistoryTab.MONTH, LocalDate.of(2026, 1, 31), 1))
        assertEquals(wed, Periods.shift(HistoryTab.RANGE, wed, 1))
    }
}
