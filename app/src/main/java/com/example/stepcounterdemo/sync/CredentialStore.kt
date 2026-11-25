package com.example.stepcounterdemo.sync

import android.content.SharedPreferences
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Log
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException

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
        set(value) {
            writeSecret(K_PASSWORD_ENC, value)
            if (value.isNotEmpty()) prefs.edit().remove(K_NEEDS_REENTRY).apply()
        }

    /** True after a permanent decryption failure wiped the secrets; the user must re-enter the password. */
    val needsReentry: Boolean
        get() = prefs.getBoolean(K_NEEDS_REENTRY, false)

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
        private const val K_USERNAME = "server_username"
        private const val K_HUMAN_ID = "human_id"
        private const val K_TOKEN_EXPIRES = "jwt_expires_at"
        private const val K_PASSWORD_ENC = "server_password_enc"
        private const val K_TOKEN_ENC = "jwt_token_enc"
        private const val LEGACY_PASSWORD = "server_password"
        private const val LEGACY_TOKEN = "jwt_token"
    }
}
