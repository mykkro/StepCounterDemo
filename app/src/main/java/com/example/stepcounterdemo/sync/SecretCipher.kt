package com.example.stepcounterdemo.sync

/** Symmetric encryption. Output of [encrypt] is a 12-byte IV followed by the ciphertext. */
interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(data: ByteArray): ByteArray
}
