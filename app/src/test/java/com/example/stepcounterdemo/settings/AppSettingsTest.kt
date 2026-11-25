package com.example.stepcounterdemo.settings

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AppSettingsTest {

    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("settings_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    @Test
    fun `goal is off by default with 10000 preset`() {
        val s = AppSettings(prefs)
        assertNull(s.goal.value)
        assertEquals(10_000, s.goalValue)
    }

    @Test
    fun `enabling goal publishes value and clamps it`() {
        val s = AppSettings(prefs)
        s.setGoal(true, 8_000)
        assertEquals(8_000, s.goal.value)

        s.setGoal(true, 5)
        assertEquals(AppSettings.MIN_GOAL, s.goal.value)

        s.setGoal(false, 9_000)
        assertNull(s.goal.value)
        assertEquals(9_000, AppSettings(prefs).goalValue)
    }
}
