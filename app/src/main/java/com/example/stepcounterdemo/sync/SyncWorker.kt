package com.example.stepcounterdemo.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.stepcounterdemo.StepCounterApplication

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as StepCounterApplication
        val outcome = app.syncEngine.run()
        app.syncStatus.record(outcome)
        return when (outcome) {
            is SyncOutcome.Success, SyncOutcome.NotConfigured -> Result.success()
            is SyncOutcome.Retry -> Result.retry()
            is SyncOutcome.Failed -> Result.failure()
        }
    }
}
