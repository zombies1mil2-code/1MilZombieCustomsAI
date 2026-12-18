package com.zombiecustoms.onemil.ai

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

sealed class AuthResult {
    data object Success : AuthResult()
    data class Failure(val reason: String) : AuthResult()
}

class AdminAuthManager(context: Context) {
    private val authPrefs: SharedPreferences =
        context.getSharedPreferences("zombi_admin_auth_v5", Context.MODE_PRIVATE)

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "zombi_admin_vault_aes256_v5"
        private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
        private const val PBKDF2_ITERATIONS = 120_000
        private const val PBKDF2_KEY_BITS = 256
        private const val SALT_BYTES = 16
        private const val GCM_TAG_BITS = 128

        private const val PREF_PROVISIONED = "provisioned"
        private const val PREF_USERNAME = "admin_username"
        private const val PREF_SALT_B64 = "pwd_salt_b64"
        private const val PREF_HASH_B64 = "pwd_hash_b64"
        private const val PREF_ITERATIONS = "pwd_iterations"
        private const val PREF_REQUIRE_ON_LAUNCH = "require_login_on_launch"
        private const val PREF_AUTO_LOCK_MINUTES = "auto_lock_minutes"
        private const val PREF_ENFORCE_COOLDOWN = "enforce_cooldown"
        private const val PREF_FAILED_COUNT = "failed_attempts"
        private const val PREF_LOCKOUT_UNTIL_ELAPSED = "lockout_until_elapsed"
    }

    fun isProvisioned(): Boolean = authPrefs.getBoolean(PREF_PROVISIONED, false)

    fun getAdminUsername(): String = authPrefs.getString(PREF_USERNAME, "admin") ?: "admin"

    fun isLoginRequiredOnLaunch(): Boolean = authPrefs.getBoolean(PREF_REQUIRE_ON_LAUNCH, true)

    fun setLoginRequiredOnLaunch(required: Boolean) {
        authPrefs.edit().putBoolean(PREF_REQUIRE_ON_LAUNCH, required).apply()
    }

    fun getAutoLockMinutes(): Int = authPrefs.getInt(PREF_AUTO_LOCK_MINUTES, 0)

    fun setAutoLockMinutes(minutes: Int) {
        authPrefs.edit().putInt(PREF_AUTO_LOCK_MINUTES, minutes.coerceAtLeast(0)).apply()
    }

    fun isCooldownEnforced(): Boolean = authPrefs.getBoolean(PREF_ENFORCE_COOLDOWN, false)

    fun setCooldownEnforced(enforced: Boolean) {
        authPrefs.edit()
            .putBoolean(PREF_ENFORCE_COOLDOWN, enforced)
            .putInt(PREF_FAILED_COUNT, 0)
            .putLong(PREF_LOCKOUT_UNTIL_ELAPSED, 0L)
            .apply()
    }

    fun provisionAdmin(
        username: String,
        password: String,
        requireLoginOnLaunch: Boolean
    ): AuthResult {
        val cleanUser = username.trim()
        if (cleanUser.isEmpty()) {
            return AuthResult.Failure("Admin username cannot be empty.")
        }
        if (password.length < 4) {
            return AuthResult.Failure("Admin password must be at least 4 characters.")
        }

        val salt = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(salt)
        val hash = derivePbkdf2(password, salt, PBKDF2_ITERATIONS)

        // Ensure hardware-backed AES-256-GCM key is initialized in AndroidKeyStore
        getOrCreateVaultSecretKey()

        authPrefs.edit()
            .putBoolean(PREF_PROVISIONED, true)
            .putString(PREF_USERNAME, cleanUser)
            .putString(PREF_SALT_B64, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(PREF_HASH_B64, Base64.encodeToString(hash, Base64.NO_WRAP))
            .putInt(PREF_ITERATIONS, PBKDF2_ITERATIONS)
            .putBoolean(PREF_REQUIRE_ON_LAUNCH, requireLoginOnLaunch)
            .putInt(PREF_FAILED_COUNT, 0)
            .putLong(PREF_LOCKOUT_UNTIL_ELAPSED, 0L)
            .apply()

        return AuthResult.Success
    }

    fun verifyLogin(username: String, password: String): AuthResult {
        if (!isProvisioned()) {
            return AuthResult.Failure("Admin account is not provisioned yet.")
        }

        if (isCooldownEnforced()) {
            val lockoutUntil = authPrefs.getLong(PREF_LOCKOUT_UNTIL_ELAPSED, 0L)
            val now = SystemClock.elapsedRealtime()
            if (lockoutUntil > now) {
                val remainingSec = ((lockoutUntil - now) / 1000L) + 1L
                return AuthResult.Failure("Cooldown active. Try again in ${remainingSec}s.")
            }
        }

        val storedUser = authPrefs.getString(PREF_USERNAME, "") ?: ""
        val saltB64 = authPrefs.getString(PREF_SALT_B64, "") ?: ""
        val hashB64 = authPrefs.getString(PREF_HASH_B64, "") ?: ""
        val iterations = authPrefs.getInt(PREF_ITERATIONS, PBKDF2_ITERATIONS)

        if (saltB64.isEmpty() || hashB64.isEmpty()) {
            return AuthResult.Failure("Stored credential hash is missing or corrupted.")
        }

        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        val expectedHash = Base64.decode(hashB64, Base64.NO_WRAP)
        val candidateHash = derivePbkdf2(password, salt, iterations)

        val userBytesExpected = storedUser.toByteArray(StandardCharsets.UTF_8)
        val userBytesCandidate = username.trim().toByteArray(StandardCharsets.UTF_8)

        val hashMatches = MessageDigest.isEqual(expectedHash, candidateHash)
        val userMatches = MessageDigest.isEqual(userBytesExpected, userBytesCandidate)

        return if (hashMatches && userMatches) {
            authPrefs.edit()
                .putInt(PREF_FAILED_COUNT, 0)
                .putLong(PREF_LOCKOUT_UNTIL_ELAPSED, 0L)
                .apply()
            AuthResult.Success
        } else {
            if (isCooldownEnforced()) {
                val failed = authPrefs.getInt(PREF_FAILED_COUNT, 0) + 1
                val editor = authPrefs.edit().putInt(PREF_FAILED_COUNT, failed)
                if (failed >= 5) {
                    editor.putLong(
                        PREF_LOCKOUT_UNTIL_ELAPSED,
                        SystemClock.elapsedRealtime() + 30_000L
                    )
                    editor.putInt(PREF_FAILED_COUNT, 0)
                }
                editor.apply()
            }
            AuthResult.Failure("Invalid Admin username or password.")
        }
    }

    fun rotateCredentials(
        currentPassword: String,
        newUsername: String,
        newPassword: String
    ): AuthResult {
        val currentCheck = verifyLogin(getAdminUsername(), currentPassword)
        if (currentCheck is AuthResult.Failure) {
            return AuthResult.Failure("Current password verification failed.")
        }
        return provisionAdmin(
            username = newUsername,
            password = newPassword,
            requireLoginOnLaunch = isLoginRequiredOnLaunch()
        )
    }

    fun encryptSecret(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        val secretKey = getOrCreateVaultSecretKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        return "$ivB64:$ctB64"
    }

    fun decryptSecret(encodedPayload: String): String {
        if (encodedPayload.isEmpty()) return ""
        val sepIndex = encodedPayload.indexOf(':')
        if (sepIndex <= 0) return ""
        return try {
            val iv = Base64.decode(encodedPayload.substring(0, sepIndex), Base64.NO_WRAP)
            val ciphertext = Base64.decode(encodedPayload.substring(sepIndex + 1), Base64.NO_WRAP)
            val secretKey = getOrCreateVaultSecretKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    fun wipeAllAuthAndKeystore(configPrefs: SharedPreferences) {
        authPrefs.edit().clear().apply()
        configPrefs.edit().clear().apply()
        try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER)
            ks.load(null)
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
        } catch (_: Exception) {
            // Keystore entry already absent
        }
    }

    private fun derivePbkdf2(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, PBKDF2_KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun getOrCreateVaultSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER)
        keyStore.load(null)
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) {
            return existing.secretKey
        }
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            KEYSTORE_PROVIDER
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }
}
