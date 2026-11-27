package com.example.stepcounterdemo.sync

import android.content.SharedPreferences
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Log
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException

/** Server settings. API token and JWT are encrypted; host and humanId are plain. */
class CredentialStore(
    private val prefs: SharedPreferences,
    private val cipher: SecretCipher,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    var host: String
        get() = prefs.getString(K_HOST, "") ?: ""
        set(value) = prefs.edit().putString(K_HOST, value).apply()

    var humanId: String
        get() = prefs.getString(K_HUMAN_ID, "") ?: ""
        set(value) = prefs.edit().putString(K_HUMAN_ID, value).apply()

    /**
     * Server-generated API token pasted by the user. Surrounding whitespace is trimmed on write.
     * Writing a different non-empty token records [tokenChangedAt].
     */
    var apiToken: String
        get() = readSecret(K_API_TOKEN_ENC)
        set(value) {
            val trimmed = value.trim()
            if (trimmed.isNotEmpty() && trimmed != readSecret(K_API_TOKEN_ENC)) tokenChangedAt = clock()
            writeSecret(K_API_TOKEN_ENC, trimmed)
            if (trimmed.isNotEmpty()) prefs.edit().remove(K_NEEDS_REENTRY).apply()
        }

    /** When a different API token was last saved; windows that started earlier may belong to a previous user. */
    var tokenChangedAt: Long
        get() = prefs.getLong(K_TOKEN_CHANGED_AT, 0L)
        set(value) = prefs.edit().putLong(K_TOKEN_CHANGED_AT, value).apply()

    /** True after the API token was wiped (lost Keystore key or upgrade from password login); the user must paste it again. */
    val needsReentry: Boolean
        get() = prefs.getBoolean(K_NEEDS_REENTRY, false)

    /** Short-lived JWT obtained by exchanging the API token. */
    var jwt: String
        get() = readSecret(K_JWT_ENC)
        set(value) = writeSecret(K_JWT_ENC, value)

    var jwtExpiresAt: Long
        get() = prefs.getLong(K_JWT_EXPIRES, 0L)
        set(value) = prefs.edit().putLong(K_JWT_EXPIRES, value).apply()

    fun hasCredentials(): Boolean = host.isNotBlank() && apiToken.isNotEmpty()

    fun clearSecrets() {
        prefs.edit().remove(K_API_TOKEN_ENC).remove(K_JWT_ENC).remove(K_JWT_EXPIRES).apply()
    }

    /**
     * Removes username/password-era credentials. Runs on every start, so it only touches the
     * API token's JWT cache when a legacy credential was actually found.
     */
    fun migrate() {
        val hadLegacy = LEGACY_CREDENTIAL_KEYS.any { !prefs.getString(it, null).isNullOrEmpty() }
        val edit = prefs.edit().remove(LEGACY_PLAIN_JWT)
        LEGACY_CREDENTIAL_KEYS.forEach { edit.remove(it) }
        if (hadLegacy) {
            edit.remove(K_JWT_ENC).remove(K_JWT_EXPIRES).putBoolean(K_NEEDS_REENTRY, true)
        }
        edit.apply()
    }

    private fun readSecret(key: String): String {
        val stored = prefs.getString(key, null) ?: return ""
        return try {
            String(cipher.decrypt(Base64.getDecoder().decode(stored)), Charsets.UTF_8)
        } catch (e: Exception) {
            if (isPermanentFailure(e)) {
                Log.w(TAG, "Stored secret is permanently undecryptable; clearing credentials", e)
                clearSecrets()
                prefs.edit().putBoolean(K_NEEDS_REENTRY, true).apply()
            } else {
                Log.w(TAG, "Stored secret could not be decrypted (transient?); keeping it", e)
            }
            ""
        }
    }

    private fun writeSecret(key: String, value: String) {
        if (value.isEmpty()) {
            prefs.edit().remove(key).apply()
        } else {
            val encrypted = Base64.getEncoder().encodeToString(cipher.encrypt(value.toByteArray(Charsets.UTF_8)))
            prefs.edit().putString(key, encrypted).apply()
        }
    }

    companion object {
        private const val K_NEEDS_REENTRY = "credentials_need_reentry"

        /** Failures that will never succeed on retry (wrong/invalidated/missing key). */
        fun isPermanentFailure(e: Throwable?): Boolean {
            var t = e
            var depth = 0
            while (t != null && depth++ < 8) {
                if (t is AEADBadTagException || t is KeyPermanentlyInvalidatedException ||
                    t is UnrecoverableKeyException || t is KeyMissingException
                ) return true
                t = t.cause
            }
            return false
        }

        private const val TAG = "CredentialStore"
        private const val K_HOST = "server_host"
        private const val K_HUMAN_ID = "human_id"
        private const val K_API_TOKEN_ENC = "api_token_enc"
        private const val K_JWT_ENC = "jwt_token_enc"
        private const val K_JWT_EXPIRES = "jwt_expires_at"
        private const val K_TOKEN_CHANGED_AT = "api_token_changed_at"

        /** Username/password-era keys; a non-empty value means the install used password login. */
        private val LEGACY_CREDENTIAL_KEYS = listOf("server_username", "server_password_enc", "server_password")
        private const val LEGACY_PLAIN_JWT = "jwt_token"
    }
}
