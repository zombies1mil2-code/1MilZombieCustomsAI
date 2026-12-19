package com.zombiecustoms.onemil.ai

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class GroundedSource(
    val title: String,
    val uri: String
)

data class ExecutedCodeBlock(
    val language: String,
    val code: String,
    val outcome: String = "",
    val output: String = ""
)

data class FunctionCallRecord(
    val name: String,
    val argsJson: String
)

data class TokenUsageStats(
    val promptTokens: Int = 0,
    val outputTokens: Int = 0,
    val thoughtsTokens: Int = 0,
    val totalTokens: Int = 0,
    val avgLogprobs: Double? = null
)

data class WireTrace(
    val method: String,
    val sanitizedUrl: String,
    val requestHeadersSummary: String,
    val requestJson: String,
    val httpStatus: Int,
    val elapsedMs: Long,
    val sseFrameCount: Int,
    val rawResponsePreview: String
)

data class RemoteModelInfo(
    val slug: String,
    val displayName: String,
    val inputTokenLimit: Int,
    val outputTokenLimit: Int,
    val methods: List<String>
)

data class ChatMessage(
    val id: Long,
    val role: String, // "user" or "model"
    val text: String,
    val attachments: List<MediaAttachment> = emptyList(),
    val thoughts: String = "",
    val thoughtsTokens: Int = 0,
    val codeBlocks: List<ExecutedCodeBlock> = emptyList(),
    val groundedSources: List<GroundedSource> = emptyList(),
    val searchQueries: List<String> = emptyList(),
    val functionCalls: List<FunctionCallRecord> = emptyList(),
    val usage: TokenUsageStats? = null,
    val wireTrace: WireTrace? = null,
    val metaBadge: String = "",
    val isStreaming: Boolean = false,
    val isError: Boolean = false,
    val excludeFromHistory: Boolean = false
)

data class StreamSnapshot(
    val text: String,
    val thoughts: String,
    val thoughtsTokens: Int,
    val codeBlocks: List<ExecutedCodeBlock>,
    val groundedSources: List<GroundedSource>,
    val searchQueries: List<String>,
    val functionCalls: List<FunctionCallRecord>,
    val resolvedModel: String,
    val modeSummary: String
)

data class ModelReply(
    val text: String,
    val thoughts: String,
    val codeBlocks: List<ExecutedCodeBlock>,
    val groundedSources: List<GroundedSource>,
    val searchQueries: List<String>,
    val functionCalls: List<FunctionCallRecord>,
    val usage: TokenUsageStats,
    val wireTrace: WireTrace,
    val resolvedModel: String,
    val modeSummary: String,
    val finishReason: String
)

class WireException(
    override val message: String,
    val wireTrace: WireTrace?
) : RuntimeException(message)

private enum class InternalThinkingMode {
    LEVEL,
    BUDGET,
    BUDGET_NO_THOUGHTS,
    OMIT
}

class GeminiClient {
    private val baseHttpClient = OkHttpClient()

    @Volatile
    var lastWireTrace: WireTrace? = null
        private set

    private fun clientFor(config: AppConfig): OkHttpClient {
        return baseHttpClient.newBuilder()
            .connectTimeout(config.connectTimeoutSec.coerceAtLeast(1).toLong(), TimeUnit.SECONDS)
            .readTimeout(config.readTimeoutSec.coerceAtLeast(1).toLong(), TimeUnit.SECONDS)
            .writeTimeout(config.writeTimeoutSec.coerceAtLeast(1).toLong(), TimeUnit.SECONDS)
            .build()
    }

    private fun buildEndpointAndHeaders(
        config: AppConfig,
        rawPath: String,
        querySuffix: String = ""
    ): Triple<String, String, Map<String, String>> {
        val cleanBase = config.baseUrl.trim().trimEnd('/')
        if (cleanBase.isEmpty()) {
            throw IllegalArgumentException("Base URL cannot be empty.")
        }
        val cleanKey = config.apiKey.trim()
        if (config.authMode != AuthMode.NONE && cleanKey.isEmpty()) {
            throw IllegalArgumentException(
                "API Key / Token is empty. Enter it in Zombi Admin Console -> Endpoint & Auth (or switch Auth Mode to 'No Auth Header' for local servers)."
            )
        }

        val headers = linkedMapOf<String, String>()
        var fullUrl = "$cleanBase$rawPath"
        var sanitizedUrl = "$cleanBase$rawPath"

        val queryPartsActual = mutableListOf<String>()
        val queryPartsSanitized = mutableListOf<String>()
        if (querySuffix.isNotBlank()) {
            queryPartsActual.add(querySuffix)
            queryPartsSanitized.add(querySuffix)
        }

        when (config.authMode) {
            AuthMode.QUERY_KEY -> {
                queryPartsActual.add("key=$cleanKey")
                queryPartsSanitized.add("key=***REDACTED***")
            }
            AuthMode.X_GOOG_HEADER -> {
                headers["x-goog-api-key"] = cleanKey
            }
            AuthMode.BEARER_HEADER -> {
                headers["Authorization"] = "Bearer $cleanKey"
            }
            AuthMode.NONE -> {
                // No auth header or query param attached
            }
        }

        if (queryPartsActual.isNotEmpty()) {
            fullUrl += "?" + queryPartsActual.joinToString("&")
            sanitizedUrl += "?" + queryPartsSanitized.joinToString("&")
        }

        if (config.customHeadersJson.isNotBlank()) {
            val customObj = try {
                JSONObject(config.customHeadersJson)
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid Custom Headers JSON: ${e.message}")
            }
            val iter = customObj.keys()
            while (iter.hasNext()) {
                val k = iter.next()
                headers[k] = customObj.optString(k, "")
            }
        }

        return Triple(fullUrl, sanitizedUrl, headers)
    }

    private fun summarizeHeaders(headers: Map<String, String>): String {
        if (headers.isEmpty()) return "(none)"
        return headers.entries.joinToString("\n") { (k, v) ->
            val lower = k.lowercase()
            val shown = if ("key" in lower || "auth" in lower || "token" in lower || "cookie" in lower) {
                if (v.length > 8) v.take(4) + "..." + v.takeLast(3) else "***"
            } else {
                v
            }
            "$k: $shown"
        }
    }

    suspend fun listAvailableModels(config: AppConfig): Result<List<RemoteModelInfo>> =
        withContext(Dispatchers.IO) {
            try {
                val path = when (config.protocol) {
                    ApiProtocol.GEMINI_REST -> {
                        val ver = config.apiVersion.trim().trim('/')
                        "/$ver/models"
                    }
                    ApiProtocol.OPENAI_COMPAT -> "/v1/models"
                }
                val query = if (config.protocol == ApiProtocol.GEMINI_REST) "pageSize=100" else ""
                val (fullUrl, sanitizedUrl, headers) = buildEndpointAndHeaders(config, path, query)

                val reqBuilder = Request.Builder().url(fullUrl).get()
                for ((k, v) in headers) {
                    reqBuilder.header(k, v)
                }

                val t0 = SystemClock.elapsedRealtime()
                clientFor(config).newCall(reqBuilder.build()).execute().use { response ->
                    val elapsed = SystemClock.elapsedRealtime() - t0
                    val rawBody = response.body?.string().orEmpty()
                    val trace = WireTrace(
                        method = "GET",
                        sanitizedUrl = sanitizedUrl,
                        requestHeadersSummary = summarizeHeaders(headers),
                        requestJson = "(GET request - no body)",
                        httpStatus = response.code,
                        elapsedMs = elapsed,
                        sseFrameCount = 0,
                        rawResponsePreview = rawBody.take(12_000)
                    )
                    lastWireTrace = trace

                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            WireException("HTTP ${response.code}: $rawBody", trace)
                        )
                    }

                    val root = JSONObject(rawBody)
                    val out = mutableListOf<RemoteModelInfo>()

                    if (config.protocol == ApiProtocol.GEMINI_REST) {
                        val modelsArr = root.optJSONArray("models") ?: JSONArray()
                        for (i in 0 until modelsArr.length()) {
                            val obj = modelsArr.getJSONObject(i)
                            val slug = obj.optString("name", "").removePrefix("models/")
                            if (slug.isBlank()) continue
                            val methodsJson = obj.optJSONArray("supportedGenerationMethods")
                            val methodsList = mutableListOf<String>()
                            if (methodsJson != null) {
                                for (j in 0 until methodsJson.length()) {
                                    methodsList.add(methodsJson.optString(j))
                                }
                            }
                            out.add(
                                RemoteModelInfo(
                                    slug = slug,
                                    displayName = obj.optString("displayName", slug),
                                    inputTokenLimit = obj.optInt("inputTokenLimit", 0),
                                    outputTokenLimit = obj.optInt("outputTokenLimit", 0),
                                    methods = methodsList
                                )
                            )
                        }
                    } else {
                        val dataArr = root.optJSONArray("data") ?: JSONArray()
                        for (i in 0 until dataArr.length()) {
                            val obj = dataArr.getJSONObject(i)
                            val id = obj.optString("id", "")
                            if (id.isBlank()) continue
                            out.add(
                                RemoteModelInfo(
                                    slug = id,
                                    displayName = id,
                                    inputTokenLimit = 0,
                                    outputTokenLimit = 0,
                                    methods = listOf("chat.completions")
                                )
                            )
                        }
                    }

                    val sorted = out.sortedWith(
                        compareBy<RemoteModelInfo> { info ->
                            val lower = info.slug.lowercase()
                            when {
                                "carbon" in lower -> 0
                                "gemini-4" in lower -> 1
                                "thinking" in lower || "pro" in lower -> 2
                                else -> 3
                            }
                        }.thenByDescending { it.slug }
                    )
                    Result.success(sorted)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun shouldHopModelOnError(errMsg: String): Boolean {
        return errMsg.contains("HTTP 429") ||
            errMsg.contains("HTTP 404") ||
            errMsg.contains("HTTP 403") ||
            errMsg.contains("HTTP 503") ||
            errMsg.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
            errMsg.contains("NOT_FOUND", ignoreCase = true) ||
            errMsg.contains("quota", ignoreCase = true) ||
            errMsg.contains("rate limit", ignoreCase = true)
    }

    suspend fun sendConversation(
        history: List<ChatMessage>,
        config: AppConfig,
        onStreamUpdate: (suspend (StreamSnapshot) -> Unit)? = null
    ): Result<ModelReply> = withContext(Dispatchers.IO) {
        try {
            val activeConfig = config.withSmartKeyAutoRouting(config.apiKey)
            val requestedModel = activeConfig.model.trim().removePrefix("models/").ifEmpty { "gemini-3.8-flash" }

            if (activeConfig.protocol == ApiProtocol.OPENAI_COMPAT) {
                var oaRes = executeOpenAiCompatible(
                    model = requestedModel,
                    history = history,
                    config = activeConfig,
                    onStreamUpdate = onStreamUpdate
                )
                if (oaRes.isFailure &&
                    activeConfig.quotaHopperEnabled &&
                    activeConfig.baseUrl.contains("openrouter.ai", ignoreCase = true) &&
                    !requestedModel.equals("openrouter/free", ignoreCase = true)
                ) {
                    val msg = oaRes.exceptionOrNull()?.message.orEmpty()
                    if (shouldHopModelOnError(msg)) {
                        oaRes = executeOpenAiCompatible(
                            model = "openrouter/free",
                            history = history,
                            config = activeConfig,
                            onStreamUpdate = onStreamUpdate
                        )
                    }
                }
                return@withContext oaRes
            }

            var attemptResult = runGeminiWithPolicy(
                model = requestedModel,
                history = history,
                config = activeConfig,
                onStreamUpdate = onStreamUpdate
            )

            // Automatic Quota-Hopper & Model Failover Cascade (handles 429 rate-limits, 404 retired/paid slugs, 403, 503)
            if ((activeConfig.quotaHopperEnabled || activeConfig.autoFallbackRetries) && attemptResult.isFailure) {
                val firstErr = attemptResult.exceptionOrNull()?.message.orEmpty()
                if (shouldHopModelOnError(firstErr)) {
                    val candidateChain = LinkedHashSet<String>()
                    for (slug in FREE_GEMINI_FAILOVER_CHAIN) {
                        if (!slug.equals(requestedModel, ignoreCase = true)) {
                            candidateChain.add(slug)
                        }
                    }

                    for (fallbackSlug in candidateChain) {
                        currentCoroutineContext().ensureActive()
                        val hopRes = runGeminiWithPolicy(
                            model = fallbackSlug,
                            history = history,
                            config = activeConfig,
                            onStreamUpdate = onStreamUpdate
                        )
                        if (hopRes.isSuccess) {
                            val reply = hopRes.getOrThrow()
                            return@withContext Result.success(
                                reply.copy(
                                    modeSummary = "${reply.modeSummary} • auto-hopped"
                                )
                            )
                        }
                        val hopErr = hopRes.exceptionOrNull()?.message.orEmpty()
                        if (!shouldHopModelOnError(hopErr)) {
                            return@withContext hopRes
                        }
                    }

                    // Final dynamic discovery fallback from key's live enabled models
                    val liveModels = listAvailableModels(activeConfig).getOrNull().orEmpty()
                        .filter { info ->
                            info.methods.isEmpty() || info.methods.any { m -> m.contains("generateContent", ignoreCase = true) }
                        }
                        .map { it.slug }
                        .filter { slug ->
                            !slug.equals(requestedModel, ignoreCase = true) &&
                                slug !in candidateChain &&
                                !slug.contains("embedding", ignoreCase = true) &&
                                !slug.contains("imagen", ignoreCase = true) &&
                                !slug.contains("veo", ignoreCase = true)
                        }

                    for (liveSlug in liveModels.take(4)) {
                        currentCoroutineContext().ensureActive()
                        val liveRes = runGeminiWithPolicy(
                            model = liveSlug,
                            history = history,
                            config = activeConfig,
                            onStreamUpdate = onStreamUpdate
                        )
                        if (liveRes.isSuccess) {
                            val reply = liveRes.getOrThrow()
                            return@withContext Result.success(
                                reply.copy(
                                    modeSummary = "${reply.modeSummary} • auto-discovered"
                                )
                            )
                        }
                    }
                }
            }

            attemptResult
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("Cancelled by user", e)
            }
            Result.failure(e)
        }
    }

    private suspend fun runGeminiWithPolicy(
        model: String,
        history: List<ChatMessage>,
        config: AppConfig,
        onStreamUpdate: (suspend (StreamSnapshot) -> Unit)?
    ): Result<ModelReply> {
        val initialThinking = when (config.thinkingStyle) {
            ThinkingConfigStyle.OMIT -> InternalThinkingMode.OMIT
            ThinkingConfigStyle.BUDGET -> InternalThinkingMode.BUDGET
            ThinkingConfigStyle.LEVEL -> {
                if (config.customThinkingBudget.trim().toIntOrNull() != null) {
                    InternalThinkingMode.BUDGET
                } else if (config.thinkingLevel == ThinkingLevel.OFF) {
                    InternalThinkingMode.BUDGET
                } else {
                    InternalThinkingMode.LEVEL
                }
            }
        }

        var safetyOverride: String? = null
        var thinkingMode = initialThinking

        // If Admin disabled Auto-Fallback Retries (Strict Raw Wire Mode), execute once verbatim
        if (!config.autoFallbackRetries) {
            val payload = buildGeminiPayload(history, config, safetyOverride, thinkingMode)
            return if (config.streamSse) {
                executeGeminiSse(model, payload, thinkingMode, config, onStreamUpdate)
            } else {
                executeGeminiUnary(model, payload, thinkingMode, config)
            }
        }

        repeat(4) {
            currentCoroutineContext().ensureActive()
            val payload = buildGeminiPayload(history, config, safetyOverride, thinkingMode)
            val res = if (config.streamSse) {
                executeGeminiSse(model, payload, thinkingMode, config, onStreamUpdate)
            } else {
                executeGeminiUnary(model, payload, thinkingMode, config)
            }
            if (res.isSuccess) return res

            val msg = res.exceptionOrNull()?.message.orEmpty()
            val isBadArg = msg.contains("HTTP 400") || msg.contains("INVALID_ARGUMENT", ignoreCase = true)
            if (!isBadArg) return res

            var adjusted = false
            if (safetyOverride == null &&
                config.globalSafetyMode == "OFF" &&
                (msg.contains("safety", ignoreCase = true) || msg.contains("threshold", ignoreCase = true))
            ) {
                safetyOverride = "BLOCK_NONE"
                adjusted = true
            } else if (thinkingMode == InternalThinkingMode.LEVEL &&
                (msg.contains("thinkingLevel", ignoreCase = true) ||
                    msg.contains("thinking_level", ignoreCase = true) ||
                    msg.contains("thinkingConfig", ignoreCase = true) ||
                    msg.contains("thinking_config", ignoreCase = true))
            ) {
                thinkingMode = InternalThinkingMode.BUDGET
                adjusted = true
            } else if (thinkingMode == InternalThinkingMode.BUDGET &&
                (msg.contains("includeThoughts", ignoreCase = true) ||
                    msg.contains("include_thoughts", ignoreCase = true))
            ) {
                thinkingMode = InternalThinkingMode.BUDGET_NO_THOUGHTS
                adjusted = true
            } else if (thinkingMode != InternalThinkingMode.OMIT &&
                msg.contains("thinking", ignoreCase = true)
            ) {
                thinkingMode = InternalThinkingMode.OMIT
                adjusted = true
            } else if (safetyOverride == null && config.globalSafetyMode == "OFF") {
                safetyOverride = "BLOCK_NONE"
                adjusted = true
            }

            if (!adjusted) return res
        }

        val finalPayload = buildGeminiPayload(history, config, safetyOverride, thinkingMode)
        return if (config.streamSse) {
            executeGeminiSse(model, finalPayload, thinkingMode, config, onStreamUpdate)
        } else {
            executeGeminiUnary(model, finalPayload, thinkingMode, config)
        }
    }

    private fun buildGeminiPayload(
        history: List<ChatMessage>,
        config: AppConfig,
        safetyFallbackOverride: String?,
        thinkingMode: InternalThinkingMode
    ): JSONObject {
        val root = JSONObject()

        val sysText = config.effectiveSystemInstruction()
        if (sysText.isNotBlank()) {
            val sysParts = JSONArray().put(JSONObject().put("text", sysText))
            root.put("systemInstruction", JSONObject().put("parts", sysParts))
        }

        val contentsArray = JSONArray()
        for (msg in history) {
            if (msg.isError || msg.excludeFromHistory || msg.isStreaming) continue
            val partsArr = JSONArray()
            for (att in msg.attachments) {
                when (att.transport) {
                    AttachmentTransport.INLINE_BASE64 -> {
                        if (att.base64Data.isNotBlank()) {
                            partsArr.put(
                                JSONObject().put(
                                    "inlineData",
                                    JSONObject()
                                        .put("mimeType", att.mimeType)
                                        .put("data", att.base64Data)
                                )
                            )
                        }
                    }
                    AttachmentTransport.GEMINI_FILE_URI -> {
                        if (att.fileUri.isNotBlank()) {
                            partsArr.put(
                                JSONObject().put(
                                    "fileData",
                                    JSONObject()
                                        .put("mimeType", att.mimeType)
                                        .put("fileUri", att.fileUri)
                                )
                            )
                        }
                    }
                }
            }
            if (msg.text.isNotBlank() || partsArr.length() == 0) {
                partsArr.put(JSONObject().put("text", msg.text))
            }
            val contentObj = JSONObject()
                .put("role", msg.role)
                .put("parts", partsArr)
            contentsArray.put(contentObj)
        }
        root.put("contents", contentsArray)

        // Granular or global safetySettings
        if (config.globalSafetyMode != "OMIT") {
            val safetyArray = JSONArray()
            for (category in ALL_HARM_CATEGORIES) {
                val catThreshold = when {
                    safetyFallbackOverride != null -> safetyFallbackOverride
                    config.globalSafetyMode == "PER_CATEGORY" ->
                        config.perCategorySafety[category] ?: "OFF"
                    else -> config.globalSafetyMode
                }
                if (catThreshold != "OMIT") {
                    safetyArray.put(
                        JSONObject()
                            .put("category", category)
                            .put("threshold", catThreshold)
                    )
                }
            }
            if (safetyArray.length() > 0) {
                root.put("safetySettings", safetyArray)
            }
        }

        // Grounding & Custom Tools
        val toolsArray = JSONArray()
        if (config.enableGoogleSearch) {
            toolsArray.put(JSONObject().put("googleSearch", JSONObject()))
        }
        if (config.enableCodeExecution) {
            toolsArray.put(JSONObject().put("codeExecution", JSONObject()))
        }
        if (config.enableUrlContext) {
            toolsArray.put(JSONObject().put("urlContext", JSONObject()))
        }
        if (config.customToolsJson.isNotBlank()) {
            val parsedCustomTools = try {
                val trimmed = config.customToolsJson.trim()
                if (trimmed.startsWith("[")) {
                    JSONArray(trimmed)
                } else {
                    JSONArray().put(JSONObject(trimmed))
                }
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid Custom Tools JSON: ${e.message}")
            }
            for (i in 0 until parsedCustomTools.length()) {
                toolsArray.put(parsedCustomTools.get(i))
            }
        }
        if (toolsArray.length() > 0) {
            root.put("tools", toolsArray)
        }

        if (config.toolCallingMode.isNotBlank()) {
            val fnCfg = JSONObject().put("mode", config.toolCallingMode.trim())
            root.put("toolConfig", JSONObject().put("functionCallingConfig", fnCfg))
        }

        // Full generationConfig
        val genConfig = JSONObject()
        config.temperature.trim().toDoubleOrNull()?.let { genConfig.put("temperature", it) }
        config.topP.trim().toDoubleOrNull()?.let { genConfig.put("topP", it) }
        config.topK.trim().toIntOrNull()?.let { genConfig.put("topK", it) }
        config.maxOutputTokens.trim().toIntOrNull()?.let { genConfig.put("maxOutputTokens", it) }
        config.candidateCount.trim().toIntOrNull()?.let { genConfig.put("candidateCount", it) }
        config.seed.trim().toIntOrNull()?.let { genConfig.put("seed", it) }
        config.presencePenalty.trim().toDoubleOrNull()?.let { genConfig.put("presencePenalty", it) }
        config.frequencyPenalty.trim().toDoubleOrNull()?.let { genConfig.put("frequencyPenalty", it) }

        val stops = config.stopSequencesRaw
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (stops.isNotEmpty()) {
            val stopArr = JSONArray()
            for (s in stops) stopArr.put(s)
            genConfig.put("stopSequences", stopArr)
        }

        if (config.responseMimeType.isNotBlank()) {
            genConfig.put("responseMimeType", config.responseMimeType.trim())
        }
        if (config.responseSchemaJson.isNotBlank()) {
            val schemaObj = try {
                JSONObject(config.responseSchemaJson.trim())
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid Response Schema JSON: ${e.message}")
            }
            genConfig.put("responseSchema", schemaObj)
        }
        if (config.responseLogprobs) {
            genConfig.put("responseLogprobs", true)
            config.logprobsCount.trim().toIntOrNull()?.let { genConfig.put("logprobs", it) }
        }

        val resolvedBudget = config.customThinkingBudget.trim().toIntOrNull()
            ?: config.thinkingLevel.fallbackBudget

        when (thinkingMode) {
            InternalThinkingMode.LEVEL -> {
                val thinkingObj = JSONObject().put("thinkingLevel", config.thinkingLevel.apiValue)
                if (config.includeThoughts) {
                    thinkingObj.put("includeThoughts", true)
                }
                genConfig.put("thinkingConfig", thinkingObj)
            }
            InternalThinkingMode.BUDGET -> {
                val thinkingObj = JSONObject().put("thinkingBudget", resolvedBudget)
                if (config.includeThoughts && resolvedBudget != 0) {
                    thinkingObj.put("includeThoughts", true)
                }
                genConfig.put("thinkingConfig", thinkingObj)
            }
            InternalThinkingMode.BUDGET_NO_THOUGHTS -> {
                val thinkingObj = JSONObject().put("thinkingBudget", resolvedBudget)
                genConfig.put("thinkingConfig", thinkingObj)
            }
            InternalThinkingMode.OMIT -> {
                // Deliberately omitted
            }
        }

        if (genConfig.length() > 0) {
            root.put("generationConfig", genConfig)
        }

        // Unrestricted Raw Root JSON Override / Patch
        if (config.rawJsonOverride.isNotBlank()) {
            val patchObj = try {
                JSONObject(config.rawJsonOverride.trim())
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid Raw Root JSON Override: ${e.message}")
            }
            val iter = patchObj.keys()
            while (iter.hasNext()) {
                val key = iter.next()
                root.put(key, patchObj.get(key))
            }
        }

        return root
    }

    private fun describeThinkingMode(
        thinkingMode: InternalThinkingMode,
        config: AppConfig
    ): String {
        val resolvedBudget = config.customThinkingBudget.trim().toIntOrNull()
            ?: config.thinkingLevel.fallbackBudget
        return when (thinkingMode) {
            InternalThinkingMode.LEVEL -> "think=${config.thinkingLevel.apiValue}"
            InternalThinkingMode.BUDGET, InternalThinkingMode.BUDGET_NO_THOUGHTS ->
                "budget=$resolvedBudget"
            InternalThinkingMode.OMIT -> "think=default"
        }
    }

    private fun extractCandidateDetails(
        chunkJson: JSONObject,
        answerSb: StringBuilder,
        thoughtsSb: StringBuilder,
        codeBlocks: MutableList<ExecutedCodeBlock>,
        sourcesMap: LinkedHashMap<String, GroundedSource>,
        searchQueriesSet: LinkedHashSet<String>,
        functionCalls: MutableList<FunctionCallRecord>
    ): Pair<String, Double?> {
        var finishReason = ""
        var avgLogprobs: Double? = null

        val candidates = chunkJson.optJSONArray("candidates")
        if (candidates != null && candidates.length() > 0) {
            val cand = candidates.getJSONObject(0)
            val fr = cand.optString("finishReason", "")
            if (fr.isNotBlank()) finishReason = fr
            if (cand.has("avgLogprobs") && !cand.isNull("avgLogprobs")) {
                avgLogprobs = cand.optDouble("avgLogprobs")
            }

            val content = cand.optJSONObject("content")
            val parts = content?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val partObj = parts.getJSONObject(i)

                    if (partObj.has("text")) {
                        val piece = partObj.optString("text", "")
                        if (partObj.optBoolean("thought", false)) {
                            thoughtsSb.append(piece)
                        } else {
                            answerSb.append(piece)
                        }
                    }

                    val execCode = partObj.optJSONObject("executableCode")
                    if (execCode != null) {
                        codeBlocks.add(
                            ExecutedCodeBlock(
                                language = execCode.optString("language", "PYTHON"),
                                code = execCode.optString("code", "")
                            )
                        )
                    }

                    val execRes = partObj.optJSONObject("codeExecutionResult")
                    if (execRes != null) {
                        val outcome = execRes.optString("outcome", "")
                        val output = execRes.optString("output", "")
                        if (codeBlocks.isNotEmpty() && codeBlocks.last().outcome.isEmpty()) {
                            val lastIdx = codeBlocks.lastIndex
                            codeBlocks[lastIdx] = codeBlocks[lastIdx].copy(
                                outcome = outcome,
                                output = output
                            )
                        } else {
                            codeBlocks.add(
                                ExecutedCodeBlock(
                                    language = "STDOUT",
                                    code = "",
                                    outcome = outcome,
                                    output = output
                                )
                            )
                        }
                    }

                    val fnCall = partObj.optJSONObject("functionCall")
                    if (fnCall != null) {
                        val fnName = fnCall.optString("name", "unknown_function")
                        val fnArgs = fnCall.optJSONObject("args")?.toString(2) ?: "{}"
                        functionCalls.add(FunctionCallRecord(name = fnName, argsJson = fnArgs))
                    }
                }
            }

            val grounding = cand.optJSONObject("groundingMetadata")
            if (grounding != null) {
                val queries = grounding.optJSONArray("webSearchQueries")
                if (queries != null) {
                    for (qIdx in 0 until queries.length()) {
                        val q = queries.optString(qIdx, "").trim()
                        if (q.isNotEmpty()) searchQueriesSet.add(q)
                    }
                }
                val chunks = grounding.optJSONArray("groundingChunks")
                if (chunks != null) {
                    for (cIdx in 0 until chunks.length()) {
                        val web = chunks.getJSONObject(cIdx).optJSONObject("web")
                        if (web != null) {
                            val uri = web.optString("uri", "").trim()
                            val title = web.optString("title", uri).trim().ifEmpty { uri }
                            if (uri.isNotEmpty()) {
                                sourcesMap[uri] = GroundedSource(title = title, uri = uri)
                            }
                        }
                    }
                }
            }
        }
        return Pair(finishReason, avgLogprobs)
    }

    private suspend fun executeGeminiSse(
        model: String,
        payload: JSONObject,
        thinkingMode: InternalThinkingMode,
        config: AppConfig,
        onStreamUpdate: (suspend (StreamSnapshot) -> Unit)?
    ): Result<ModelReply> {
        val ver = config.apiVersion.trim().trim('/')
        val rawPath = "/$ver/models/$model:streamGenerateContent"
        val (fullUrl, sanitizedUrl, headers) = buildEndpointAndHeaders(config, rawPath, "alt=sse")

        val prettyRequestJson = payload.toString(2)
        val reqBody = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val reqBuilder = Request.Builder()
            .url(fullUrl)
            .header("Accept", "text/event-stream")
            .post(reqBody)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }

        val call = clientFor(config).newCall(reqBuilder.build())
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        val t0 = SystemClock.elapsedRealtime()
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body?.string().orEmpty()
                    val trace = WireTrace(
                        method = "POST",
                        sanitizedUrl = sanitizedUrl,
                        requestHeadersSummary = summarizeHeaders(headers),
                        requestJson = prettyRequestJson,
                        httpStatus = response.code,
                        elapsedMs = SystemClock.elapsedRealtime() - t0,
                        sseFrameCount = 0,
                        rawResponsePreview = errBody.take(16_000)
                    )
                    lastWireTrace = trace
                    return Result.failure(WireException("HTTP ${response.code}: $errBody", trace))
                }

                val responseBody = response.body
                    ?: return Result.failure(RuntimeException("Empty HTTP body from SSE endpoint."))

                val modeSummary = "${describeThinkingMode(thinkingMode, config)} • SSE"
                val answerSb = StringBuilder()
                val thoughtsSb = StringBuilder()
                val codeBlocks = mutableListOf<ExecutedCodeBlock>()
                val sourcesMap = linkedMapOf<String, GroundedSource>()
                val searchQueriesSet = linkedSetOf<String>()
                val functionCalls = mutableListOf<FunctionCallRecord>()

                var promptTokens = 0
                var outputTokens = 0
                var thoughtsTokens = 0
                var totalTokens = 0
                var avgLogprobs: Double? = null
                var lastFinishReason = ""
                var lastBlockReason = ""
                var midStreamError = ""
                var sseFrames = 0
                val rawFramesSample = StringBuilder()

                var lastEmitMs = 0L
                var emittedFirstThought = false
                var emittedFirstAnswer = false

                suspend fun maybeEmit(force: Boolean = false) {
                    if (onStreamUpdate == null) return
                    val now = SystemClock.elapsedRealtime()
                    val firstT = !emittedFirstThought && thoughtsSb.isNotEmpty()
                    val firstA = !emittedFirstAnswer && answerSb.isNotEmpty()
                    if (force || firstT || firstA || (now - lastEmitMs >= 35L)) {
                        if (thoughtsSb.isNotEmpty()) emittedFirstThought = true
                        if (answerSb.isNotEmpty()) emittedFirstAnswer = true
                        lastEmitMs = now
                        val snap = StreamSnapshot(
                            text = answerSb.toString(),
                            thoughts = thoughtsSb.toString().trimStart(),
                            thoughtsTokens = thoughtsTokens,
                            codeBlocks = codeBlocks.toList(),
                            groundedSources = sourcesMap.values.toList(),
                            searchQueries = searchQueriesSet.toList(),
                            functionCalls = functionCalls.toList(),
                            resolvedModel = model,
                            modeSummary = modeSummary
                        )
                        withContext(Dispatchers.Main) {
                            onStreamUpdate(snap)
                        }
                    }
                }

                fun consumeFrame(rawData: String): Boolean {
                    val trimmed = rawData.trim()
                    if (trimmed.isEmpty()) return true
                    if (trimmed == "[DONE]") return false

                    sseFrames++
                    if (rawFramesSample.length < 14_000) {
                        rawFramesSample.append("Frame #").append(sseFrames).append(":\n")
                            .append(trimmed).append("\n\n")
                    }

                    val chunkJson = JSONObject(trimmed)
                    val errObj = chunkJson.optJSONObject("error")
                    if (errObj != null) {
                        midStreamError = "SSE error (${errObj.optInt("code")}): ${errObj.optString("message", errObj.toString())}"
                        return false
                    }

                    val usage = chunkJson.optJSONObject("usageMetadata")
                    if (usage != null) {
                        promptTokens = usage.optInt("promptTokenCount", promptTokens)
                        outputTokens = usage.optInt("candidatesTokenCount", outputTokens)
                        thoughtsTokens = usage.optInt("thoughtsTokenCount", thoughtsTokens)
                        totalTokens = usage.optInt("totalTokenCount", totalTokens)
                    }

                    val block = chunkJson.optJSONObject("promptFeedback")?.optString("blockReason", "").orEmpty()
                    if (block.isNotBlank()) lastBlockReason = block

                    val (fr, lp) = extractCandidateDetails(
                        chunkJson = chunkJson,
                        answerSb = answerSb,
                        thoughtsSb = thoughtsSb,
                        codeBlocks = codeBlocks,
                        sourcesMap = sourcesMap,
                        searchQueriesSet = searchQueriesSet,
                        functionCalls = functionCalls
                    )
                    if (fr.isNotBlank()) lastFinishReason = fr
                    if (lp != null) avgLogprobs = lp
                    return true
                }

                BufferedReader(
                    InputStreamReader(responseBody.byteStream(), StandardCharsets.UTF_8)
                ).use { reader ->
                    val eventLines = mutableListOf<String>()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val line = reader.readLine() ?: break
                        if (line.startsWith(":")) continue
                        if (line.startsWith("data:")) {
                            val part = line.removePrefix("data:").let {
                                if (it.startsWith(" ")) it.substring(1) else it
                            }
                            eventLines.add(part)
                        } else if (line.isEmpty()) {
                            if (eventLines.isNotEmpty()) {
                                val joined = eventLines.joinToString("\n")
                                eventLines.clear()
                                val cont = consumeFrame(joined)
                                maybeEmit(force = !cont)
                                if (!cont) break
                            }
                        }
                    }
                    if (eventLines.isNotEmpty()) {
                        consumeFrame(eventLines.joinToString("\n"))
                    }
                }

                maybeEmit(force = true)

                val elapsed = SystemClock.elapsedRealtime() - t0
                val trace = WireTrace(
                    method = "POST",
                    sanitizedUrl = sanitizedUrl,
                    requestHeadersSummary = summarizeHeaders(headers),
                    requestJson = prettyRequestJson,
                    httpStatus = response.code,
                    elapsedMs = elapsed,
                    sseFrameCount = sseFrames,
                    rawResponsePreview = rawFramesSample.toString().ifEmpty { "(0 SSE frames)" }
                )
                lastWireTrace = trace

                val hasStructured = codeBlocks.isNotEmpty() || functionCalls.isNotEmpty()
                if (midStreamError.isNotEmpty() && answerSb.isEmpty() && thoughtsSb.isEmpty() && !hasStructured) {
                    return Result.failure(WireException(midStreamError, trace))
                }

                if (answerSb.isEmpty() && thoughtsSb.isEmpty() && !hasStructured) {
                    val reason = if (lastBlockReason.isNotBlank()) {
                        "Upstream API returned no stream candidates (blockReason: $lastBlockReason)."
                    } else {
                        "Empty SSE output (finishReason: ${lastFinishReason.ifBlank { "UNKNOWN" }})."
                    }
                    return Result.failure(WireException(reason, trace))
                }

                val finalAnswer = buildString {
                    when {
                        answerSb.isNotEmpty() -> append(answerSb)
                        hasStructured -> append("")
                        else -> append("(See reasoning trace above)")
                    }
                    if (midStreamError.isNotEmpty()) {
                        append("\n\n[Stream interrupted: $midStreamError]")
                    }
                }

                return Result.success(
                    ModelReply(
                        text = finalAnswer,
                        thoughts = thoughtsSb.toString().trim(),
                        codeBlocks = codeBlocks,
                        groundedSources = sourcesMap.values.toList(),
                        searchQueries = searchQueriesSet.toList(),
                        functionCalls = functionCalls,
                        usage = TokenUsageStats(
                            promptTokens = promptTokens,
                            outputTokens = outputTokens,
                            thoughtsTokens = thoughtsTokens,
                            totalTokens = totalTokens,
                            avgLogprobs = avgLogprobs
                        ),
                        wireTrace = trace,
                        resolvedModel = model,
                        modeSummary = "$modeSummary • ${elapsed}ms",
                        finishReason = lastFinishReason
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive || call.isCanceled()) {
                throw CancellationException("SSE stream cancelled", e)
            }
            return Result.failure(e)
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun executeGeminiUnary(
        model: String,
        payload: JSONObject,
        thinkingMode: InternalThinkingMode,
        config: AppConfig
    ): Result<ModelReply> {
        val ver = config.apiVersion.trim().trim('/')
        val rawPath = "/$ver/models/$model:generateContent"
        val (fullUrl, sanitizedUrl, headers) = buildEndpointAndHeaders(config, rawPath)

        val prettyRequestJson = payload.toString(2)
        val reqBody = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val reqBuilder = Request.Builder().url(fullUrl).post(reqBody)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }

        val call = clientFor(config).newCall(reqBuilder.build())
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        val t0 = SystemClock.elapsedRealtime()
        try {
            call.execute().use { response ->
                val elapsed = SystemClock.elapsedRealtime() - t0
                val rawBody = response.body?.string().orEmpty()
                val trace = WireTrace(
                    method = "POST",
                    sanitizedUrl = sanitizedUrl,
                    requestHeadersSummary = summarizeHeaders(headers),
                    requestJson = prettyRequestJson,
                    httpStatus = response.code,
                    elapsedMs = elapsed,
                    sseFrameCount = 0,
                    rawResponsePreview = rawBody.take(16_000)
                )
                lastWireTrace = trace

                if (!response.isSuccessful) {
                    return Result.failure(WireException("HTTP ${response.code}: $rawBody", trace))
                }

                val json = JSONObject(rawBody)
                val candidates = json.optJSONArray("candidates")
                if (candidates == null || candidates.length() == 0) {
                    val blockReason = json.optJSONObject("promptFeedback")
                        ?.optString("blockReason", "UNKNOWN") ?: "NO_CANDIDATES"
                    return Result.failure(
                        WireException("Upstream API returned no response (blockReason: $blockReason).", trace)
                    )
                }

                val usageObj = json.optJSONObject("usageMetadata")
                val answerSb = StringBuilder()
                val thoughtsSb = StringBuilder()
                val codeBlocks = mutableListOf<ExecutedCodeBlock>()
                val sourcesMap = linkedMapOf<String, GroundedSource>()
                val searchQueriesSet = linkedSetOf<String>()
                val functionCalls = mutableListOf<FunctionCallRecord>()

                val (finishReason, avgLogprobs) = extractCandidateDetails(
                    chunkJson = json,
                    answerSb = answerSb,
                    thoughtsSb = thoughtsSb,
                    codeBlocks = codeBlocks,
                    sourcesMap = sourcesMap,
                    searchQueriesSet = searchQueriesSet,
                    functionCalls = functionCalls
                )

                val hasStructured = codeBlocks.isNotEmpty() || functionCalls.isNotEmpty()
                if (answerSb.isEmpty() && thoughtsSb.isEmpty() && !hasStructured) {
                    return Result.failure(
                        WireException("Empty model output (finishReason: $finishReason).", trace)
                    )
                }

                val modeSummary = "${describeThinkingMode(thinkingMode, config)} • Unary • ${elapsed}ms"
                val finalAnswer = when {
                    answerSb.isNotEmpty() -> answerSb.toString()
                    hasStructured -> ""
                    else -> "(See reasoning trace above)"
                }

                return Result.success(
                    ModelReply(
                        text = finalAnswer,
                        thoughts = thoughtsSb.toString().trim(),
                        codeBlocks = codeBlocks,
                        groundedSources = sourcesMap.values.toList(),
                        searchQueries = searchQueriesSet.toList(),
                        functionCalls = functionCalls,
                        usage = TokenUsageStats(
                            promptTokens = usageObj?.optInt("promptTokenCount", 0) ?: 0,
                            outputTokens = usageObj?.optInt("candidatesTokenCount", 0) ?: 0,
                            thoughtsTokens = usageObj?.optInt("thoughtsTokenCount", 0) ?: 0,
                            totalTokens = usageObj?.optInt("totalTokenCount", 0) ?: 0,
                            avgLogprobs = avgLogprobs
                        ),
                        wireTrace = trace,
                        resolvedModel = model,
                        modeSummary = modeSummary,
                        finishReason = finishReason
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive || call.isCanceled()) {
                throw CancellationException("Request cancelled", e)
            }
            return Result.failure(e)
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun executeOpenAiCompatible(
        model: String,
        history: List<ChatMessage>,
        config: AppConfig,
        onStreamUpdate: (suspend (StreamSnapshot) -> Unit)?
    ): Result<ModelReply> {
        val rawPath = if (config.baseUrl.trimEnd('/').endsWith("/v1")) {
            "/chat/completions"
        } else {
            "/v1/chat/completions"
        }
        val (fullUrl, sanitizedUrl, headers) = buildEndpointAndHeaders(config, rawPath)

        val root = JSONObject()
        root.put("model", model)
        root.put("stream", config.streamSse)

        val msgsArr = JSONArray()
        val sysText = config.effectiveSystemInstruction()
        if (sysText.isNotBlank()) {
            msgsArr.put(JSONObject().put("role", "system").put("content", sysText))
        }
        for (msg in history) {
            if (msg.isError || msg.excludeFromHistory || msg.isStreaming) continue
            val mappedRole = if (msg.role == "model") "assistant" else "user"
            if (msg.attachments.isEmpty()) {
                msgsArr.put(JSONObject().put("role", mappedRole).put("content", msg.text))
            } else {
                val contentParts = JSONArray()
                for (att in msg.attachments) {
                    if (att.mimeType.startsWith("image/") && att.base64Data.isNotBlank()) {
                        contentParts.put(
                            JSONObject()
                                .put("type", "image_url")
                                .put("image_url", JSONObject().put("url", "data:${att.mimeType};base64,${att.base64Data}"))
                        )
                    } else if (att.plainTextPreview.isNotBlank()) {
                        contentParts.put(
                            JSONObject()
                                .put("type", "text")
                                .put("text", "=== File: ${att.displayName} ===\n${att.plainTextPreview}")
                        )
                    }
                }
                if (msg.text.isNotBlank()) {
                    contentParts.put(JSONObject().put("type", "text").put("text", msg.text))
                }
                msgsArr.put(JSONObject().put("role", mappedRole).put("content", contentParts))
            }
        }
        root.put("messages", msgsArr)

        config.temperature.trim().toDoubleOrNull()?.let { root.put("temperature", it) }
        config.topP.trim().toDoubleOrNull()?.let { root.put("top_p", it) }
        config.maxOutputTokens.trim().toIntOrNull()?.let { root.put("max_tokens", it) }
        config.seed.trim().toIntOrNull()?.let { root.put("seed", it) }
        config.presencePenalty.trim().toDoubleOrNull()?.let { root.put("presence_penalty", it) }
        config.frequencyPenalty.trim().toDoubleOrNull()?.let { root.put("frequency_penalty", it) }

        val stops = config.stopSequencesRaw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (stops.isNotEmpty()) {
            val stopArr = JSONArray()
            for (s in stops) stopArr.put(s)
            root.put("stop", stopArr)
        }

        if (config.rawJsonOverride.isNotBlank()) {
            val patchObj = JSONObject(config.rawJsonOverride.trim())
            val iter = patchObj.keys()
            while (iter.hasNext()) {
                val k = iter.next()
                root.put(k, patchObj.get(k))
            }
        }

        val prettyReq = root.toString(2)
        val reqBody = root.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val reqBuilder = Request.Builder().url(fullUrl).post(reqBody)
        if (config.streamSse) {
            reqBuilder.header("Accept", "text/event-stream")
        }
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }

        val call = clientFor(config).newCall(reqBuilder.build())
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        val t0 = SystemClock.elapsedRealtime()
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body?.string().orEmpty()
                    val trace = WireTrace(
                        method = "POST",
                        sanitizedUrl = sanitizedUrl,
                        requestHeadersSummary = summarizeHeaders(headers),
                        requestJson = prettyReq,
                        httpStatus = response.code,
                        elapsedMs = SystemClock.elapsedRealtime() - t0,
                        sseFrameCount = 0,
                        rawResponsePreview = errBody.take(16_000)
                    )
                    lastWireTrace = trace
                    return Result.failure(WireException("HTTP ${response.code}: $errBody", trace))
                }

                if (!config.streamSse) {
                    val elapsed = SystemClock.elapsedRealtime() - t0
                    val rawBody = response.body?.string().orEmpty()
                    val trace = WireTrace(
                        method = "POST",
                        sanitizedUrl = sanitizedUrl,
                        requestHeadersSummary = summarizeHeaders(headers),
                        requestJson = prettyReq,
                        httpStatus = response.code,
                        elapsedMs = elapsed,
                        sseFrameCount = 0,
                        rawResponsePreview = rawBody.take(16_000)
                    )
                    lastWireTrace = trace

                    val json = JSONObject(rawBody)
                    val choices = json.optJSONArray("choices")
                    if (choices == null || choices.length() == 0) {
                        return Result.failure(WireException("No choices returned in OpenAI payload.", trace))
                    }
                    val first = choices.getJSONObject(0)
                    val messageObj = first.optJSONObject("message")
                    val content = messageObj?.optString("content", "").orEmpty()
                    val reasoning = messageObj?.optString("reasoning_content", "")
                        ?.ifEmpty { messageObj.optString("reasoning", "") }.orEmpty()
                    val finishReason = first.optString("finish_reason", "")
                    val usageObj = json.optJSONObject("usage")

                    return Result.success(
                        ModelReply(
                            text = content.ifEmpty { "(Empty content)" },
                            thoughts = reasoning,
                            codeBlocks = emptyList(),
                            groundedSources = emptyList(),
                            searchQueries = emptyList(),
                            functionCalls = emptyList(),
                            usage = TokenUsageStats(
                                promptTokens = usageObj?.optInt("prompt_tokens", 0) ?: 0,
                                outputTokens = usageObj?.optInt("completion_tokens", 0) ?: 0,
                                totalTokens = usageObj?.optInt("total_tokens", 0) ?: 0
                            ),
                            wireTrace = trace,
                            resolvedModel = model,
                            modeSummary = "OpenAI-Compat • Unary • ${elapsed}ms",
                            finishReason = finishReason
                        )
                    )
                }

                val responseBody = response.body
                    ?: return Result.failure(RuntimeException("Empty SSE body."))

                val answerSb = StringBuilder()
                val thoughtsSb = StringBuilder()
                var finishReason = ""
                var sseFrames = 0
                val rawSample = StringBuilder()
                var lastEmitMs = 0L

                BufferedReader(
                    InputStreamReader(responseBody.byteStream(), StandardCharsets.UTF_8)
                ).use { reader ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data.isEmpty()) continue
                        if (data == "[DONE]") break

                        sseFrames++
                        if (rawSample.length < 12_000) {
                            rawSample.append(data).append("\n")
                        }
                        val chunk = JSONObject(data)
                        val choices = chunk.optJSONArray("choices")
                        if (choices != null && choices.length() > 0) {
                            val c0 = choices.getJSONObject(0)
                            val fr = c0.optString("finish_reason", "")
                            if (fr.isNotBlank() && fr != "null") finishReason = fr
                            val delta = c0.optJSONObject("delta")
                            if (delta != null) {
                                val r = delta.optString("reasoning_content", "")
                                    .ifEmpty { delta.optString("reasoning", "") }
                                if (r.isNotEmpty() && r != "null") thoughtsSb.append(r)
                                val piece = delta.optString("content", "")
                                if (piece.isNotEmpty() && piece != "null") answerSb.append(piece)
                            }
                        }

                        val now = SystemClock.elapsedRealtime()
                        if (onStreamUpdate != null && now - lastEmitMs >= 35L) {
                            lastEmitMs = now
                            val snap = StreamSnapshot(
                                text = answerSb.toString(),
                                thoughts = thoughtsSb.toString(),
                                thoughtsTokens = 0,
                                codeBlocks = emptyList(),
                                groundedSources = emptyList(),
                                searchQueries = emptyList(),
                                functionCalls = emptyList(),
                                resolvedModel = model,
                                modeSummary = "OpenAI-Compat • SSE"
                            )
                            withContext(Dispatchers.Main) {
                                onStreamUpdate(snap)
                            }
                        }
                    }
                }

                val elapsed = SystemClock.elapsedRealtime() - t0
                val trace = WireTrace(
                    method = "POST",
                    sanitizedUrl = sanitizedUrl,
                    requestHeadersSummary = summarizeHeaders(headers),
                    requestJson = prettyReq,
                    httpStatus = response.code,
                    elapsedMs = elapsed,
                    sseFrameCount = sseFrames,
                    rawResponsePreview = rawSample.toString()
                )
                lastWireTrace = trace

                return Result.success(
                    ModelReply(
                        text = answerSb.toString().ifEmpty { "(Empty stream output)" },
                        thoughts = thoughtsSb.toString().trim(),
                        codeBlocks = emptyList(),
                        groundedSources = emptyList(),
                        searchQueries = emptyList(),
                        functionCalls = emptyList(),
                        usage = TokenUsageStats(),
                        wireTrace = trace,
                        resolvedModel = model,
                        modeSummary = "OpenAI-Compat • SSE • ${elapsed}ms",
                        finishReason = finishReason
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive || call.isCanceled()) {
                throw CancellationException("Stream cancelled", e)
            }
            return Result.failure(e)
        } finally {
            cancelHandle?.dispose()
        }
    }
}
