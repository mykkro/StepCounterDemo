package com.example.stepcounterdemo.sync

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

enum class ApiErrorKind { UNREACHABLE, INVALID_URL, BAD_RESPONSE, HTTP_ERROR }

/** Blocking client for Step Counter API v1.1 (server/1.1/API.md). Call from a background thread. */
class ApiClient(private val client: OkHttpClient = defaultClient()) {

    data class Measurement(val guid: String, val humanId: String, val startTime: Long, val endTime: Long, val stepCount: Int)

    data class Rejection(val guid: String, val code: String, val detail: String?)

    sealed interface AuthResult {
        data class Success(val token: String, val humanId: String, val expiresInSec: Long) : AuthResult
        data object InvalidToken : AuthResult
        data object DeviceRejected : AuthResult
        data class Failure(val kind: ApiErrorKind, val detail: String) : AuthResult
    }

    sealed interface BatchResult {
        data class Success(val accepted: Set<String>, val rejected: List<Rejection>) : BatchResult
        data object Unauthorized : BatchResult
        data object DeviceRejected : BatchResult
        data class BadRequest(val code: Int) : BatchResult
        data class ServerError(val code: Int) : BatchResult
        data class NetworkError(val kind: ApiErrorKind, val detail: String) : BatchResult
    }

    sealed interface VersionResult {
        data object Compatible : VersionResult
        data class Incompatible(val serverVersion: String) : VersionResult
        data class Failure(val kind: ApiErrorKind, val detail: String) : VersionResult
    }

    fun checkApiVersion(host: String): VersionResult = try {
        val request = Request.Builder().url(url(host, "/api/devices/stepcounter/version")).get().build()
        client.newCall(request).execute().use { response ->
            if (response.code != 200) return VersionResult.Failure(ApiErrorKind.HTTP_ERROR, httpErrorCode(response.code))
            val version = JSONObject(response.body?.string() ?: "{}").getString("version")
            if (isAtLeast(version, 1, 1)) VersionResult.Compatible else VersionResult.Incompatible(version)
        }
    } catch (e: Exception) {
        VersionResult.Failure(classify(e), detailOf(e))
    }

    fun authenticate(host: String, apiToken: String, deviceGuid: String): AuthResult = try {
        val body = JSONObject()
            .put("api_token", apiToken)
            .put("device_guid", deviceGuid)
            .put("device_type", "stepcounter")
            .toString().toRequestBody(JSON)
        val request = Request.Builder().url(url(host, "/api/devices/auth")).post(body).build()
        client.newCall(request).execute().use { response ->
            when (response.code) {
                200 -> {
                    val json = JSONObject(response.body?.string() ?: "{}")
                    val token = json.getString("token")
                    AuthResult.Success(token, jwtSub(token), json.optLong("expires_in", 3600))
                }
                400, 401 -> AuthResult.InvalidToken
                403 -> AuthResult.DeviceRejected
                else -> AuthResult.Failure(ApiErrorKind.HTTP_ERROR, httpErrorCode(response.code))
            }
        }
    } catch (e: Exception) {
        AuthResult.Failure(classify(e), detailOf(e))
    }

    fun submitBatch(host: String, token: String, measurements: List<Measurement>): BatchResult {
        require(measurements.size in 1..MAX_BATCH) { "Batch size must be 1..$MAX_BATCH" }
        return try {
            val array = JSONArray()
            measurements.forEach {
                array.put(
                    JSONObject()
                        .put("guid", it.guid)
                        .put("humanId", it.humanId)
                        .put("startTime", it.startTime)
                        .put("endTime", it.endTime)
                        .put("stepCount", it.stepCount)
                )
            }
            val body = JSONObject().put("measurements", array).toString().toRequestBody(JSON)
            val request = Request.Builder()
                .url(url(host, "/api/devices/measurements/stepcounter"))
                .addHeader("Authorization", "Bearer $token")
                .post(body)
                .build()
            client.newCall(request).execute().use { response ->
                when {
                    response.code == 200 -> parseBatch(JSONObject(response.body?.string() ?: "{}"))
                    response.code == 401 -> BatchResult.Unauthorized
                    response.code == 403 -> BatchResult.DeviceRejected
                    response.code >= 500 -> BatchResult.ServerError(response.code)
                    else -> BatchResult.BadRequest(response.code)
                }
            }
        } catch (e: Exception) {
            BatchResult.NetworkError(classify(e), detailOf(e))
        }
    }

    private fun parseBatch(json: JSONObject): BatchResult.Success {
        val acceptedJson = json.optJSONArray("accepted") ?: JSONArray()
        val rejectedJson = json.optJSONArray("rejected") ?: JSONArray()
        val accepted = (0 until acceptedJson.length()).map { acceptedJson.getString(it) }.toSet()
        val rejected = (0 until rejectedJson.length()).map {
            val r = rejectedJson.getJSONObject(it)
            Rejection(r.getString("guid"), r.getString("error"), if (r.has("detail")) r.getString("detail") else null)
        }
        return BatchResult.Success(accepted, rejected)
    }

    companion object {
        const val MAX_BATCH = 100
        private val JSON = "application/json".toMediaType()

        fun normalizeGuid(guid: String): String = guid.replace("-", "").lowercase()

        fun jwtSub(token: String): String {
            val payload = token.split(".").getOrNull(1) ?: throw IllegalArgumentException("Invalid JWT")
            return JSONObject(String(Base64.getUrlDecoder().decode(payload), Charsets.UTF_8)).getString("sub")
        }

        private fun classify(e: Exception): ApiErrorKind = when (e) {
            is java.io.IOException -> ApiErrorKind.UNREACHABLE
            is IllegalArgumentException -> ApiErrorKind.INVALID_URL
            else -> ApiErrorKind.BAD_RESPONSE // JSONException and anything unexpected
        }

        private fun detailOf(e: Exception) = e.message ?: e.javaClass.simpleName

        private fun url(host: String, path: String) = host.trim().trimEnd('/') + path

        private fun isAtLeast(version: String, major: Int, minor: Int): Boolean {
            val parts = version.split(".")
            val maj = parts.getOrNull(0)?.toIntOrNull() ?: return false
            val min = parts.getOrNull(1)?.toIntOrNull() ?: 0
            return maj > major || (maj == major && min >= minor)
        }

        private fun defaultClient() = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
