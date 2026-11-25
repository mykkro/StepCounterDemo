package com.example.stepcounterdemo.export

import com.example.stepcounterdemo.stats.StatsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Writer
import java.time.LocalDate
import java.time.ZoneId

class CsvExportService(
    private val stats: StatsRepository,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {
    suspend fun write(granularity: CsvGranularity, from: LocalDate, toInclusive: LocalDate, out: Writer) =
        withContext(Dispatchers.IO) {
            when (granularity) {
                CsvGranularity.HOURLY -> CsvExporter.writeHourly(stats.hourlyRange(from, toInclusive), out)
                CsvGranularity.DAILY -> CsvExporter.writeDaily(stats.dailyRange(from, toInclusive), out)
                CsvGranularity.RAW -> CsvExporter.writeRaw(stats.rawRange(from, toInclusive), zone(), out)
            }
            out.flush()
        }
}
