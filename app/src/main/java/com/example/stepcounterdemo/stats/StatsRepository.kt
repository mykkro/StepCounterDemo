package com.example.stepcounterdemo.stats

import com.example.stepcounterdemo.data.StepDao
import com.example.stepcounterdemo.data.StepWindowEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class StatsRepository(
    private val dao: StepDao,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    fun today(): LocalDate = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate()

    /**
     * Emits today's date now and again after each local midnight. Re-checks at least every
     * [MAX_RECHECK_MS], so sleep, clock changes and zone changes cannot leave the date stale.
     */
    fun observeToday(): Flow<LocalDate> = flow {
        while (true) {
            val now = clock()
            val z = zone()
            emit(Instant.ofEpochMilli(now).atZone(z).toLocalDate())
            delay(minOf(millisUntilNextDay(now, z) + 1_000, MAX_RECHECK_MS))
        }
    }.distinctUntilChanged()

    fun observeHourly(date: LocalDate): Flow<List<HourBucket>> {
        val z = zone()
        return dao.observeOverlapping(startOf(date, z), startOf(date.plusDays(1), z))
            .map { WindowBucketer.hourly(it.toTimeWindows(), date, date, z) }
    }

    fun observeDaily(from: LocalDate, toInclusive: LocalDate): Flow<List<DayBucket>> {
        val z = zone()
        return dao.observeOverlapping(startOf(from, z), startOf(toInclusive.plusDays(1), z))
            .map { WindowBucketer.daily(it.toTimeWindows(), from, toInclusive, z) }
    }

    suspend fun hourlyRange(from: LocalDate, toInclusive: LocalDate): List<HourBucket> =
        WindowBucketer.hourly(rawRange(from, toInclusive).toTimeWindows(), from, toInclusive, zone())

    suspend fun dailyRange(from: LocalDate, toInclusive: LocalDate): List<DayBucket> =
        WindowBucketer.daily(rawRange(from, toInclusive).toTimeWindows(), from, toInclusive, zone())

    suspend fun rawRange(from: LocalDate, toInclusive: LocalDate): List<StepWindowEntity> {
        val z = zone()
        return dao.getOverlapping(startOf(from, z), startOf(toInclusive.plusDays(1), z))
    }

    suspend fun firstDate(): LocalDate? =
        dao.firstStartMs()?.let { Instant.ofEpochMilli(it).atZone(zone()).toLocalDate() }

    companion object {
        private const val MAX_RECHECK_MS = 60_000L

        fun millisUntilNextDay(nowMs: Long, zone: ZoneId): Long {
            val now = Instant.ofEpochMilli(nowMs).atZone(zone)
            val next = now.toLocalDate().plusDays(1).atStartOfDay(zone)
            return Duration.between(now, next).toMillis()
        }

        private fun startOf(date: LocalDate, zone: ZoneId): Long =
            date.atStartOfDay(zone).toInstant().toEpochMilli()

        private fun List<StepWindowEntity>.toTimeWindows(): List<TimeWindow> =
            map { TimeWindow(it.startMs, it.endMs, it.steps) }
    }
}
