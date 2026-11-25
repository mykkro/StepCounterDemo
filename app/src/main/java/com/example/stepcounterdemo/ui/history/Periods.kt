package com.example.stepcounterdemo.ui.history

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

enum class HistoryTab { DAY, WEEK, MONTH, RANGE }

object Periods {

    fun period(tab: HistoryTab, date: LocalDate, rangeFrom: LocalDate, rangeTo: LocalDate): Pair<LocalDate, LocalDate> =
        when (tab) {
            HistoryTab.DAY -> date to date
            HistoryTab.WEEK -> date.with(DayOfWeek.MONDAY) to date.with(DayOfWeek.SUNDAY)
            HistoryTab.MONTH -> date.withDayOfMonth(1) to date.with(TemporalAdjusters.lastDayOfMonth())
            HistoryTab.RANGE -> rangeFrom to rangeTo
        }

    fun shift(tab: HistoryTab, date: LocalDate, delta: Int): LocalDate = when (tab) {
        HistoryTab.DAY -> date.plusDays(delta.toLong())
        HistoryTab.WEEK -> date.plusWeeks(delta.toLong())
        HistoryTab.MONTH -> date.plusMonths(delta.toLong())
        HistoryTab.RANGE -> date
    }
}
