package com.example.stepcounterdemo.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BarChartMathTest {

    @Test
    fun `indexAt maps x to bar slot`() {
        assertEquals(0, BarChartMath.indexAt(0f, 240f, 24))
        assertEquals(10, BarChartMath.indexAt(105f, 240f, 24))
        assertEquals(23, BarChartMath.indexAt(239.9f, 240f, 24))
    }

    @Test
    fun `indexAt outside chart or empty returns null`() {
        assertNull(BarChartMath.indexAt(-1f, 240f, 24))
        assertNull(BarChartMath.indexAt(240f, 240f, 24))
        assertNull(BarChartMath.indexAt(10f, 240f, 0))
    }

    @Test
    fun `niceMax rounds up to 1-2-5 steps`() {
        assertEquals(10, BarChartMath.niceMax(0))
        assertEquals(5, BarChartMath.niceMax(5))
        assertEquals(50, BarChartMath.niceMax(37))
        assertEquals(100, BarChartMath.niceMax(100))
        assertEquals(1_000, BarChartMath.niceMax(812))
        assertEquals(20_000, BarChartMath.niceMax(12_345))
    }
}
