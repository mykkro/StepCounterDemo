package com.example.stepcounterdemo.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepRecorderTest {

    private fun reading(total: Long, elapsed: Long, wall: Long, boot: Int = 1) =
        SensorReading(total, elapsed, wall, boot)

    private fun anchor(total: Long, elapsed: Long, wall: Long, boot: Int = 1) =
        Anchor(total, elapsed, wall, boot)

    @Test
    fun `first reading only stores an anchor`() {
        val r = StepRecorder.record(reading(500, 10_000, 1_000_000), null)
        assertNull(r.window)
        assertEquals(anchor(500, 10_000, 1_000_000), r.anchor)
    }

    @Test
    fun `positive delta yields window spanning elapsed time`() {
        val r = StepRecorder.record(reading(600, 310_000, 1_300_000), anchor(500, 10_000, 1_000_000))
        assertEquals(RecordedWindow(1_000_000, 1_300_000, 100, 1), r.window)
        assertEquals(anchor(600, 310_000, 1_300_000), r.anchor)
        assertFalse(r.clamped)
    }

    @Test
    fun `zero delta yields no window but advances the anchor`() {
        val r = StepRecorder.record(reading(500, 310_000, 1_300_000), anchor(500, 10_000, 1_000_000))
        assertNull(r.window)
        assertEquals(anchor(500, 310_000, 1_300_000), r.anchor)
    }

    @Test
    fun `wall clock jump does not distort window duration`() {
        val r = StepRecorder.record(reading(600, 310_000, 50_000_000), anchor(500, 10_000, 1_000_000))
        assertEquals(RecordedWindow(49_700_000, 50_000_000, 100, 1), r.window)
    }

    @Test
    fun `reboot attributes steps since boot to a window starting at boot time`() {
        val r = StepRecorder.record(reading(120, 60_000, 2_000_000, boot = 2), anchor(9_000, 5_000_000, 1_000_000, boot = 1))
        assertEquals(RecordedWindow(1_940_000, 2_000_000, 120, 2), r.window)
        assertEquals(anchor(120, 60_000, 2_000_000, boot = 2), r.anchor)
    }

    @Test
    fun `reboot window never starts before the previous anchor`() {
        val r = StepRecorder.record(reading(120, 60_000, 2_000_000, boot = 2), anchor(9_000, 5_000_000, 1_990_000, boot = 1))
        assertEquals(RecordedWindow(1_990_000, 2_000_000, 50, 2), r.window)
        assertTrue(r.clamped)
    }

    @Test
    fun `reboot with zero total yields no window`() {
        val r = StepRecorder.record(reading(0, 60_000, 2_000_000, boot = 2), anchor(9_000, 5_000_000, 1_000_000, boot = 1))
        assertNull(r.window)
        assertEquals(2, r.anchor.bootCount)
    }

    @Test
    fun `counter decrease without boot change resets the baseline`() {
        val r = StepRecorder.record(reading(10, 310_000, 1_300_000), anchor(500, 10_000, 1_000_000))
        assertNull(r.window)
        assertEquals(10L, r.anchor.lastTotal)
    }

    @Test
    fun `implausible delta is clamped to max rate`() {
        val r = StepRecorder.record(reading(10_000, 60_000, 60_000), anchor(0, 0, 0))
        assertEquals(300, r.window!!.steps)
        assertTrue(r.clamped)
    }

    @Test
    fun `non-positive elapsed duration is treated as one second`() {
        val r = StepRecorder.record(reading(103, 10_000, 1_000_000), anchor(100, 10_000, 1_000_000))
        assertEquals(RecordedWindow(999_000, 1_000_000, 3, 1), r.window)
    }

    // --- recordBatch ---

    private val t0Wall = 1_000_000_000L
    private val t0Elapsed = 10_000_000L
    private val threeHours = 3 * 3_600_000L

    private fun walk(fromTotal: Long, count: Int, startOffsetMs: Long, boot: Int = 1) =
        (1..count).map { i ->
            val off = startOffsetMs + i * 1_000L
            reading(fromTotal + i, t0Elapsed + off, t0Wall + off, boot)
        }

    @Test
    fun `batch after long idle gap keeps walk out of the gap window`() {
        val r = StepRecorder.recordBatch(
            walk(1000, 300, threeHours),
            anchor(1000, t0Elapsed, t0Wall)
        )
        assertEquals(300, r.windows.sumOf { it.steps })
        val first = r.windows.first()
        assertTrue(first.steps <= 1)
        assertEquals(t0Wall, first.startMs)
        val walkStart = t0Wall + threeHours
        r.windows.drop(1).forEach {
            assertTrue(it.startMs >= walkStart)
            assertTrue(it.endMs <= walkStart + 300_000L)
        }
        assertEquals(0, r.clampedCount)
        assertEquals(1300L, r.anchor?.lastTotal)
    }

    @Test
    fun `pause in the middle of a walk yields three windows`() {
        val part1 = walk(1000, 60, 0)
        val part2 = (1..60).map { i ->
            val off = 60_000L + 120_000L + i * 1_000L
            reading(1060L + i, t0Elapsed + off, t0Wall + off)
        }
        val r = StepRecorder.recordBatch(part1 + part2, anchor(1000, t0Elapsed, t0Wall))
        assertEquals(3, r.windows.size)
        assertEquals(120, r.windows.sumOf { it.steps })
    }

    @Test
    fun `empty batch returns anchor unchanged`() {
        val a = anchor(1000, t0Elapsed, t0Wall)
        val r = StepRecorder.recordBatch(emptyList(), a)
        assertTrue(r.windows.isEmpty())
        assertEquals(a, r.anchor)
        assertEquals(0, r.clampedCount)
        assertNull(StepRecorder.recordBatch(emptyList(), null).anchor)
    }

    @Test
    fun `recordBatch skips readings not newer than the anchor`() {
        val readings = listOf(
            reading(100, 10_000, 1_010_000),
            reading(150, 20_000, 1_020_000),
            reading(200, 30_000, 1_030_000),
            reading(260, 50_000, 1_050_000)
        )
        val r = StepRecorder.recordBatch(readings, anchor(200, 30_000, 1_030_000))
        assertEquals(1, r.windows.size)
        assertEquals(60, r.windows.single().steps)
        assertEquals(260L, r.anchor?.lastTotal)
    }

    @Test
    fun `recordBatch replaying an already-persisted batch adds nothing`() {
        val a = anchor(1000, t0Elapsed, t0Wall)
        val readings = walk(1000, 20, 0)
        val first = StepRecorder.recordBatch(readings, a)
        assertTrue(first.windows.isNotEmpty())
        val second = StepRecorder.recordBatch(readings, first.anchor)
        assertTrue(second.windows.isEmpty())
        assertEquals(first.anchor, second.anchor)
    }

    @Test
    fun `reboot inside a batch keeps boot counts separate`() {
        val before = walk(1000, 5, 0)
        val after = (1..5).map { i ->
            val off = 100_000L + i * 1_000L
            reading(i.toLong() * 2, 5_000L + i * 1_000L, t0Wall + off, boot = 2)
        }
        val r = StepRecorder.recordBatch(before + after, anchor(1000, t0Elapsed, t0Wall))
        assertEquals(listOf(1, 2), r.windows.map { it.bootCount })
        assertEquals(5 + 10, r.windows.sumOf { it.steps })
    }
}
