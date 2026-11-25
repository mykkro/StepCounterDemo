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
}
