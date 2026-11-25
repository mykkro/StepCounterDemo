package com.example.stepcounterdemo.sync

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SyncStatusStoreTest {

    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("status_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    @Test
    fun `success clears error, failures keep last success`() {
        val store = SyncStatusStore(prefs)
        assertEquals(SyncStatus(null, null), store.status.value)

        store.record(SyncOutcome.Success(3, 0), now = 1_000)
        assertEquals(SyncStatus(1_000, null), store.status.value)

        store.record(SyncOutcome.Failed(SyncFailure.AUTH_FAILED), now = 2_000)
        assertEquals(SyncStatus(1_000, "AUTH_FAILED"), store.status.value)

        store.record(SyncOutcome.Retry("timeout"), now = 3_000)
        assertEquals(SyncStatus(1_000, "timeout"), SyncStatusStore(prefs).status.value)

        store.record(SyncOutcome.NotConfigured, now = 4_000)
        assertEquals(SyncStatus(1_000, "timeout"), store.status.value)
    }
}
