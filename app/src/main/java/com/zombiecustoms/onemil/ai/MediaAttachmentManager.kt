package com.zombiecustoms.onemil.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

enum class AttachmentTransport {
    INLINE_BASE64,
    GEMINI_FILE_URI
}

data class MediaAttachment(
    val id: Long,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val transport: AttachmentTransport,
    val base64Data: String = "",
    val fileUri: String = "",
    val plainTextPreview: String = ""
)

object MediaAttachmentManager {
    // Files above 15 MB or audio/video files default to Gemini Resumable Files API (/upload/v1beta/files)
    private const val INLINE_MAX_BYTES = 15L * 1024L * 1024L
    private const val CHUNK_BYTES = 8 * 1024 * 1024 // 8 MB resumable chunks

    private val uploadHttpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(300, TimeUnit.SECONDS)
        .build()

    fun createTempCameraFile(context: Context): File {
        val dir = File(context.cacheDir, "camera_captures")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "zombi_cam_${System.currentTimeMillis()}.jpg")
    }

    fun queryDisplayNameAndSize(context: Context, uri: Uri): Pair<String, Long> {
        var name = "attachment_${System.currentTimeMillis()}"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst()) {
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                    name = cursor.getString(nameIdx)
                }
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    size = cursor.getLong(sizeIdx)
                }
            }
        }
        return Pair(name, size)
    }

    fun resolveMimeType(context: Context, uri: Uri, displayName: String): String {
        val crMime = context.contentResolver.getType(uri)
        if (!crMime.isNullOrBlank() && crMime != "application/octet-stream") {
            return crMime
        }
        val lower = displayName.lowercase()
        return when {
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".csv") -> "text/csv"
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".md") -> "text/markdown"
            lower.endsWith(".py") -> "text/x-python"
            lower.endsWith(".kt") || lower.endsWith(".kts") || lower.endsWith(".txt") -> "text/plain"
            lower.endsWith(".mp3") -> "audio/mp3"
            lower.endsWith(".wav") -> "audio/wav"
            lower.endsWith(".m4a") -> "audio/mp4"
            lower.endsWith(".ogg") -> "audio/ogg"
            lower.endsWith(".mp4") -> "video/mp4"
            lower.endsWith(".mov") -> "video/quicktime"
            lower.endsWith(".webm") -> "video/webm"
            else -> "text/plain"
        }
    }

    suspend fun ingestUri(
        context: Context,
        uri: Uri,
        config: AppConfig,
        forceFilesApi: Boolean = false,
        onProgress: (String) -> Unit = {}
    ): Result<MediaAttachment> = withContext(Dispatchers.IO) {
        try {
            val (displayName, reportedSize) = queryDisplayNameAndSize(context, uri)
            val mimeType = resolveMimeType(context, uri, displayName)
            val isAudioOrVideo = mimeType.startsWith("audio/") || mimeType.startsWith("video/")
            val useFilesApi = config.protocol == ApiProtocol.GEMINI_REST &&
                (forceFilesApi || isAudioOrVideo || reportedSize > INLINE_MAX_BYTES)

            if (useFilesApi) {
                return@withContext uploadViaGeminiFilesApi(
                    context = context,
                    uri = uri,
                    displayName = displayName,
                    mimeType = mimeType,
                    reportedSize = reportedSize,
                    config = config,
                    onProgress = onProgress
                )
            }

            onProgress("Encoding $displayName...")
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return@withContext Result.failure(IllegalArgumentException("Unable to read selected file."))

            if (bytes.size > INLINE_MAX_BYTES && config.protocol == ApiProtocol.GEMINI_REST) {
                return@withContext uploadViaGeminiFilesApi(
                    context = context,
                    uri = uri,
                    displayName = displayName,
                    mimeType = mimeType,
                    reportedSize = bytes.size.toLong(),
                    config = config,
                    onProgress = onProgress
                )
            }

            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val textPreview = if (mimeType.startsWith("text/") || mimeType == "application/json") {
                String(bytes, StandardCharsets.UTF_8).take(100_000)
            } else ""

            Result.success(
                MediaAttachment(
                    id = System.nanoTime(),
                    displayName = displayName,
                    mimeType = mimeType,
                    sizeBytes = bytes.size.toLong(),
                    transport = AttachmentTransport.INLINE_BASE64,
                    base64Data = b64,
                    plainTextPreview = textPreview
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun uploadViaGeminiFilesApi(
        context: Context,
        uri: Uri,
        displayName: String,
        mimeType: String,
        reportedSize: Long,
        config: AppConfig,
        onProgress: (String) -> Unit
    ): Result<MediaAttachment> {
        val cleanKey = config.apiKey.trim()
        if (config.authMode != AuthMode.NONE && cleanKey.isEmpty()) {
            return Result.failure(
                IllegalArgumentException("Enter your Gemini API key in Admin -> Endpoint & Auth before uploading via Files API.")
            )
        }

        val cleanBase = config.baseUrl.trim().trimEnd('/')
        val ver = config.apiVersion.trim().trim('/')
        val totalBytes = if (reportedSize > 0) {
            reportedSize
        } else {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }

        val resolvedSizeBytes: Long
        var inMemoryFallback: ByteArray? = null
        if (totalBytes > 0) {
            resolvedSizeBytes = totalBytes
        } else {
            val loaded = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return Result.failure(IllegalArgumentException("Could not open stream for $displayName."))
            inMemoryFallback = loaded
            resolvedSizeBytes = loaded.size.toLong()
        }

        onProgress("Starting Files API upload for $displayName...")
        var startUrl = "$cleanBase/upload/$ver/files"
        if (config.authMode == AuthMode.QUERY_KEY) {
            startUrl += "?key=$cleanKey"
        }

        val metaJson = JSONObject().put("file", JSONObject().put("displayName", displayName))
        val startReqBuilder = Request.Builder()
            .url(startUrl)
            .header("X-Goog-Upload-Protocol", "resumable")
            .header("X-Goog-Upload-Command", "start")
            .header("X-Goog-Upload-Header-Content-Length", resolvedSizeBytes.toString())
            .header("X-Goog-Upload-Header-Content-Type", mimeType)
            .post(metaJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

        if (config.authMode == AuthMode.X_GOOG_HEADER) {
            startReqBuilder.header("x-goog-api-key", cleanKey)
        } else if (config.authMode == AuthMode.BEARER_HEADER) {
            startReqBuilder.header("Authorization", "Bearer $cleanKey")
        }

        val uploadSessionUrl = uploadHttpClient.newCall(startReqBuilder.build()).execute().use { resp ->
            val errBody = if (!resp.isSuccessful) resp.body?.string().orEmpty() else ""
            if (!resp.isSuccessful) {
                return Result.failure(RuntimeException("Files API init failed (HTTP ${resp.code}): $errBody"))
            }
            resp.header("X-Goog-Upload-URL")
                ?: return Result.failure(RuntimeException("Files API response missing X-Goog-Upload-URL header."))
        }

        // Stream file bytes in 8 MB resumable chunks
        var offset = 0L
        var finalFileObj: JSONObject? = null
        val rawMediaType = mimeType.toMediaType()

        val stream = if (inMemoryFallback != null) {
            inMemoryFallback.inputStream()
        } else {
            context.contentResolver.openInputStream(uri)
                ?: return Result.failure(IllegalArgumentException("Could not open input stream for upload."))
        }

        stream.use { input ->
            val buffer = ByteArray(CHUNK_BYTES)
            while (offset < resolvedSizeBytes) {
                var chunkFilled = 0
                while (chunkFilled < CHUNK_BYTES && (offset + chunkFilled) < resolvedSizeBytes) {
                    val readCount = input.read(buffer, chunkFilled, CHUNK_BYTES - chunkFilled)
                    if (readCount <= 0) break
                    chunkFilled += readCount
                }
                if (chunkFilled == 0) break

                val isLast = (offset + chunkFilled) >= resolvedSizeBytes
                val command = if (isLast) "upload, finalize" else "upload"
                val pct = (((offset + chunkFilled) * 100L) / resolvedSizeBytes.coerceAtLeast(1L)).coerceIn(0L, 100L)
                onProgress("Uploading $displayName ($pct%)...")

                val chunkBody = buffer.toRequestBody(rawMediaType, 0, chunkFilled)
                val chunkReq = Request.Builder()
                    .url(uploadSessionUrl)
                    .header("X-Goog-Upload-Offset", offset.toString())
                    .header("X-Goog-Upload-Command", command)
                    .post(chunkBody)
                    .build()

                uploadHttpClient.newCall(chunkReq).execute().use { chunkResp ->
                    val respText = chunkResp.body?.string().orEmpty()
                    if (!chunkResp.isSuccessful) {
                        return Result.failure(
                            RuntimeException("Files API chunk upload failed (HTTP ${chunkResp.code}): $respText")
                        )
                    }
                    if (isLast && respText.isNotBlank()) {
                        val root = JSONObject(respText)
                        finalFileObj = root.optJSONObject("file") ?: root
                    }
                }
                offset += chunkFilled
            }
        }

        val uploadedMeta = finalFileObj
            ?: return Result.failure(RuntimeException("Files API finalize returned empty metadata."))

        val fileResourceName = uploadedMeta.optString("name", "")
        var fileUri = uploadedMeta.optString("uri", "")
        var state = uploadedMeta.optString("state", "ACTIVE")

        // Poll video/audio processing state until ACTIVE (up to ~90s)
        var polls = 0
        while (state.equals("PROCESSING", ignoreCase = true) && fileResourceName.isNotBlank() && polls < 45) {
            polls++
            onProgress("Gemini processing $displayName ($polls)...")
            delay(2000L)
            var pollUrl = "$cleanBase/$ver/$fileResourceName"
            if (config.authMode == AuthMode.QUERY_KEY) {
                pollUrl += "?key=$cleanKey"
            }
            val pollReq = Request.Builder().url(pollUrl).get()
            if (config.authMode == AuthMode.X_GOOG_HEADER) {
                pollReq.header("x-goog-api-key", cleanKey)
            } else if (config.authMode == AuthMode.BEARER_HEADER) {
                pollReq.header("Authorization", "Bearer $cleanKey")
            }
            uploadHttpClient.newCall(pollReq.build()).execute().use { pollResp ->
                if (pollResp.isSuccessful) {
                    val bodyStr = pollResp.body?.string().orEmpty()
                    if (bodyStr.isNotBlank()) {
                        val fJson = JSONObject(bodyStr).let { it.optJSONObject("file") ?: it }
                        state = fJson.optString("state", state)
                        if (fileUri.isBlank()) fileUri = fJson.optString("uri", "")
                    }
                }
            }
        }

        if (state.equals("FAILED", ignoreCase = true)) {
            return Result.failure(RuntimeException("Gemini Files API failed to process $displayName."))
        }
        if (fileUri.isBlank()) {
            return Result.failure(RuntimeException("Gemini Files API did not return a fileUri."))
        }

        return Result.success(
            MediaAttachment(
                id = System.nanoTime(),
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = resolvedSizeBytes,
                transport = AttachmentTransport.GEMINI_FILE_URI,
                fileUri = fileUri
            )
        )
    }
}
