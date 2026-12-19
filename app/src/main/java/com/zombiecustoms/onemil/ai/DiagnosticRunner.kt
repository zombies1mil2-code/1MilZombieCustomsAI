package com.zombiecustoms.onemil.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object DiagnosticRunner {
    private val http = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private fun deriveHealthUrl(bridgeUrl: String): String {
        val trimmed = bridgeUrl.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/exec") -> trimmed.removeSuffix("/exec") + "/health"
            trimmed.endsWith("/termux") -> trimmed.removeSuffix("/termux") + "/health"
            trimmed.endsWith("/health") -> trimmed
            else -> "$trimmed/health"
        }
    }

    private fun deriveExecUrl(bridgeUrl: String): String {
        val trimmed = bridgeUrl.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/health") -> trimmed.removeSuffix("/health") + "/exec"
            trimmed.endsWith("/exec") -> trimmed
            else -> "$trimmed/exec"
        }
    }

    suspend fun checkBridgeHealth(bridgeUrl: String, authToken: String = ""): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val url = deriveHealthUrl(bridgeUrl)
                val req = Request.Builder().url(url).get().apply {
                    if (authToken.isNotBlank()) header("Authorization", "Bearer ${authToken.trim()}")
                }.build()
                http.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        Result.failure(RuntimeException("Bridge health HTTP ${resp.code}: $body"))
                    } else {
                        Result.success("[health $url]\n$body")
                    }
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun runBridgeCheck(
        bridgeUrl: String,
        authToken: String,
        label: String,
        command: String,
        timeoutSec: Double = 15.0
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val url = deriveExecUrl(bridgeUrl)
            val payload = JSONObject()
                .put("command", command)
                .put("timeout_sec", timeoutSec)
            val req = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .apply {
                    if (authToken.isNotBlank()) header("Authorization", "Bearer ${authToken.trim()}")
                }
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(RuntimeException("$label HTTP ${resp.code}: $body"))
                }
                val j = JSONObject(body)
                val out = buildString {
                    append("[$label • exit=${j.optInt("exit_code", -1)} • ${j.optInt("duration_ms", 0)}ms]\n")
                    append(j.optString("stdout", ""))
                    val err = j.optString("stderr", "")
                    if (err.isNotBlank()) {
                        append("\n[stderr]\n$err")
                    }
                }
                Result.success(out)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun probeEndpointTls(baseUrl: String, apiVersion: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val cleanBase = baseUrl.trim().trimEnd('/')
                val cleanVer = apiVersion.trim().trim('/')
                val target = "$cleanBase/$cleanVer/models"
                val req = Request.Builder().url(target).get().build()
                http.newCall(req).execute().use { resp ->
                    val snippet = resp.body?.string().orEmpty().take(300)
                    val tlsCipher = resp.handshake?.cipherSuite?.toString() ?: "none"
                    val tlsVersion = resp.handshake?.tlsVersion?.javaName ?: "none"
                    Result.success(
                        "[tls-probe]\nurl=$target\nhttp=${resp.code}\ntls=$tlsVersion\ncipher=$tlsCipher\nbody=${snippet.ifBlank { "(empty)" }}"
                    )
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private val secretPattern = Regex(
        "(?i)(bearer\s+[A-Za-z0-9._\-]+|AIza[0-9A-Za-z\-_]{20,}|ghp_[0-9A-Za-z]{20,}|github_pat_[0-9A-Za-z_]{20,}|key=[A-Za-z0-9\-_]{16,})"
    )

    fun redactSecrets(input: String): String =
        secretPattern.replace(input, "[REDACTED]")

    suspend fun auditLocalSurface(
        bridgeUrl: String,
        authToken: String,
        manifestXml: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val findings = mutableListOf<String>()
        val hasCleartext = manifestXml.contains("usesCleartextTraffic=\"true\"", ignoreCase = true)
        val hasBackup = manifestXml.contains("android:allowBackup=\"true\"", ignoreCase = true)
        val hasExportedMain = manifestXml.contains("android:exported=\"true\"", ignoreCase = true)
        findings.add("manifest.cleartextTraffic=$hasCleartext")
        findings.add("manifest.allowBackup=$hasBackup")
        findings.add("manifest.exportedActivity=$hasExportedMain")

        val bridgeRes = checkBridgeHealth(bridgeUrl, authToken)
        bridgeRes.fold(
            onSuccess = { findings.add("bridge=reachable") },
            onFailure = { findings.add("bridge=unreachable (${redactSecrets(it.message ?: "error")})") }
        )
        Result.success("[surface-audit]\n" + findings.joinToString("\n"))
    }
}
