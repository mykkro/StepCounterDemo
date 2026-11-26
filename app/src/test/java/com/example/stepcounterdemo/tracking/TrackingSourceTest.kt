package com.example.stepcounterdemo.tracking

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingSourceTest {
    @Test
    fun `reset when source changes or is unknown, not when unchanged`() {
        assertTrue(TrackingSource.shouldResetAnchor(null, TrackingSource.HARDWARE))
        assertTrue(TrackingSource.shouldResetAnchor(TrackingSource.HARDWARE, TrackingSource.FAKE))
        assertTrue(TrackingSource.shouldResetAnchor(TrackingSource.FAKE, TrackingSource.HARDWARE))
        assertFalse(TrackingSource.shouldResetAnchor(TrackingSource.FAKE, TrackingSource.FAKE))
        assertFalse(TrackingSource.shouldResetAnchor(TrackingSource.HARDWARE, TrackingSource.HARDWARE))
    }
}
