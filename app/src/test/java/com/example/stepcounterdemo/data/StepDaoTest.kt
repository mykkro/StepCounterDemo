package com.example.stepcounterdemo.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StepDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: StepDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), AppDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.stepDao()
    }

    @After
    fun tearDown() = db.close()

    private fun w(start: Long, end: Long, steps: Int = 10, boot: Int = 1) =
        StepWindowEntity(startMs = start, endMs = end, steps = steps, bootCount = boot)

    private fun anchor(total: Long) =
        SensorAnchorEntity(lastTotal = total, lastElapsedMs = 1, lastWallMs = 100, bootCount = 1)

    @Test
    fun `record inserts window and upserts the single anchor`() = runTest {
        assertNull(dao.getAnchor())
        dao.record(w(0, 100), anchor(10))
        dao.record(null, anchor(20))

        assertEquals(1, dao.getOverlapping(0, 1_000).size)
        assertEquals(20L, dao.getAnchor()!!.lastTotal)
    }

    @Test
    fun `getOverlapping excludes windows that only touch the range`() = runTest {
        dao.insertWindows(listOf(w(0, 100), w(100, 200), w(200, 300)))

        val result = dao.getOverlapping(100, 200)

        assertEquals(listOf(100L), result.map { it.startMs })
    }

    @Test
    fun `getUnsyncedClosed excludes open, synced and rejected windows`() = runTest {
        dao.insertWindows(
            listOf(
                w(0, 100),
                w(100, 200).copy(syncedAt = 5),
                w(200, 300).copy(syncError = "MALFORMED"),
                w(300, 1_000),
            )
        )

        val result = dao.getUnsyncedClosed(closedBeforeMs = 500)

        assertEquals(listOf(0L), result.map { it.startMs })
    }

    @Test
    fun `markSynced and markRejected act on every window sharing a guid`() = runTest {
        dao.insertWindows(listOf(w(0, 100), w(100, 200), w(200, 300)))
        val ids = dao.getOverlapping(0, 1_000).map { it.id }
        dao.assignGuid(ids.take(2), "g1")
        dao.assignGuid(listOf(ids[2]), "g2")

        dao.markSynced(listOf("g1"), syncedAt = 99)
        dao.markRejected("g2", "MALFORMED: bad")

        val all = dao.getOverlapping(0, 1_000)
        assertEquals(listOf(99L, 99L, null), all.map { it.syncedAt })
        assertEquals("MALFORMED: bad", all[2].syncError)
        assertEquals(0, dao.observePendingCount().first())
        assertEquals(1, dao.observeRejectedCount().first())
    }

    @Test
    fun `sum, first start and boot count queries`() = runTest {
        dao.insertWindows(listOf(w(50, 100, steps = 5, boot = -1), w(200, 300, steps = 7), w(400, 500, steps = 11)))

        assertEquals(18L, dao.sumStepsStartingFrom(200))
        assertEquals(50L, dao.firstStartMs())
        assertEquals(1, dao.countWithBootCount(-1))
    }

    @Test
    fun `deleteAnchor removes the stored anchor`() = runTest {
        dao.putAnchor(anchor(500))
        dao.deleteAnchor()
        assertNull(dao.getAnchor())
    }

    @Test
    fun `recordAll stores all windows and the anchor`() = runTest {
        dao.recordAll(listOf(w(0, 10), w(10, 20)), anchor(7))
        assertEquals(2, dao.getOverlapping(0, 100).size)
        assertEquals(7L, dao.getAnchor()?.lastTotal)
    }

    @Test
    fun `markOtherUser marks unsynced windows before the cutoff and whole guid groups only`() = runTest {
        dao.insertWindows(
            listOf(
                w(0, 100),       // id 1: before cutoff, pending -> marked
                w(100, 200),     // id 2: before cutoff, synced -> untouched
                w(200, 300),     // id 3: before cutoff, rejected -> untouched
                w(900, 1_000),   // id 4: before cutoff, guid G
                w(1_000, 1_100), // id 5: after cutoff, guid G -> marked with its group
                w(2_000, 2_100), // id 6: after cutoff -> untouched
            )
        )
        dao.assignGuid(listOf(2), "S")
        dao.markSynced(listOf("S"), 5)
        dao.assignGuid(listOf(3), "R")
        dao.markRejected("R", "MALFORMED")
        dao.assignGuid(listOf(4, 5), "G")

        assertEquals(3, dao.markOtherUser(cutoffMs = 1_000))

        val byStart = dao.getOverlapping(0, 10_000).associateBy { it.startMs }
        assertEquals(StepDao.OTHER_USER, byStart.getValue(0).syncError)
        assertNull(byStart.getValue(100).syncError)
        assertEquals("MALFORMED", byStart.getValue(200).syncError)
        assertEquals(StepDao.OTHER_USER, byStart.getValue(900).syncError)
        assertEquals(StepDao.OTHER_USER, byStart.getValue(1_000).syncError)
        assertNull(byStart.getValue(2_000).syncError)
        assertEquals(3, dao.observeOtherUserCount().first())
        assertEquals(1, dao.observeRejectedCount().first())
        assertEquals(1, dao.observePendingCount().first())
    }

    @Test
    fun `markOtherUser is idempotent`() = runTest {
        dao.insertWindows(listOf(w(0, 100), w(100, 200)))

        assertEquals(2, dao.markOtherUser(cutoffMs = 1_000))
        assertEquals(0, dao.markOtherUser(cutoffMs = 1_000))
    }
}
