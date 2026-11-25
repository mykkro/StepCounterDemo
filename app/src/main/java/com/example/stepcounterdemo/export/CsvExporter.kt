package com.example.stepcounterdemo.export

import com.example.stepcounterdemo.data.StepWindowEntity
import com.example.stepcounterdemo.stats.DayBucket
import com.example.stepcounterdemo.stats.HourBucket
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class CsvGranularity { HOURLY, DAILY, RAW }

/** UTF-8 text, comma separator, '\n' line endings, header row, English column names, no BOM. */
object CsvExporter {

    private val isoSeconds = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")

    fun writeHourly(rows: List<HourBucket>, out: Appendable) {
        out.append("date,hour,steps\n")
        for (r in rows) out.append("${r.date},${r.hourOfDay},${r.steps}\n")
    }

    fun writeDaily(rows: List<DayBucket>, out: Appendable) {
        out.append("date,steps\n")
        for (r in rows) out.append("${r.date},${r.steps}\n")
    }

    fun writeRaw(rows: List<StepWindowEntity>, zone: ZoneId, out: Appendable) {
        out.append("start,end,steps,synced\n")
        for (r in rows) {
            out.append("${iso(r.startMs, zone)},${iso(r.endMs, zone)},${r.steps},${r.syncedAt != null}\n")
        }
    }

    fun fileName(granularity: CsvGranularity, from: LocalDate, to: LocalDate): String =
        "steps_${granularity.name.lowercase()}_${from}_${to}.csv"

    private fun iso(epochMs: Long, zone: ZoneId): String =
        Instant.ofEpochMilli(epochMs).atZone(zone).format(isoSeconds)
}
