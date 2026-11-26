package com.example.stepcounterdemo.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeWalkTest {

    private val nowElapsed = 10_000_000L
    private val nowWall = 1_700_000_000_000L

    private fun walk(steps: Int, duration: Long, endedAgo: Long = 0, start: Long = 1000) =
        FakeWalk.readings(start, steps, duration, endedAgo, nowElapsed, nowWall, bootCount = 7)

    @Test
    fun `totals are cumulative and end at startTotal plus steps`() {
        val r = walk(steps = 50, duration = 60_000)
        assertEquals(50, r.size)
        assertEquals(1050L, r.last().total)
        assertTrue(r.zipWithNext().all { (a, b) -> b.total > a.total })
        assertTrue(r.first().total > 1000L)
        assertTrue(r.all { it.bootCount == 7 })
    }

    @Test
    fun `timestamps are strictly increasing and bounded by the walk window`() {
        val endedAgo = 3_600_000L
        val duration = 600_000L
        val r = walk(steps = 600, duration = duration, endedAgo = endedAgo)
        val end = nowElapsed - endedAgo
        assertEquals(end, r.last().elapsedMs)
        assertTrue(r.first().elapsedMs > end - duration)
        assertTrue(r.zipWithNext().all { (a, b) -> b.elapsedMs > a.elapsedMs })
    }

    @Test
    fun `wall and elapsed offset is consistent`() {
        val r = walk(steps = 20, duration = 10_000, endedAgo = 5_000)
        r.forEach { assertEquals(nowWall - nowElapsed, it.wallMs - it.elapsedMs) }
    }

    @Test
    fun `zero steps gives no readings`() {
        assertTrue(walk(steps = 0, duration = 1000).isEmpty())
    }

    @Test
    fun `large step counts are grouped but the total stays exact`() {
        val r = walk(steps = 5_000, duration = 10_000, start = 42)
        assertTrue(r.size <= 100)
        assertTrue(r.zipWithNext().all { (a, b) -> b.elapsedMs - a.elapsedMs >= 100 })
        assertEquals(5_042L, r.last().total)
        assertTrue(r.zipWithNext().all { (a, b) -> b.total > a.total })
    }
}
