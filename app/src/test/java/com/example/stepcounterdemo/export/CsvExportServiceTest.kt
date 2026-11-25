package com.example.stepcounterdemo.export

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.stepcounterdemo.data.AppDatabase
import com.example.stepcounterdemo.data.StepWindowEntity
import com.example.stepcounterdemo.stats.StatsRepository
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.StringWriter
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CsvExportServiceTest {

    private val prague = ZoneId.of("Europe/Prague")
    private val day = LocalDate.of(2026, 11, 25)
    private lateinit var db: AppDatabase
    private lateinit var service: CsvExportService

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        service = CsvExportService(StatsRepository(db.stepDao(), { prague }, { 0L }), { prague })
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `daily export of stored windows`() = runTest {
        val start = ZonedDateTime.of(2026, 11, 25, 10, 0, 0, 0, prague).toInstant().toEpochMilli()
        db.stepDao().insertWindows(listOf(StepWindowEntity(startMs = start, endMs = start + 60_000, steps = 120, bootCount = 1)))
        val out = StringWriter()

        service.write(CsvGranularity.DAILY, day, day.plusDays(1), out)

        assertEquals("date,steps\n2026-11-25,120\n2026-11-26,0\n", out.toString())
    }

    @Test
    fun `raw export of empty range is header only`() = runTest {
        val out = StringWriter()
        service.write(CsvGranularity.RAW, day, day, out)
        assertEquals("start,end,steps,synced\n", out.toString())
    }

    @Test
    fun `hourly export of one empty day has 24 zero rows`() = runTest {
        val out = StringWriter()
        service.write(CsvGranularity.HOURLY, day, day, out)
        assertEquals(25, out.toString().trimEnd().lines().size)
    }
}
