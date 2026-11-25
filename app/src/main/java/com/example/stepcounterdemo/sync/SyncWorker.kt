package com.example.stepcounterdemo.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.stepcounterdemo.StepCounterApplication
import kotlinx.coroutines.CancellationException

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as StepCounterApplication
        val outcome = try {
            app.syncEngine.run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("SyncWorker", "Sync failed", e)
            SyncOutcome.Retry(e.message ?: e.javaClass.simpleName)
        }
        app.syncStatus.record(outcome)
        return when (outcome) {
            is SyncOutcome.Success, SyncOutcome.NotConfigured -> Result.success()
            is SyncOutcome.Retry -> Result.retry()
            is SyncOutcome.Failed -> Result.failure()
        }
    }
}
