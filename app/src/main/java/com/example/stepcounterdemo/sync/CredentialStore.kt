package com.example.stepcounterdemo.sync

import android.content.SharedPreferences
import android.util.Log
import java.util.Base64

/** Server settings. Password and JWT are encrypted; host, username and humanId are plain. */
class CredentialStore(
    private val prefs: SharedPreferences,
    private val cipher: SecretCipher,
) {
    var host: String
        get() = prefs.getString(K_HOST, "") ?: ""
        set(value) = prefs.edit().putString(K_HOST, value).apply()

    var username: String
        get() = prefs.getString(K_USERNAME, "") ?: ""
        set(value) = prefs.edit().putString(K_USERNAME, value).apply()

    var humanId: String
        get() = prefs.getString(K_HUMAN_ID, "") ?: ""
        set(value) = prefs.edit().putString(K_HUMAN_ID, value).apply()

    var tokenExpiresAt: Long
        get() = prefs.getLong(K_TOKEN_EXPIRES, 0L)
        set(value) = prefs.edit().putLong(K_TOKEN_EXPIRES, value).apply()

    var password: String
        get() = readSecret(K_PASSWORD_ENC)
        set(value) = writeSecret(K_PASSWORD_ENC, value)

    var token: String
        get() = readSecret(K_TOKEN_ENC)
        set(value) = writeSecret(K_TOKEN_ENC, value)

    fun hasCredentials(): Boolean = host.isNotBlank() && username.isNotBlank() && password.isNotEmpty()

    fun clearSecrets() {
        prefs.edit().remove(K_PASSWORD_ENC).remove(K_TOKEN_ENC).remove(K_TOKEN_EXPIRES).apply()
    }

    /** Moves v1 plaintext password/JWT into encrypted storage and deletes the plaintext copies. */
    fun migratePlaintext() {
        prefs.getString(LEGACY_PASSWORD, null)?.let { password = it }
        prefs.getString(LEGACY_TOKEN, null)?.let { token = it }
        prefs.edit().remove(LEGACY_PASSWORD).remove(LEGACY_TOKEN).apply()
    }

    private fun readSecret(key: String): String {
        val stored = prefs.getString(key, null) ?: return ""
        return try {
            String(cipher.decrypt(Base64.getDecoder().decode(stored)), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "Stored secret cannot be decrypted; clearing credentials", e)
            clearSecrets()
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
        private const val TAG = "CredentialStore"
        private const val K_HOST = "server_host"
        private const val K_USERNAME = "server_username"
        private const val K_HUMAN_ID = "human_id"
        private const val K_TOKEN_EXPIRES = "jwt_expires_at"
        private const val K_PASSWORD_ENC = "server_password_enc"
        private const val K_TOKEN_ENC = "jwt_token_enc"
        private const val LEGACY_PASSWORD = "server_password"
        private const val LEGACY_TOKEN = "jwt_token"
    }
}
