package com.example.stepcounterdemo.export

import com.example.stepcounterdemo.data.StepWindowEntity
import com.example.stepcounterdemo.stats.DayBucket
import com.example.stepcounterdemo.stats.HourBucket
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class CsvExporterTest {

    private val prague = ZoneId.of("Europe/Prague")
    private val day = LocalDate.of(2026, 11, 25)

    @Test
    fun `hourly csv includes zero rows`() {
        val out = StringBuilder()
        CsvExporter.writeHourly(
            listOf(HourBucket(0, 1, day, 13, 0), HourBucket(1, 2, day, 14, 812)),
            out
        )
        assertEquals("date,hour,steps\n2026-11-25,13,0\n2026-11-25,14,812\n", out.toString())
    }

    @Test
    fun `daily csv`() {
        val out = StringBuilder()
        CsvExporter.writeDaily(listOf(DayBucket(day, 9431), DayBucket(day.plusDays(1), 0)), out)
        assertEquals("date,steps\n2026-11-25,9431\n2026-11-26,0\n", out.toString())
    }

    @Test
    fun `raw csv uses ISO timestamps with offset and synced flag`() {
        val start = ZonedDateTime.of(2026, 11, 25, 14, 0, 3, 456_000_000, prague).toInstant().toEpochMilli()
        val end = ZonedDateTime.of(2026, 11, 25, 14, 5, 10, 0, prague).toInstant().toEpochMilli()
        val out = StringBuilder()
        CsvExporter.writeRaw(
            listOf(
                StepWindowEntity(startMs = start, endMs = end, steps = 412, bootCount = 1, syncedAt = 5),
                StepWindowEntity(startMs = start, endMs = end, steps = 1, bootCount = 1),
            ),
            prague, out
        )
        assertEquals(
            "start,end,steps,synced\n" +
                "2026-11-25T14:00:03+01:00,2026-11-25T14:05:10+01:00,412,true\n" +
                "2026-11-25T14:00:03+01:00,2026-11-25T14:05:10+01:00,1,false\n",
            out.toString()
        )
    }

    @Test
    fun `file name encodes granularity and range`() {
        assertEquals(
            "steps_hourly_2026-11-01_2026-11-25.csv",
            CsvExporter.fileName(CsvGranularity.HOURLY, LocalDate.of(2026, 11, 1), day)
        )
    }
}
