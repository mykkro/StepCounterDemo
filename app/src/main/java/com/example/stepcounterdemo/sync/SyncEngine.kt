package com.example.stepcounterdemo.sync

import android.util.Log
import com.example.stepcounterdemo.data.StepDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

sealed interface SyncOutcome {
    data class Success(val accepted: Int, val rejected: Int) : SyncOutcome
    data object NotConfigured : SyncOutcome
    data class Retry(val reason: String) : SyncOutcome
    data class Failed(val failure: SyncFailure) : SyncOutcome
}

enum class SyncFailure { INCOMPATIBLE_SERVER, AUTH_FAILED, DEVICE_REJECTED, BAD_REQUEST }

/** One upload pass: coalesce closed unsynced windows, assign + persist GUIDs, send in batches. */
class SyncEngine(
    private val dao: StepDao,
    private val api: ApiClient,
    private val credentials: CredentialStore,
    private val deviceGuid: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newGuid: () -> String = { UUID.randomUUID().toString() },
) {

    private data class Session(val token: String, val humanId: String, val userChanged: Boolean = false)

    private class Stop(val outcome: SyncOutcome) : Exception()

    suspend fun run(): SyncOutcome = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                runLocked()
            } catch (stop: Stop) {
                stop.outcome
            }
        }
    }

    private suspend fun runLocked(): SyncOutcome {
        if (credentials.needsReentry) return SyncOutcome.Failed(SyncFailure.AUTH_FAILED)
        if (!credentials.hasCredentials()) return SyncOutcome.NotConfigured
        val host = credentials.host

        when (val v = api.checkApiVersion(host)) {
            is ApiClient.VersionResult.Incompatible -> return SyncOutcome.Failed(SyncFailure.INCOMPATIBLE_SERVER)
            is ApiClient.VersionResult.Failure -> return retry("version check", v.kind, v.detail)
            ApiClient.VersionResult.Compatible -> Unit
        }

        val closedBefore = clock() - CLOSE_DELAY_MS
        var units = pendingUnits(closedBefore)
        if (units.isEmpty()) return SyncOutcome.Success(0, 0)

        var session = session(host, forceRefresh = false)
        if (session.userChanged) {
            units = pendingUnits(closedBefore) // the previous user's windows are now excluded
            if (units.isEmpty()) return SyncOutcome.Success(0, 0)
        }
        var accepted = 0
        var rejected = 0
        for (batch in units.chunked(ApiClient.MAX_BATCH)) {
            var result = api.submitBatch(host, session.token, batch.map { it.toMeasurement(session.humanId) })
            if (result is ApiClient.BatchResult.Unauthorized) {
                session = session(host, forceRefresh = true)
                // Remaining units may contain the previous user's windows; the next run recomputes them.
                if (session.userChanged) return SyncOutcome.Success(accepted, rejected)
                result = api.submitBatch(host, session.token, batch.map { it.toMeasurement(session.humanId) })
            }
            when (result) {
                is ApiClient.BatchResult.Success -> {
                    val (a, r) = applyResult(batch, result)
                    accepted += a
                    rejected += r
                }
                ApiClient.BatchResult.Unauthorized -> return SyncOutcome.Failed(SyncFailure.AUTH_FAILED)
                ApiClient.BatchResult.DeviceRejected -> return SyncOutcome.Failed(SyncFailure.DEVICE_REJECTED)
                is ApiClient.BatchResult.BadRequest ->
                    return if (result.code == 408 || result.code == 429) SyncOutcome.Retry(httpErrorCode(result.code))
                    else SyncOutcome.Failed(SyncFailure.BAD_REQUEST)
                is ApiClient.BatchResult.ServerError -> return SyncOutcome.Retry(httpErrorCode(result.code))
                is ApiClient.BatchResult.NetworkError -> return retry("submit", result.kind, result.detail)
            }
        }
        return SyncOutcome.Success(accepted, rejected)
    }

    /** Coalesces closed pending windows and assigns + persists GUIDs before anything is sent. */
    private suspend fun pendingUnits(closedBefore: Long): List<UploadUnit> =
        WindowCoalescer.coalesce(dao.getUnsyncedClosed(closedBefore)).map { unit ->
            if (unit.guid != null) unit else {
                val guid = newGuid()
                dao.assignGuid(unit.windowIds, guid) // persisted before sending, so retries reuse it
                unit.copy(guid = guid)
            }
        }

    private fun retry(step: String, kind: ApiErrorKind, detail: String): SyncOutcome.Retry {
        Log.w("SyncEngine", "$step failed: $kind ($detail)")
        return SyncOutcome.Retry(apiErrorCode(kind, detail))
    }

    private suspend fun session(host: String, forceRefresh: Boolean): Session {
        val now = clock()
        if (!forceRefresh && credentials.jwt.isNotEmpty() && credentials.humanId.isNotEmpty() &&
            credentials.jwtExpiresAt - TOKEN_MARGIN_MS > now
        ) {
            return Session(credentials.jwt, credentials.humanId)
        }
        val usedToken = credentials.apiToken
        return when (val auth = api.authenticate(host, usedToken, deviceGuid())) {
            is ApiClient.AuthResult.Success -> {
                val previous = credentials.humanId
                val userChanged = previous.isNotEmpty() && previous != auth.humanId
                if (userChanged) {
                    // Mark before storing the new humanId: if we die in between, the next run detects it again.
                    val held = dao.markOtherUser(credentials.tokenChangedAt)
                    Log.w("SyncEngine", "API token belongs to another user; kept back $held windows of the previous user")
                }
                credentials.jwt = auth.token
                credentials.humanId = auth.humanId
                credentials.jwtExpiresAt = now + auth.expiresInSec * 1_000
                // Settings may have saved another token while we were authenticating (save() runs outside
                // the sync lock). Checked after our writes, so a save racing them is always seen: drop the
                // old user's JWT and authenticate again with the new token.
                if (credentials.apiToken != usedToken) {
                    credentials.jwt = ""
                    val again = session(host, forceRefresh = true)
                    return again.copy(userChanged = userChanged || again.userChanged)
                }
                Session(auth.token, auth.humanId, userChanged)
            }
            ApiClient.AuthResult.InvalidToken -> {
                credentials.jwt = ""
                throw Stop(SyncOutcome.Failed(SyncFailure.AUTH_FAILED))
            }
            ApiClient.AuthResult.DeviceRejected -> throw Stop(SyncOutcome.Failed(SyncFailure.DEVICE_REJECTED))
            is ApiClient.AuthResult.Failure -> throw Stop(retry("auth", auth.kind, auth.detail))
        }
    }

    /** Returns (synced count, rejected count). DUPLICATE counts as synced. */
    private suspend fun applyResult(batch: List<UploadUnit>, result: ApiClient.BatchResult.Success): Pair<Int, Int> {
        val byNormalized = batch.associateBy { ApiClient.normalizeGuid(it.guid!!) }
        val synced = result.accepted.mapNotNull { byNormalized[ApiClient.normalizeGuid(it)]?.guid }.toMutableList()
        var rejected = 0
        for (r in result.rejected) {
            val unit = byNormalized[ApiClient.normalizeGuid(r.guid)] ?: continue
            if (r.code == "DUPLICATE") {
                synced += unit.guid!!
            } else {
                dao.markRejected(unit.guid!!, listOfNotNull(r.code, r.detail).joinToString(": "))
                rejected++
            }
        }
        if (synced.isNotEmpty()) dao.markSynced(synced, clock())
        return synced.size to rejected
    }

    private fun UploadUnit.toMeasurement(humanId: String) =
        ApiClient.Measurement(guid!!, humanId, startMs, endMs, steps)

    companion object {
        const val CLOSE_DELAY_MS = 5 * 60_000L
        const val TOKEN_MARGIN_MS = 60_000L
        private val lock = Mutex()
    }
}
