package com.example.stepcounterdemo.sync

import com.example.stepcounterdemo.data.StepWindowEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class WindowCoalescerTest {

    private val min = 60_000L

    private fun w(id: Long, start: Long, end: Long, steps: Int = 10, boot: Int = 1, guid: String? = null) =
        StepWindowEntity(id = id, startMs = start, endMs = end, steps = steps, bootCount = boot, syncGuid = guid)

    @Test
    fun `contiguous one-minute windows merge into five-minute units`() {
        val windows = (0 until 7).map { w(it.toLong() + 1, it * min, (it + 1) * min) }

        val units = WindowCoalescer.coalesce(windows)

        assertEquals(2, units.size)
        assertEquals(UploadUnit(null, listOf(1L, 2, 3, 4, 5), 0, 5 * min, 50), units[0])
        assertEquals(UploadUnit(null, listOf(6L, 7), 5 * min, 7 * min, 20), units[1])
    }

    @Test
    fun `a gap longer than one second splits units`() {
        val units = WindowCoalescer.coalesce(listOf(w(1, 0, min), w(2, min + 2_000, 2 * min)))
        assertEquals(2, units.size)
    }

    @Test
    fun `a small gap is merged`() {
        val units = WindowCoalescer.coalesce(listOf(w(1, 0, min), w(2, min + 500, 2 * min)))
        assertEquals(1, units.size)
    }

    @Test
    fun `boot count change splits units`() {
        val units = WindowCoalescer.coalesce(listOf(w(1, 0, min, boot = 1), w(2, min, 2 * min, boot = 2)))
        assertEquals(2, units.size)
    }

    @Test
    fun `windows with an existing guid stay grouped under that guid`() {
        val units = WindowCoalescer.coalesce(
            listOf(w(1, 0, min, guid = "g"), w(2, min, 2 * min, guid = "g"), w(3, 2 * min, 3 * min))
        )
        assertEquals(UploadUnit("g", listOf(1L, 2), 0, 2 * min, 20), units[0])
        assertEquals(UploadUnit(null, listOf(3L), 2 * min, 3 * min, 10), units[1])
    }

    @Test
    fun `a window longer than five minutes is its own unit`() {
        val units = WindowCoalescer.coalesce(listOf(w(1, 0, 10 * min), w(2, 10 * min, 11 * min)))
        assertEquals(listOf(listOf(1L), listOf(2L)), units.map { it.windowIds })
    }
}
