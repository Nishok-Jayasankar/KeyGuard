package com.keywordguard.app

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Stores the settings PIN as a salted PBKDF2 hash, never as the PIN itself. Pure Kotlin, unit-tested. */
object PinHasher {

    private const val ITERATIONS = 60_000
    private const val KEY_BITS = 256

    val PIN_RULE = Regex("^[0-9]{4,8}$")

    fun isValidPin(pin: String) = PIN_RULE.matches(pin)

    fun newSalt(): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return Base64.getEncoder().encodeToString(salt)
    }

    fun hash(pin: String, salt: String): String {
        val spec = PBEKeySpec(pin.toCharArray(), Base64.getDecoder().decode(salt), ITERATIONS, KEY_BITS)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return Base64.getEncoder().encodeToString(bytes)
        } finally {
            spec.clearPassword()
        }
    }

    fun verify(pin: String, salt: String, expectedHash: String): Boolean {
        if (salt.isEmpty() || expectedHash.isEmpty()) return false
        val actual = Base64.getDecoder().decode(hash(pin, salt))
        val expected = Base64.getDecoder().decode(expectedHash)
        return MessageDigest.isEqual(actual, expected)
    }

    /** Wait time after [failures] wrong tries: none for the first 2, then 30 s, doubling every 3 tries, max 10 min. */
    fun lockoutMillis(failures: Int): Long {
        if (failures < 3) return 0
        val steps = (failures / 3) - 1
        return (30_000L shl steps.coerceAtMost(5)).coerceAtMost(10 * 60_000L)
    }
}
