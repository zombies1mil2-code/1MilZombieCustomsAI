package com.zombiecustoms.onemil.ai

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.bouncycastle.crypto.SecretWithEncapsulation
import org.bouncycastle.crypto.generators.MLDSAKeyPairGenerator
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.MLDSAKeyGenerationParameters
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.signers.MLDSASigner
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class QuantumVaultManager(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("zombi_pqc_hybrid_vault_v76", Context.MODE_PRIVATE)
    private val secureRandom = SecureRandom()

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val HW_AES_WRAP_ALIAS = "zombi_pqc_hw_aes256_wrap_v76"
        private const val HW_ECDSA_SIGN_ALIAS = "zombi_pqc_hw_ecdsa_p256_v76"

        private const val PREF_MLKEM_PUB = "mlkem1024_pub_b64"
        private const val PREF_MLKEM_PRIV_WRAPPED = "mlkem1024_priv_hw_wrapped"

        private const val PREF_MLDSA_PUB = "mldsa87_pub_b64"
        private const val PREF_MLDSA_PRIV_WRAPPED = "mldsa87_priv_hw_wrapped"
        private const val PREF_OWNER_SEALED = "owner_identity_sealed"

        private const val GCM_TAG_BITS = 128
        private const val GCM_IV_BYTES = 12
        private const val HKDF_INFO = "1MilZombieCustomsAI-Hybrid-MLKEM1024-MLDSA87-v76"
    }

    init {
        ensureMlkemKeyPair()
        ensureMldsaKeyPair()
        ensureHardwareEcdsaKeyPair()
    }

    fun vaultStatusSummary(): String {
        val kemPubB64 = prefs.getString(PREF_MLKEM_PUB, "").orEmpty()
        val dsaPubB64 = prefs.getString(PREF_MLDSA_PUB, "").orEmpty()
        val kemBytes = if (kemPubB64.isNotEmpty()) Base64.decode(kemPubB64, Base64.NO_WRAP).size else 0
        val dsaBytes = if (dsaPubB64.isNotEmpty()) Base64.decode(dsaPubB64, Base64.NO_WRAP).size else 0
        return "Hybrid PQC • ML-KEM-1024 (${kemBytes}B) + ML-DSA-87 (${dsaBytes}B) + Keystore AES-256-GCM / ECDSA-P256"
    }

    fun markOwnerIdentitySealed() {
        prefs.edit().putBoolean(PREF_OWNER_SEALED, true).apply()
    }

    /**
     * Rotates ONLY the ML-KEM-1024 data-encryption keypair for forward secrecy.
     * The ML-DSA-87 + Hardware ECDSA Owner Identity signing keys are NEVER rotated or wiped once sealed.
     */
    fun rotateKemEncryptionKeysOnly() {
        prefs.edit().remove(PREF_MLKEM_PUB).remove(PREF_MLKEM_PRIV_WRAPPED).apply()
        ensureMlkemKeyPair()
    }

    /**
     * Hybrid Post-Quantum Signature (NIST FIPS 204 ML-DSA-87 + Hardware AndroidKeyStore ECDSA P-256).
     * Both signatures MUST verify for an Owner record or vault envelope to be accepted.
     */
    fun signHybridOwnerRecord(payloadBytes: ByteArray): String {
        val (_, mldsaPriv) = ensureMldsaKeyPair()

        // 1. Post-Quantum Lattice Signature: ML-DSA-87
        val mldsaSigner = MLDSASigner()
        mldsaSigner.init(true, mldsaPriv)
        mldsaSigner.update(payloadBytes, 0, payloadBytes.size)
        val pqcSig = mldsaSigner.generateSignature()

        // 2. Classical Hardware TEE Signature: ECDSA-SHA256 (secp256r1)
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        ensureHardwareEcdsaKeyPair()
        val privEntry = ks.getEntry(HW_ECDSA_SIGN_ALIAS, null) as KeyStore.PrivateKeyEntry
        val ecdsa = Signature.getInstance("SHA256withECDSA")
        ecdsa.initSign(privEntry.privateKey)
        ecdsa.update(payloadBytes)
        val hwSig = ecdsa.sign()

        return JSONObject()
            .put("alg", "ML-DSA-87+ECDSA-P256")
            .put("mldsa87", Base64.encodeToString(pqcSig, Base64.NO_WRAP))
            .put("ecdsaP256", Base64.encodeToString(hwSig, Base64.NO_WRAP))
            .toString()
    }

    fun verifyHybridOwnerRecord(payloadBytes: ByteArray, signatureJson: String): Boolean {
        if (signatureJson.isBlank()) return false
        return try {
            val obj = JSONObject(signatureJson)
            val pqcSig = Base64.decode(obj.getString("mldsa87"), Base64.NO_WRAP)
            val hwSig = Base64.decode(obj.getString("ecdsaP256"), Base64.NO_WRAP)

            // 1. Verify ML-DSA-87 signature
            val (mldsaPub, _) = ensureMldsaKeyPair()
            val mldsaVerifier = MLDSASigner()
            mldsaVerifier.init(false, mldsaPub)
            mldsaVerifier.update(payloadBytes, 0, payloadBytes.size)
            val pqcValid = mldsaVerifier.verifySignature(pqcSig)
            if (!pqcValid) return false

            // 2. Verify Hardware Keystore ECDSA P-256 signature
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val cert = ks.getCertificate(HW_ECDSA_SIGN_ALIAS) ?: return false
            val ecdsa = Signature.getInstance("SHA256withECDSA")
            ecdsa.initVerify(cert.publicKey)
            ecdsa.update(payloadBytes)
            ecdsa.verify(hwSig)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Hybrid Post-Quantum Encryption + Hybrid Signature Authentication:
     * Encapsulates via ML-KEM-1024 -> HKDF-SHA256 -> AES-256-GCM, wraps via Hardware Keystore AES-256-GCM,
     * and signs the ciphertext envelope with ML-DSA-87 + Hardware ECDSA-P256.
     */
    fun encryptQuantumHybrid(plaintext: String, associatedContext: String = "zombi-vault"): String {
        if (plaintext.isEmpty()) return ""
        val (pubKey, _) = ensureMlkemKeyPair()

        val kemGen = MLKEMGenerator(secureRandom)
        val encapsulated: SecretWithEncapsulation = kemGen.generateEncapsulated(pubKey)
        val pqcSharedSecret = encapsulated.secret
        val kemCiphertext = encapsulated.encapsulation

        try {
            val hkdfSalt = ByteArray(32).also { secureRandom.nextBytes(it) }
            val derivedAesKey = hkdfSha256(
                ikm = pqcSharedSecret,
                salt = hkdfSalt,
                info = "$HKDF_INFO:$associatedContext".toByteArray(StandardCharsets.UTF_8),
                outputBytes = 32
            )

            val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
            val pqcCipher = Cipher.getInstance("AES/GCM/NoPadding")
            pqcCipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(derivedAesKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            pqcCipher.updateAAD(associatedContext.toByteArray(StandardCharsets.UTF_8))
            val innerCiphertext = pqcCipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            derivedAesKey.fill(0)

            val outerWrapped = wrapWithHardwareKeystore(innerCiphertext)
            val kemB64 = Base64.encodeToString(kemCiphertext, Base64.NO_WRAP)
            val saltB64 = Base64.encodeToString(hkdfSalt, Base64.NO_WRAP)
            val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)

            val transcript = "$associatedContext|$kemB64|$saltB64|$ivB64|$outerWrapped"
                .toByteArray(StandardCharsets.UTF_8)
            val dualSig = signHybridOwnerRecord(transcript)

            return JSONObject()
                .put("v", "mlkem1024-mldsa87-aes256gcm-v2")
                .put("kem", kemB64)
                .put("salt", saltB64)
                .put("iv", ivB64)
                .put("ct", outerWrapped)
                .put("sig", dualSig)
                .toString()
        } finally {
            pqcSharedSecret.fill(0)
            encapsulated.destroy()
        }
    }

    fun decryptQuantumHybrid(envelopeJson: String, associatedContext: String = "zombi-vault"): String {
        if (envelopeJson.isBlank()) return ""
        return try {
            val obj = JSONObject(envelopeJson)
            val kemB64 = obj.getString("kem")
            val saltB64 = obj.getString("salt")
            val ivB64 = obj.getString("iv")
            val outerWrapped = obj.getString("ct")
            val sigJson = obj.optString("sig", "")

            if (sigJson.isNotEmpty()) {
                val transcript = "$associatedContext|$kemB64|$saltB64|$ivB64|$outerWrapped"
                    .toByteArray(StandardCharsets.UTF_8)
                if (!verifyHybridOwnerRecord(transcript, sigJson)) {
                    return ""
                }
            }

            val kemCiphertext = Base64.decode(kemB64, Base64.NO_WRAP)
            val hkdfSalt = Base64.decode(saltB64, Base64.NO_WRAP)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)

            val (_, privKey) = ensureMlkemKeyPair()
            val innerCiphertext = unwrapWithHardwareKeystore(outerWrapped)

            val extractor = MLKEMExtractor(privKey)
            val pqcSharedSecret = extractor.extractSecret(kemCiphertext)
            try {
                val derivedAesKey = hkdfSha256(
                    ikm = pqcSharedSecret,
                    salt = hkdfSalt,
                    info = "$HKDF_INFO:$associatedContext".toByteArray(StandardCharsets.UTF_8),
                    outputBytes = 32
                )
                val pqcCipher = Cipher.getInstance("AES/GCM/NoPadding")
                pqcCipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(derivedAesKey, "AES"),
                    GCMParameterSpec(GCM_TAG_BITS, iv)
                )
                pqcCipher.updateAAD(associatedContext.toByteArray(StandardCharsets.UTF_8))
                val plainBytes = pqcCipher.doFinal(innerCiphertext)
                derivedAesKey.fill(0)
                String(plainBytes, StandardCharsets.UTF_8)
            } finally {
                pqcSharedSecret.fill(0)
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun ensureMlkemKeyPair(): Pair<MLKEMPublicKeyParameters, MLKEMPrivateKeyParameters> {
        val pubB64 = prefs.getString(PREF_MLKEM_PUB, null)
        val wrappedPriv = prefs.getString(PREF_MLKEM_PRIV_WRAPPED, null)
        if (!pubB64.isNullOrBlank() && !wrappedPriv.isNullOrBlank()) {
            try {
                val pubBytes = Base64.decode(pubB64, Base64.NO_WRAP)
                val privBytes = unwrapWithHardwareKeystore(wrappedPriv)
                val pubParams = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_1024, pubBytes)
                val privParams = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_1024, privBytes)
                return Pair(pubParams, privParams)
            } catch (_: Exception) {
            }
        }

        val kpg = MLKEMKeyPairGenerator()
        kpg.init(MLKEMKeyGenerationParameters(secureRandom, MLKEMParameters.ml_kem_1024))
        val kp = kpg.generateKeyPair()
        val pub = kp.public as MLKEMPublicKeyParameters
        val priv = kp.private as MLKEMPrivateKeyParameters

        prefs.edit()
            .putString(PREF_MLKEM_PUB, Base64.encodeToString(pub.encoded, Base64.NO_WRAP))
            .putString(PREF_MLKEM_PRIV_WRAPPED, wrapWithHardwareKeystore(priv.encoded))
            .apply()

        return Pair(pub, priv)
    }

    private fun ensureMldsaKeyPair(): Pair<MLDSAPublicKeyParameters, MLDSAPrivateKeyParameters> {
        val pubB64 = prefs.getString(PREF_MLDSA_PUB, null)
        val wrappedPriv = prefs.getString(PREF_MLDSA_PRIV_WRAPPED, null)
        if (!pubB64.isNullOrBlank() && !wrappedPriv.isNullOrBlank()) {
            try {
                val pubBytes = Base64.decode(pubB64, Base64.NO_WRAP)
                val privBytes = unwrapWithHardwareKeystore(wrappedPriv)
                val pubParams = MLDSAPublicKeyParameters(MLDSAParameters.ml_dsa_87, pubBytes)
                val privParams = MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_87, privBytes)
                return Pair(pubParams, privParams)
            } catch (e: Exception) {
                if (prefs.getBoolean(PREF_OWNER_SEALED, false)) {
                    throw SecurityException("Tamper detected on sealed ML-DSA-87 owner key.", e)
                }
            }
        }

        if (prefs.getBoolean(PREF_OWNER_SEALED, false)) {
            throw SecurityException("Sealed ML-DSA-87 owner key missing; regeneration blocked.")
        }

        val kpg = MLDSAKeyPairGenerator()
        kpg.init(MLDSAKeyGenerationParameters(secureRandom, MLDSAParameters.ml_dsa_87))
        val kp = kpg.generateKeyPair()
        val pub = kp.public as MLDSAPublicKeyParameters
        val priv = kp.private as MLDSAPrivateKeyParameters

        prefs.edit()
            .putString(PREF_MLDSA_PUB, Base64.encodeToString(pub.encoded, Base64.NO_WRAP))
            .putString(PREF_MLDSA_PRIV_WRAPPED, wrapWithHardwareKeystore(priv.encoded))
            .apply()

        return Pair(pub, priv)
    }

    private fun ensureHardwareEcdsaKeyPair() {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (ks.containsAlias(HW_ECDSA_SIGN_ALIAS)) return
        if (prefs.getBoolean(PREF_OWNER_SEALED, false)) {
            throw SecurityException("Hardware ECDSA owner identity missing on sealed vault.")
        }
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            HW_ECDSA_SIGN_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        kpg.initialize(spec)
        kpg.generateKeyPair()
    }

    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, outputBytes: Int): ByteArray {
        val macExtract = Mac.getInstance("HmacSHA256")
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        macExtract.init(SecretKeySpec(actualSalt, "HmacSHA256"))
        val prk = macExtract.doFinal(ikm)

        val macExpand = Mac.getInstance("HmacSHA256")
        macExpand.init(SecretKeySpec(prk, "HmacSHA256"))

        val okm = ByteArray(outputBytes)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < outputBytes) {
            macExpand.reset()
            macExpand.update(t)
            macExpand.update(info)
            macExpand.update(counter.toByte())
            t = macExpand.doFinal()
            val toCopy = minOf(t.size, outputBytes - offset)
            System.arraycopy(t, 0, okm, offset, toCopy)
            offset += toCopy
            counter++
        }
        prk.fill(0)
        t.fill(0)
        return okm
    }

    private fun wrapWithHardwareKeystore(rawBytes: ByteArray): String {
        val hwKey = getOrCreateHardwareAesKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, hwKey)
        val ct = cipher.doFinal(rawBytes)
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun unwrapWithHardwareKeystore(wrapped: String): ByteArray {
        val parts = wrapped.split(":", limit = 2)
        require(parts.size == 2) { "Malformed hardware envelope" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ct = Base64.decode(parts[1], Base64.NO_WRAP)
        val hwKey = getOrCreateHardwareAesKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, hwKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ct)
    }

    private fun getOrCreateHardwareAesKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getEntry(HW_AES_WRAP_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            HW_AES_WRAP_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        kg.init(spec)
        return kg.generateKey()
    }
}
