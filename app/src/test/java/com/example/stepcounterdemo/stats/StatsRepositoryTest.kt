package com.example.stepcounterdemo.stats

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.stepcounterdemo.data.AppDatabase
import com.example.stepcounterdemo.data.StepDao
import com.example.stepcounterdemo.data.StepWindowEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StatsRepositoryTest {

    private val prague = ZoneId.of("Europe/Prague")
    private val day = LocalDate.of(2026, 11, 25)
    private lateinit var db: AppDatabase
    private lateinit var dao: StepDao

    private fun at(h: Int, m: Int = 0, s: Int = 0, date: LocalDate = day): Long =
        ZonedDateTime.of(date.year, date.monthValue, date.dayOfMonth, h, m, s, 0, prague).toInstant().toEpochMilli()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.stepDao()
    }

    @After
    fun tearDown() = db.close()

    private fun repo(now: Long = at(12)) = StatsRepository(dao, { prague }, { now })

    @Test
    fun `empty database yields 24 zero buckets`() = runTest {
        val hours = repo().observeHourly(day).first()
        assertEquals(24, hours.size)
        assertEquals(0, hours.sumOf { it.steps })
        assertNull(repo().firstDate())
    }

    @Test
    fun `hourly and daily totals come from stored windows`() = runTest {
        dao.insertWindows(
            listOf(
                StepWindowEntity(startMs = at(8), endMs = at(8, 30), steps = 300, bootCount = 1),
                StepWindowEntity(startMs = at(9, 0, 0, day.plusDays(1)), endMs = at(9, 10, 0, day.plusDays(1)), steps = 50, bootCount = 1),
            )
        )
        val r = repo()

        assertEquals(300, r.observeHourly(day).first()[8].steps)
        assertEquals(listOf(300, 50), r.dailyRange(day, day.plusDays(1)).map { it.steps })
        assertEquals(listOf(300, 50), r.observeDaily(day, day.plusDays(1)).first().map { it.steps })
        assertEquals(48, r.hourlyRange(day, day.plusDays(1)).size)
        assertEquals(2, r.rawRange(day, day.plusDays(1)).size)
        assertEquals(day, r.firstDate())
        assertEquals(day, r.today())
    }

    @Test
    fun `millisUntilNextDay counts to local midnight`() {
        assertEquals(60_000L, StatsRepository.millisUntilNextDay(at(23, 59), prague))
    }

    @Test
    fun `observeToday emits the new date after midnight`() = runTest {
        var now = at(23, 59, 30)
        val repo = StatsRepository(dao, { prague }, { now })
        val dates = mutableListOf<LocalDate>()
        val job = launch { repo.observeToday().collect { dates += it } }

        runCurrent()
        assertEquals(listOf(day), dates)

        now += 31_000
        advanceTimeBy(31_001)
        runCurrent()
        assertEquals(listOf(day, day.plusDays(1)), dates)
        job.cancel()
    }

    @Test
    fun `observeToday notices a clock change within a minute`() = runTest {
        var now = at(12)
        val repo = StatsRepository(dao, { prague }, { now })
        val dates = mutableListOf<LocalDate>()
        val job = launch { repo.observeToday().collect { dates += it } }

        runCurrent()
        assertEquals(listOf(day), dates)

        now = at(12, date = day.plusDays(3))
        advanceTimeBy(60_001)
        runCurrent()
        assertEquals(listOf(day, day.plusDays(3)), dates)
        job.cancel()
    }
}
