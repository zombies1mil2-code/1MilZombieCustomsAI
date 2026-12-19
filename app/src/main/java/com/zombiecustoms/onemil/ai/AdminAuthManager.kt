package com.zombiecustoms.onemil.ai

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

sealed class AuthResult {
    data object Success : AuthResult()
    data class Failure(val reason: String) : AuthResult()
}

class AdminAuthManager(private val appContext: Context) {
    private val authPrefs: SharedPreferences =
        appContext.getSharedPreferences("zombi_immutable_owner_v76", Context.MODE_PRIVATE)
    private val pqcVault = QuantumVaultManager(appContext)
    private val sealedLedgerFile = File(appContext.noBackupFilesDir, "owner_pqc_seal_v76.dat")

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val OWNER_SENTINEL_ALIAS = "zombi_owner_immutable_sentinel_v76"

        private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA512"
        private const val PBKDF2_ITERATIONS = 210_000
        private const val PBKDF2_KEY_BITS = 512
        private const val SALT_BYTES = 32

        private const val PREF_OWNER_SEAL_ENVELOPE = "owner_pqc_envelope"
        private const val PREF_OWNER_DISPLAY_HANDLE = "owner_handle_hint"
        private const val PREF_AUTO_LOCK_MINUTES = "auto_lock_minutes"
        private const val PREF_ENFORCE_COOLDOWN = "enforce_cooldown"
        private const val PREF_FAILED_COUNT = "failed_attempts"
        private const val PREF_LOCKOUT_UNTIL_ELAPSED = "lockout_until_elapsed"
    }

    private fun hasHardwareSentinel(): Boolean {
        return try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            ks.containsAlias(OWNER_SENTINEL_ALIAS)
        } catch (_: Exception) {
            false
        }
    }

    private fun createHardwareSentinelOnce() {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (!ks.containsAlias(OWNER_SENTINEL_ALIAS)) {
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                OWNER_SENTINEL_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            kg.init(spec)
            kg.generateKey()
        }
    }

    private fun loadRawEnvelope(): String {
        val fromPrefs = authPrefs.getString(PREF_OWNER_SEAL_ENVELOPE, "").orEmpty()
        if (fromPrefs.isNotBlank()) return fromPrefs
        if (sealedLedgerFile.exists()) {
            return try {
                val restored = sealedLedgerFile.readText(StandardCharsets.UTF_8).trim()
                if (restored.isNotBlank()) {
                    authPrefs.edit().putString(PREF_OWNER_SEAL_ENVELOPE, restored).apply()
                }
                restored
            } catch (_: Exception) {
                ""
            }
        }
        return ""
    }

    /**
     * Once the Owner signs up, either the encrypted ML-KEM/ML-DSA ledger OR the hardware Keystore
     * sentinel locks the app into permanent Owner-Only mode. Re-signup is permanently blocked.
     */
    fun isProvisioned(): Boolean {
        return loadRawEnvelope().isNotBlank() || hasHardwareSentinel()
    }

    fun getAdminUsername(): String =
        authPrefs.getString(PREF_OWNER_DISPLAY_HANDLE, "") ?: ""

    /**
     * Owner gate is mandatory on every cold launch once provisioned — nobody else can enter the app.
     */
    fun isLoginRequiredOnLaunch(): Boolean = true

    fun getAutoLockMinutes(): Int = authPrefs.getInt(PREF_AUTO_LOCK_MINUTES, 5)

    fun setAutoLockMinutes(minutes: Int) {
        authPrefs.edit().putInt(PREF_AUTO_LOCK_MINUTES, minutes.coerceAtLeast(0)).apply()
    }

    fun isCooldownEnforced(): Boolean = authPrefs.getBoolean(PREF_ENFORCE_COOLDOWN, true)

    fun setCooldownEnforced(enforced: Boolean) {
        authPrefs.edit()
            .putBoolean(PREF_ENFORCE_COOLDOWN, enforced)
            .putInt(PREF_FAILED_COUNT, 0)
            .putLong(PREF_LOCKOUT_UNTIL_ELAPSED, 0L)
            .apply()
    }

    fun pqcStatusLine(): String = pqcVault.vaultStatusSummary()

    /**
     * ONE-TIME IMMUTABLE OWNER SIGN-UP:
     * Seals the Owner's PBKDF2-HMAC-SHA512 verifier inside an ML-KEM-1024 encrypted envelope,
     * signs the canonical Owner binding with ML-DSA-87 + Hardware ECDSA-P256, writes a backup
     * seal into noBackupFilesDir, and burns the hardware Keystore sentinel alias.
     * Any future call to provisionOwner() is rejected permanently.
     */
    @Synchronized
    fun provisionOwner(
        username: String,
        password: String
    ): AuthResult {
        if (isProvisioned()) {
            return AuthResult.Failure("IMMUTABLE LOCK ACTIVE: Owner is already registered and cannot be reset or overwritten.")
        }

        val cleanUser = username.trim()
        if (cleanUser.length < 3) {
            return AuthResult.Failure("Owner username must be at least 3 characters.")
        }
        if (password.length < 8) {
            return AuthResult.Failure("Owner password must be at least 8 characters (irreversible — no recovery exists).")
        }

        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val hash = derivePbkdf2Sha512(password, salt, PBKDF2_ITERATIONS)

        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val hashB64 = Base64.encodeToString(hash, Base64.NO_WRAP)
        hash.fill(0)

        val canonicalStatement = "OWNER_BIND_V76|$cleanUser|$saltB64|$hashB64|$PBKDF2_ITERATIONS"
        val dualPqcSignature = pqcVault.signHybridOwnerRecord(
            canonicalStatement.toByteArray(StandardCharsets.UTF_8)
        )

        val recordJson = JSONObject()
            .put("owner", cleanUser)
            .put("salt", saltB64)
            .put("hash", hashB64)
            .put("iter", PBKDF2_ITERATIONS)
            .put("sealSig", dualPqcSignature)
            .toString()

        val encryptedEnvelope = pqcVault.encryptQuantumHybrid(
            plaintext = recordJson,
            associatedContext = "immutable-owner-root-v76"
        )

        pqcVault.markOwnerIdentitySealed()
        createHardwareSentinelOnce()

        try {
            sealedLedgerFile.writeText(encryptedEnvelope, StandardCharsets.UTF_8)
            sealedLedgerFile.setReadOnly()
        } catch (_: Exception) {
        }

        authPrefs.edit()
            .putString(PREF_OWNER_SEAL_ENVELOPE, encryptedEnvelope)
            .putString(PREF_OWNER_DISPLAY_HANDLE, cleanUser)
            .putBoolean(PREF_ENFORCE_COOLDOWN, true)
            .putInt(PREF_AUTO_LOCK_MINUTES, 5)
            .putInt(PREF_FAILED_COUNT, 0)
            .putLong(PREF_LOCKOUT_UNTIL_ELAPSED, 0L)
            .commit()

        return AuthResult.Success
    }

    fun verifyLogin(username: String, password: String): AuthResult {
        if (!isProvisioned()) {
            return AuthResult.Failure("Owner identity has not been registered yet.")
        }

        if (isCooldownEnforced()) {
            val lockoutUntil = authPrefs.getLong(PREF_LOCKOUT_UNTIL_ELAPSED, 0L)
            val now = SystemClock.elapsedRealtime()
            if (lockoutUntil > now) {
                val remainingSec = ((lockoutUntil - now) / 1000L) + 1L
                return AuthResult.Failure("Brute-force shield active. Retry in ${remainingSec}s.")
            }
        }

        val rawEnvelope = loadRawEnvelope()
        if (rawEnvelope.isBlank()) {
            return AuthResult.Failure("TAMPER LOCKOUT: Hardware Owner sentinel is burned, but sealed PQC ledger was modified or deleted. Reset is permanently disabled.")
        }

        val decryptedJson = pqcVault.decryptQuantumHybrid(
            envelopeJson = rawEnvelope,
            associatedContext = "immutable-owner-root-v76"
        )
        if (decryptedJson.isBlank()) {
            return AuthResult.Failure("PQC INTEGRITY FAILURE: ML-KEM-1024 / ML-DSA-87 owner envelope failed verification.")
        }

        return try {
            val obj = JSONObject(decryptedJson)
            val storedOwner = obj.getString("owner")
            val saltB64 = obj.getString("salt")
            val hashB64 = obj.getString("hash")
            val iterations = obj.optInt("iter", PBKDF2_ITERATIONS)
            val sealSig = obj.getString("sealSig")

            // Verify hybrid ML-DSA-87 + Hardware ECDSA-P256 signature over canonical Owner binding
            val canonicalStatement = "OWNER_BIND_V76|$storedOwner|$saltB64|$hashB64|$iterations"
            val sigValid = pqcVault.verifyHybridOwnerRecord(
                canonicalStatement.toByteArray(StandardCharsets.UTF_8),
                sealSig
            )
            if (!sigValid) {
                return AuthResult.Failure("ML-DSA-87 SIGNATURE REJECTED: Owner identity record failed post-quantum verification.")
            }

            val salt = Base64.decode(saltB64, Base64.NO_WRAP)
            val expectedHash = Base64.decode(hashB64, Base64.NO_WRAP)
            val candidateHash = derivePbkdf2Sha512(password, salt, iterations)

            val userMatches = MessageDigest.isEqual(
                storedOwner.toByteArray(StandardCharsets.UTF_8),
                username.trim().toByteArray(StandardCharsets.UTF_8)
            )
            val hashMatches = MessageDigest.isEqual(expectedHash, candidateHash)
            candidateHash.fill(0)

            if (userMatches && hashMatches) {
                authPrefs.edit()
                    .putInt(PREF_FAILED_COUNT, 0)
                    .putLong(PREF_LOCKOUT_UNTIL_ELAPSED, 0L)
                    .apply()
                AuthResult.Success
            } else {
                recordFailedAttempt()
                AuthResult.Failure("Access denied. Owner credentials invalid.")
            }
        } catch (_: Exception) {
            AuthResult.Failure("Corrupted owner seal.")
        }
    }

    private fun recordFailedAttempt() {
        if (!isCooldownEnforced()) return
        val failed = authPrefs.getInt(PREF_FAILED_COUNT, 0) + 1
        val editor = authPrefs.edit().putInt(PREF_FAILED_COUNT, failed)
        if (failed >= 5) {
            editor.putLong(PREF_LOCKOUT_UNTIL_ELAPSED, SystemClock.elapsedRealtime() + 30_000L)
            editor.putInt(PREF_FAILED_COUNT, 0)
        }
        editor.apply()
    }

    fun encryptSecret(plaintext: String): String =
        pqcVault.encryptQuantumHybrid(plaintext, "zombi-secret-v76")

    fun decryptSecret(encodedPayload: String): String =
        pqcVault.decryptQuantumHybrid(encodedPayload, "zombi-secret-v76")

    private fun derivePbkdf2Sha512(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, PBKDF2_KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
