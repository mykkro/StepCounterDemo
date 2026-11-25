package com.example.stepcounterdemo.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LegacyMigratorTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var dao: StepDao
    private lateinit var prefs: SharedPreferences
    private val now = 1_000_000_000L
    private val hour = 3_600_000L

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        dao = db.stepDao()
        prefs = context.getSharedPreferences("test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("device_guid", "dev-1").commit()
        context.deleteDatabase(LegacyMigrator.LEGACY_DB_NAME)
    }

    @After
    fun tearDown() = db.close()

    private fun createLegacyDb(rows: List<Pair<Long, Int>>) {
        val file = context.getDatabasePath(LegacyMigrator.LEGACY_DB_NAME)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { legacy ->
            legacy.execSQL("CREATE TABLE hourly_steps (hourKey INTEGER PRIMARY KEY, stepCount INTEGER NOT NULL DEFAULT 0)")
            rows.forEach { legacy.execSQL("INSERT INTO hourly_steps VALUES (?, ?)", arrayOf<Any>(it.first, it.second)) }
        }
    }

    private fun migrator() = LegacyMigrator(context, dao, prefs, clock = { now })

    private suspend fun allWindows() = dao.getOverlapping(Long.MIN_VALUE, Long.MAX_VALUE)

    @Test
    fun `no legacy database is a no-op`() = runTest {
        migrator().migrateIfNeeded()
        assertTrue(allWindows().isEmpty())
    }

    @Test
    fun `rows become hour windows split by sync watermark`() = runTest {
        prefs.edit().putLong("last_synced_hour", 101).commit()
        createLegacyDb(listOf(100L to 50, 101L to 60, 102L to 70, 103L to 0))

        migrator().migrateIfNeeded()

        val windows = allWindows()
        assertEquals(listOf(100L * hour, 101L * hour, 102L * hour), windows.map { it.startMs })
        assertEquals(listOf(101L * hour, 102L * hour, 103L * hour), windows.map { it.endMs })
        assertEquals(listOf(50, 60, 70), windows.map { it.steps })
        assertEquals(listOf(now, now, null), windows.map { it.syncedAt })
        assertEquals(
            UUID.nameUUIDFromBytes("dev-1:102".toByteArray()).toString(),
            windows[2].syncGuid
        )
        assertTrue(windows.all { it.bootCount == LegacyMigrator.LEGACY_BOOT_COUNT })
        assertFalse(context.getDatabasePath(LegacyMigrator.LEGACY_DB_NAME).exists())
        assertFalse(prefs.contains("last_synced_hour"))
    }

    @Test
    fun `without watermark every row is unsynced`() = runTest {
        createLegacyDb(listOf(100L to 50))

        migrator().migrateIfNeeded()

        assertNull(allWindows().single().syncedAt)
    }

    @Test
    fun `unreadable legacy file is kept and retried`() = runTest {
        prefs.edit().putLong("last_synced_hour", 101).commit()
        val file = context.getDatabasePath(LegacyMigrator.LEGACY_DB_NAME)
        file.parentFile?.mkdirs()
        file.writeText("not a database")

        val result = runCatching { migrator().migrateIfNeeded() }

        assertTrue(result.isFailure)
        assertTrue(allWindows().isEmpty())
        assertTrue(file.exists())
        assertTrue(prefs.contains("last_synced_hour"))
    }

    @Test
    fun `rerun after interrupted migration does not duplicate`() = runTest {
        createLegacyDb(listOf(100L to 50))
        dao.insertWindows(
            listOf(StepWindowEntity(startMs = 100 * hour, endMs = 101 * hour, steps = 50, bootCount = LegacyMigrator.LEGACY_BOOT_COUNT))
        )

        migrator().migrateIfNeeded()

        assertEquals(1, allWindows().size)
        assertFalse(context.getDatabasePath(LegacyMigrator.LEGACY_DB_NAME).exists())
    }
}
