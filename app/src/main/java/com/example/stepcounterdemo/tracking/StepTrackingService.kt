package com.example.stepcounterdemo.tracking

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener2
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.ServiceCompat
import com.example.stepcounterdemo.StepCounterApplication
import com.example.stepcounterdemo.data.StepDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

/**
 * Always-on foreground service. Registers TYPE_STEP_COUNTER with a 5-minute hardware batch latency
 * (0 while UI is visible), debounces readings and persists them through [StepRecorder].
 */
class StepTrackingService : Service(), SensorEventListener2 {

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e -> Log.e(TAG, "Tracking coroutine failed", e) }
    )
    private val flushMutex = Mutex()
    private lateinit var dao: StepDao
    private lateinit var sensorManager: SensorManager
    private var sensor: Sensor? = null

    private val pendingLock = Any()
    private val pending = mutableListOf<SensorReading>()
    private var flushJob: Job? = null
    private var lastNotificationAt = 0L
    private var bootCount = 0
    // true once a source change (if any) has dropped the stale anchor; false if that failed or was cancelled.
    // Persisting waits for it and is skipped on false (readings stay buffered).
    private val anchorReady = CompletableDeferred<Boolean>()

    override fun onCreate() {
        super.onCreate()
        bootCount = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, 0)
        dao = (application as StepCounterApplication).stepDao
        val useFake = FakeStepSource.isEnabled(this)
        resetAnchorOnSourceChange(if (useFake) TrackingSource.FAKE else TrackingSource.HARDWARE)
        sensorManager = getSystemService(SensorManager::class.java)
        sensor = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)

        TrackingNotifications.createChannel(this)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH else 0
        try {
            ServiceCompat.startForeground(this, TrackingNotifications.NOTIFICATION_ID, TrackingNotifications.build(this, null), type)
        } catch (e: RuntimeException) {
            Log.w(TAG, "startForeground failed (permission revoked?)", e)
            stopSelf()
            return
        }
        if (useFake) {
            Log.i(TAG, "Debug fake step sensor active; hardware sensor not registered")
            FakeStepSource.readings.onEach { batch ->
                mainHandler.post { if (!destroyed) onReadings(batch) }
            }.launchIn(scope)
            return
        }
        if (sensor == null) {
            stopSelf()
            return
        }
        TrackingController.uiVisible.onEach { visible -> registerSensor(visible) }.launchIn(scope)
    }

    private fun resetAnchorOnSourceChange(current: String) {
        val prefs = getSharedPreferences(StepCounterApplication.PREFS, MODE_PRIVATE)
        val stored = prefs.getString(TrackingSource.KEY, null)
        val job = scope.launch {
            try {
                if (TrackingSource.shouldResetAnchor(stored, current)) {
                    Log.i(TAG, "Tracking source $stored -> $current: dropping sensor anchor")
                    dao.deleteAnchor()
                    prefs.edit().putString(TrackingSource.KEY, current).commit()
                }
                anchorReady.complete(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Could not drop stale sensor anchor; readings will not be persisted", e)
                anchorReady.complete(false)
            }
        }
        // Covers cancellation before the body ever ran (scope cancelled in onDestroy): never leave it pending.
        job.invokeOnCompletion { anchorReady.complete(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    // All registration logic runs on the main thread; the switcher is only touched from there.
    private val mainHandler = Handler(Looper.getMainLooper())
    private var destroyed = false // main thread only
    private val timeoutRunnable: Runnable = Runnable { if (!destroyed) modeSwitcher.onTimeout() }
    private val modeSwitcher: SensorModeSwitcher = SensorModeSwitcher(object : SensorModeSwitcher.Ops {
        override fun register(live: Boolean) {
            val s = sensor ?: return
            val latencyUs = if (live) 0 else MAX_REPORT_LATENCY_US
            sensorManager.registerListener(this@StepTrackingService, s, SensorManager.SENSOR_DELAY_NORMAL, latencyUs)
        }

        override fun unregister(): Unit = sensorManager.unregisterListener(this@StepTrackingService)

        override fun flush(): Boolean = sensorManager.flush(this@StepTrackingService)

        override fun scheduleTimeout() {
            mainHandler.postDelayed(timeoutRunnable, FLUSH_TIMEOUT_MS)
        }

        override fun cancelTimeout(): Unit = mainHandler.removeCallbacks(timeoutRunnable)
    })

    private fun registerSensor(live: Boolean) {
        mainHandler.post { if (!destroyed) modeSwitcher.request(live) }
    }

    override fun onFlushCompleted(sensor: Sensor) {
        mainHandler.post { if (!destroyed) modeSwitcher.onFlushCompleted() }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val elapsedMs = event.timestamp / 1_000_000L
        val wallMs = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - elapsedMs)
        onReadings(listOf(SensorReading(event.values[0].toLong(), elapsedMs, wallMs, bootCount)))
    }

    /** Buffers readings and schedules the debounced flush. Main thread. */
    private fun onReadings(readings: List<SensorReading>) {
        synchronized(pendingLock) { pending += readings }
        if (flushJob?.isActive != true) {
            val debounce = if (TrackingController.uiVisible.value) LIVE_FLUSH_MS else BACKGROUND_FLUSH_MS
            flushJob = scope.launch {
                delay(debounce)
                flush()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    private suspend fun persistLatest() = flushMutex.withLock {
        if (!anchorReady.await()) {
            Log.w(TAG, "Sensor anchor reset not done; keeping readings buffered")
            return@withLock
        }
        val drained = synchronized(pendingLock) {
            if (pending.isEmpty()) return@withLock
            pending.toList().also { pending.clear() }
        }
        try {
            val result = StepRecorder.recordBatch(drained, dao.getAnchor()?.toAnchor())
            if (result.clampedCount > 0) {
                Log.w(
                    TAG,
                    "Implausible step delta clamped to ${StepRecorder.MAX_STEPS_PER_SECOND} steps/s " +
                        "in ${result.clampedCount} reading(s)"
                )
            }
            val anchor = result.anchor ?: return@withLock
            dao.recordAll(result.windows.map { it.toEntity() }, anchor.toEntity())
        } catch (e: Throwable) {
            // Put the readings back so the next flush retries them.
            synchronized(pendingLock) { pending.addAll(0, drained) }
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to persist step readings", e)
        }
    }

    private suspend fun flush() {
        persistLatest()
        try {
            maybeUpdateNotification()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update notification", e)
        }
    }

    private suspend fun maybeUpdateNotification() {
        val now = SystemClock.elapsedRealtime()
        if (lastNotificationAt != 0L && now - lastNotificationAt < NOTIFICATION_INTERVAL_MS) return
        lastNotificationAt = now
        val today = LocalDate.now()
        val total = (application as StepCounterApplication).stats.hourlyRange(today, today).sumOf { it.steps.toLong() }
        TrackingNotifications.update(this, total)
    }

    override fun onDestroy() {
        destroyed = true
        scope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        if (::sensorManager.isInitialized) sensorManager.unregisterListener(this)
        if (::dao.isInitialized) {
            try {
                runBlocking {
                    // Never block the main thread on a reset that has not finished (e.g. stopped right after create).
                    if (anchorReady.isCompleted) persistLatest()
                    // Pausing: the final flush above ran after setPaused deleted the anchor, so drop it again.
                    if (Tracking.isPaused(this@StepTrackingService)) dao.deleteAnchor()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to persist step reading on destroy", e)
            }
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "StepTrackingService"
        private const val MAX_REPORT_LATENCY_US = 300_000_000 // 5 min
        private const val FLUSH_TIMEOUT_MS = 3_000L
        private const val LIVE_FLUSH_MS = 2_000L
        private const val BACKGROUND_FLUSH_MS = 60_000L
        private const val NOTIFICATION_INTERVAL_MS = 60_000L
    }
}
