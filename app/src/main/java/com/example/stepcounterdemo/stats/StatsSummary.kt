package com.example.stepcounterdemo.stats

import java.time.LocalDate

data class DaysSummary(val total: Int, val averagePerDay: Int, val best: DayBucket?)

object StatsSummary {

    /** Average counts only days up to [today], so a month in progress is not diluted by future days. */
    fun days(days: List<DayBucket>, today: LocalDate): DaysSummary {
        val counted = days.filter { !it.date.isAfter(today) }
        val average = if (counted.isEmpty()) 0 else counted.sumOf { it.steps } / counted.size
        val best = days.filter { it.steps > 0 }.maxByOrNull { it.steps }
        return DaysSummary(days.sumOf { it.steps }, average, best)
    }

    fun peakHour(hours: List<HourBucket>): HourBucket? =
        hours.filter { it.steps > 0 }.maxByOrNull { it.steps }
}
