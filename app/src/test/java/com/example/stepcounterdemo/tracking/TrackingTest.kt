package com.example.stepcounterdemo.tracking

import android.Manifest
import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TrackingTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        app.getSharedPreferences("app_prefs", 0).edit().clear().commit()
    }

    private fun addStepSensor() {
        val sm = app.getSystemService(SensorManager::class.java)
        shadowOf(sm).addSensor(ShadowSensor.newInstance(Sensor.TYPE_STEP_COUNTER))
    }

    @Test
    fun `no step sensor reports NO_SENSOR and does not start`() {
        assertEquals(TrackingStatus.NO_SENSOR, Tracking.status(app))
        assertFalse(Tracking.startIfAllowed(app))
    }

    @Test
    fun `missing permission reports NO_PERMISSION`() {
        addStepSensor()
        shadowOf(app).denyPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        assertEquals(TrackingStatus.NO_PERMISSION, Tracking.status(app))
    }

    @Test
    fun `paused and active states`() {
        addStepSensor()
        shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        assertEquals(TrackingStatus.ACTIVE, Tracking.status(app))

        Tracking.setPaused(app, true)
        assertEquals(TrackingStatus.PAUSED, Tracking.status(app))

        Tracking.setPaused(app, false)
        assertEquals(TrackingStatus.ACTIVE, Tracking.status(app))
    }
}
