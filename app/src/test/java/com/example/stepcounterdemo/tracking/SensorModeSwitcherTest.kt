package com.example.stepcounterdemo.tracking

import org.junit.Assert.assertEquals
import org.junit.Test

class SensorModeSwitcherTest {

    private class FakeOps(var flushSupported: Boolean = true) : SensorModeSwitcher.Ops {
        val calls = mutableListOf<String>()
        override fun register(live: Boolean) { calls += "register($live)" }
        override fun unregister() { calls += "unregister" }
        override fun flush(): Boolean { calls += "flush"; return flushSupported }
        override fun scheduleTimeout() { calls += "scheduleTimeout" }
        override fun cancelTimeout() { calls += "cancelTimeout" }
    }

    private fun newSwitcher(ops: FakeOps = FakeOps()) = SensorModeSwitcher(ops) to ops

    @Test
    fun `first background request registers directly without flush`() {
        val (s, ops) = newSwitcher()
        s.request(false)
        assertEquals(listOf("register(false)"), ops.calls)
        assertEquals(false, s.registeredLive)
    }

    @Test
    fun `first live request registers then flushes`() {
        val (s, ops) = newSwitcher()
        s.request(true)
        assertEquals(listOf("register(true)", "flush"), ops.calls)
        assertEquals(true, s.registeredLive)
    }

    @Test
    fun `mode switch waits for flush completion before re-registering`() {
        val (s, ops) = newSwitcher()
        s.request(false)
        ops.calls.clear()
        s.request(true)
        assertEquals(listOf("flush", "scheduleTimeout"), ops.calls)
        assertEquals(false, s.registeredLive)
        ops.calls.clear()
        s.onFlushCompleted()
        assertEquals(listOf("cancelTimeout", "unregister", "register(true)", "flush"), ops.calls)
        assertEquals(true, s.registeredLive)
    }

    @Test
    fun `unsupported flush applies the switch immediately`() {
        val (s, ops) = newSwitcher(FakeOps(flushSupported = false))
        s.request(false)
        ops.calls.clear()
        s.request(true)
        assertEquals("unregister", ops.calls.first { it != "flush" && it != "cancelTimeout" && it != "scheduleTimeout" })
        assertEquals(true, s.registeredLive)
        assertEquals(1, ops.calls.count { it == "register(true)" })
    }

    @Test
    fun `timeout applies pending switch and later flush completion is a no-op`() {
        val (s, ops) = newSwitcher()
        s.request(false)
        s.request(true)
        ops.calls.clear()
        s.onTimeout()
        assertEquals(true, s.registeredLive)
        assertEquals(1, ops.calls.count { it == "register(true)" })
        ops.calls.clear()
        s.onFlushCompleted()
        assertEquals(emptyList<String>(), ops.calls)
    }

    @Test
    fun `same mode request does not re-register`() {
        val (s, ops) = newSwitcher()
        s.request(false)
        ops.calls.clear()
        s.request(false)
        assertEquals(emptyList<String>(), ops.calls)
    }

    @Test
    fun `latest request wins when switches overlap`() {
        val (s, ops) = newSwitcher()
        s.request(false)
        s.request(true)
        s.request(false)
        ops.calls.clear()
        s.onFlushCompleted()
        assertEquals(false, s.registeredLive)
        // Final mode equals the registered one, so nothing needs re-registering or may register live.
        assertEquals(0, ops.calls.count { it == "register(true)" })
        assertEquals(true, ops.calls.count { it == "register(false)" } <= 1)
    }
}
