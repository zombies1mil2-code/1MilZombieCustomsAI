package com.zombiecustoms.onemil.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class BridgeHealth(
    val ok: Boolean,
    val rishPresent: Boolean,
    val rishPath: String,
    val activeJobs: Int,
    val rawJson: String
)

data class BridgeExecResult(
    val jobId: String,
    val backend: String,
    val exitCode: Int,
    val timedOut: Boolean,
    val durationMs: Int,
    val stdout: String,
    val stderr: String
)

class RishiBridgeClient(
    private val baseUrl: String = "http://127.0.0.1:8765"
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private fun cleanBase(): String = baseUrl.trim().trimEnd('/')

    suspend fun health(): Result<BridgeHealth> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("${cleanBase()}/health").get().build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(RuntimeException("Bridge HTTP ${resp.code}: $body"))
                }
                val j = JSONObject(body)
                Result.success(
                    BridgeHealth(
                        ok = j.optBoolean("ok", false),
                        rishPresent = j.optBoolean("rish_present", false),
                        rishPath = j.optString("rish_path", "~/rish"),
                        activeJobs = j.optInt("active_jobs", 0),
                        rawJson = body
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun sysDiag(): Result<String> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("${cleanBase()}/sysdiag").get().build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(RuntimeException("SysDiag HTTP ${resp.code}: $body"))
                }
                Result.success(JSONObject(body).toString(2))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun execSync(
        command: String,
        endpoint: String = "/exec",
        timeoutSec: Double = 30.0
    ): Result<BridgeExecResult> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject()
                .put("command", command)
                .put("timeout_sec", timeoutSec)
                .put("env", JSONObject().put("RISH_APPLICATION_ID", "com.termux"))
            val req = Request.Builder()
                .url("${cleanBase()}$endpoint")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(RuntimeException("Exec HTTP ${resp.code}: $body"))
                }
                val j = JSONObject(body)
                Result.success(
                    BridgeExecResult(
                        jobId = j.optString("job_id", ""),
                        backend = j.optString("backend", ""),
                        exitCode = j.optInt("exit_code", -1),
                        timedOut = j.optBoolean("timed_out", false),
                        durationMs = j.optInt("duration_ms", 0),
                        stdout = j.optString("stdout", ""),
                        stderr = j.optString("stderr", "")
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun execStream(
        command: String,
        endpoint: String = "/exec/stream",
        timeoutSec: Double = 60.0,
        onLine: suspend (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject()
                .put("command", command)
                .put("timeout_sec", timeoutSec)
                .put("env", JSONObject().put("RISH_APPLICATION_ID", "com.termux"))
            val req = Request.Builder()
                .url("${cleanBase()}$endpoint")
                .header("Accept", "text/event-stream")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val sb = StringBuilder()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty()
                    return@withContext Result.failure(RuntimeException("Stream HTTP ${resp.code}: $err"))
                }
                val body = resp.body ?: return@withContext Result.failure(RuntimeException("Empty stream body"))
                BufferedReader(InputStreamReader(body.byteStream(), StandardCharsets.UTF_8)).use { reader ->
                    val dataLines = mutableListOf<String>()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val line = reader.readLine() ?: break
                        if (line.startsWith("data:")) {
                            dataLines.add(line.removePrefix("data:").trim())
                        } else if (line.isEmpty() && dataLines.isNotEmpty()) {
                            val rawEvent = dataLines.joinToString("\n")
                            dataLines.clear()
                            val obj = JSONObject(rawEvent)
                            if (obj.has("line")) {
                                val chunk = obj.optString("line", "")
                                sb.append(chunk)
                                withContext(Dispatchers.Main) { onLine(chunk) }
                            }
                        }
                    }
                }
            }
            Result.success(sb.toString())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
