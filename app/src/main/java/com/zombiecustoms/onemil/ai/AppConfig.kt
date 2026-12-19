package com.zombiecustoms.onemil.ai

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

const val APP_DISPLAY_NAME = "1MilZombieCustomsAI"
const val DEFAULT_AI_NAME = "Zombi"

enum class EngineLeverPreset(
    val title: String,
    val subtitle: String
) {
    GEMINI_FREE_ROTATOR(
        "Gemini Free Quota-Hopper (Recommended)",
        "Starts on gemini-3.8-flash & auto-hops 4-hydrogen / 3.6-flash / 3.5-flash-lite on 429 or 404"
    ),
    GEMINI_FLASH_LITE_MAX(
        "Gemini 3.5 Flash-Lite (Max Daily Requests)",
        "Highest free daily request headroom + low token burn"
    ),
    GEMINI_4_HYDROGEN_FREE(
        "Gemini 4 Hydrogen (Free Gemini 4)",
        "Free-tier Gemini 4 model with automatic Flash / Flash-Lite failover"
    ),
    OPENROUTER_FREE_MULTI(
        "OpenRouter Free Multi-AI (:free Router)",
        "Auto-routes across free non-Google models via openrouter/free"
    ),
    GEMINI_4_ULTRA_PAID(
        "Gemini 4 Carbon / Argon (Paid Billing Key)",
        "Flagship paid-tier Gemini 4 Carbon with High reasoning"
    ),
    LOCAL_PC_UNLIMITED(
        "Local PC Server (Ollama / LM Studio — Zero Cloud Quota)",
        "No API key or cloud token limits over local Wi-Fi"
    );

    fun applyTo(current: AppConfig, localBaseUrlOverride: String? = null): AppConfig {
        return when (this) {
            GEMINI_FREE_ROTATOR -> current.copy(
                enginePreset = name,
                protocol = ApiProtocol.GEMINI_REST,
                baseUrl = "https://generativelanguage.googleapis.com",
                apiVersion = "v1beta",
                authMode = AuthMode.QUERY_KEY,
                model = "gemini-3.8-flash",
                quotaHopperEnabled = true,
                autoFallbackRetries = true,
                autoRetryModelFallback = true,
                smartAutoThinking = true,
                thinkingStyle = ThinkingConfigStyle.LEVEL,
                thinkingLevel = ThinkingLevel.MEDIUM
            )
            GEMINI_FLASH_LITE_MAX -> current.copy(
                enginePreset = name,
                protocol = ApiProtocol.GEMINI_REST,
                baseUrl = "https://generativelanguage.googleapis.com",
                apiVersion = "v1beta",
                authMode = AuthMode.QUERY_KEY,
                model = "gemini-3.5-flash-lite",
                quotaHopperEnabled = true,
                autoFallbackRetries = true,
                autoRetryModelFallback = true,
                smartAutoThinking = true,
                thinkingStyle = ThinkingConfigStyle.LEVEL,
                thinkingLevel = ThinkingLevel.LOW
            )
            GEMINI_4_HYDROGEN_FREE -> current.copy(
                enginePreset = name,
                protocol = ApiProtocol.GEMINI_REST,
                baseUrl = "https://generativelanguage.googleapis.com",
                apiVersion = "v1beta",
                authMode = AuthMode.QUERY_KEY,
                model = "gemini-4-hydrogen",
                quotaHopperEnabled = true,
                autoFallbackRetries = true,
                autoRetryModelFallback = true,
                smartAutoThinking = true,
                thinkingStyle = ThinkingConfigStyle.LEVEL,
                thinkingLevel = ThinkingLevel.MEDIUM
            )
            OPENROUTER_FREE_MULTI -> current.copy(
                enginePreset = name,
                protocol = ApiProtocol.OPENAI_COMPAT,
                baseUrl = "https://openrouter.ai/api/v1",
                authMode = AuthMode.BEARER_HEADER,
                model = "openrouter/free",
                quotaHopperEnabled = true,
                autoFallbackRetries = true,
                autoRetryModelFallback = true
            )
            GEMINI_4_ULTRA_PAID -> current.copy(
                enginePreset = name,
                protocol = ApiProtocol.GEMINI_REST,
                baseUrl = "https://generativelanguage.googleapis.com",
                apiVersion = "v1beta",
                authMode = AuthMode.QUERY_KEY,
                model = "gemini-4-carbon",
                quotaHopperEnabled = true,
                autoFallbackRetries = true,
                autoRetryModelFallback = true,
                thinkingStyle = ThinkingConfigStyle.LEVEL,
                thinkingLevel = ThinkingLevel.HIGH
            )
            LOCAL_PC_UNLIMITED -> current.copy(
                enginePreset = name,
                protocol = ApiProtocol.OPENAI_COMPAT,
                baseUrl = localBaseUrlOverride?.takeIf { it.isNotBlank() }
                    ?: if (current.baseUrl.startsWith("http://")) current.baseUrl else "http://192.168.1.100:11434/v1",
                authMode = AuthMode.NONE,
                model = if (current.protocol == ApiProtocol.OPENAI_COMPAT && !current.baseUrl.contains("openrouter")) {
                    current.model.ifBlank { "llama3.3" }
                } else {
                    "llama3.3"
                },
                quotaHopperEnabled = true
            )
        }
    }

    companion object {
        fun fromName(name: String?): EngineLeverPreset =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: GEMINI_FREE_ROTATOR
    }
}

enum class ApiProtocol(val label: String) {
    GEMINI_REST("Gemini REST"),
    OPENAI_COMPAT("OpenAI-Compatible");

    companion object {
        fun fromName(name: String?): ApiProtocol =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: GEMINI_REST
    }
}

enum class AuthMode(val label: String) {
    QUERY_KEY("Query (?key=)"),
    X_GOOG_HEADER("Header (x-goog-api-key)"),
    BEARER_HEADER("Bearer Token"),
    NONE("No Auth Header");

    companion object {
        fun fromName(name: String?): AuthMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: QUERY_KEY
    }
}

enum class ThinkingLevel(val apiValue: String, val fallbackBudget: Int, val label: String) {
    OFF("OFF", 0, "Off"),
    LOW("LOW", 2048, "Low"),
    MEDIUM("MEDIUM", 8192, "Medium"),
    HIGH("HIGH", 24576, "High");

    companion object {
        fun fromName(name: String?): ThinkingLevel =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: HIGH
    }
}

enum class ThinkingConfigStyle(val label: String) {
    LEVEL("thinkingLevel"),
    BUDGET("thinkingBudget"),
    OMIT("Omit (Model Default)");

    companion object {
        fun fromName(name: String?): ThinkingConfigStyle =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: LEVEL
    }
}

object VeracityContract {
    const val DIRECTIVE_TEXT =
        "STRICT VERACITY, ZERO-HALLUCINATION & NO-SIMULATION DIRECTIVE:\n" +
        "1. Rely exclusively on verifiable facts, enabled search/URL grounding results, executed code outputs, or data explicitly supplied by the user.\n" +
        "2. Never fabricate citations, URLs, API signatures, version numbers, quotes, statistics, or empirical findings.\n" +
        "3. Never simulate tool executions, terminal outputs, database mutations, or external system actions as though they actually ran.\n" +
        "4. When any detail cannot be verified from available evidence or tools, state explicitly what is unverified rather than guessing."
}

val ALL_HARM_CATEGORIES = listOf(
    "HARM_CATEGORY_HARASSMENT",
    "HARM_CATEGORY_HATE_SPEECH",
    "HARM_CATEGORY_SEXUALLY_EXPLICIT",
    "HARM_CATEGORY_DANGEROUS_CONTENT",
    "HARM_CATEGORY_CIVIC_INTEGRITY"
)

val SAFETY_THRESHOLDS = listOf(
    "OFF",
    "BLOCK_NONE",
    "BLOCK_ONLY_HIGH",
    "BLOCK_MEDIUM_AND_ABOVE",
    "BLOCK_LOW_AND_ABOVE",
    "OMIT"
)

val FREE_GEMINI_FAILOVER_CHAIN = listOf(
    "gemini-3.8-flash",
    "gemini-4-hydrogen",
    "gemini-3.6-flash",
    "gemini-3.5-flash-lite",
    "gemini-3.1-flash-lite"
)

data class AppConfig(
    // AI Identity (Zombi inside 1MilZombieCustomsAI)
    val aiName: String = DEFAULT_AI_NAME,
    val injectAiIdentity: Boolean = true,

    // Active Master Lever Preset
    val enginePreset: String = EngineLeverPreset.GEMINI_FREE_ROTATOR.name,
    val quotaHopperEnabled: Boolean = true,

    // Endpoint & Auth
    val protocol: ApiProtocol = ApiProtocol.GEMINI_REST,
    val baseUrl: String = "https://generativelanguage.googleapis.com",
    val apiVersion: String = "v1beta",
    val authMode: AuthMode = AuthMode.QUERY_KEY,
    val apiKey: String = "",
    val customHeadersJson: String = "",
    val connectTimeoutSec: Int = 60,
    val readTimeoutSec: Int = 240,
    val writeTimeoutSec: Int = 60,

    // Model & Transport (Defaults to free-tier gemini-3.8-flash so free keys work immediately!)
    val model: String = "gemini-3.8-flash",
    val streamSse: Boolean = true,
    val autoFallbackRetries: Boolean = true,

    // Thinking / Reasoning
    val thinkingStyle: ThinkingConfigStyle = ThinkingConfigStyle.LEVEL,
    val thinkingLevel: ThinkingLevel = ThinkingLevel.MEDIUM,
    val customThinkingBudget: String = "",
    val includeThoughts: Boolean = true,

    // Generation Config (blank strings = omit field from JSON so nothing is artificially capped)
    val temperature: String = "1.0",
    val topP: String = "",
    val topK: String = "",
    val maxOutputTokens: String = "",
    val candidateCount: String = "",
    val seed: String = "",
    val presencePenalty: String = "",
    val frequencyPenalty: String = "",
    val stopSequencesRaw: String = "",
    val responseMimeType: String = "",
    val responseSchemaJson: String = "",
    val responseLogprobs: Boolean = false,
    val logprobsCount: String = "",

    // Veracity / Anti-Hallucination & Grounding Tools
    val strictVeracityMode: Boolean = false,
    val enableGoogleSearch: Boolean = false,
    val enableCodeExecution: Boolean = false,
    val enableUrlContext: Boolean = false,
    val toolCallingMode: String = "",
    val customToolsJson: String = "",

    // Safety & Instructions & Raw Root Patch
    val globalSafetyMode: String = "OFF",
    val perCategorySafety: Map<String, String> = ALL_HARM_CATEGORIES.associateWith { "OFF" },
    val systemInstruction: String = "",
    val rawJsonOverride: String = "",
    val anthropicKey: String = "",
    val localBridgeUrl: String = "http://127.0.0.1:8765/exec",
    val bridgeAuthToken: String = "",
    val unfilteredDirectStyle: Boolean = true,
    val noLimitsMode: Boolean = true,
    val noGuardsMode: Boolean = true,
    val autoRetryModelFallback: Boolean = true,
    val selfLearningMemory: Boolean = true,
    val autoLockTimeoutMins: Int = 0,
    val discreetScreenShield: Boolean = true,
    val smartAutoThinking: Boolean = true,
    val outboundSecretDlp: Boolean = true,
    val showTechnicalTelemetry: Boolean = false
) {
    fun resolvedAiDisplayName(): String = aiName.trim().ifEmpty { DEFAULT_AI_NAME }

    fun identityDirective(): String {
        val cleanName = aiName.trim()
        if (!injectAiIdentity || cleanName.isEmpty()) return ""
        return "You are $cleanName, the AI integrated into $APP_DISPLAY_NAME. Identify yourself as $cleanName when asked."
    }

    fun withSmartKeyAutoRouting(newRawKey: String): AppConfig {
        val trimmed = newRawKey.trim()
        return when {
            trimmed.startsWith("sk-or-") -> {
                EngineLeverPreset.OPENROUTER_FREE_MULTI.applyTo(this).copy(apiKey = trimmed)
            }
            trimmed.startsWith("AIza") && protocol == ApiProtocol.OPENAI_COMPAT -> {
                EngineLeverPreset.GEMINI_FREE_ROTATOR.applyTo(this).copy(apiKey = trimmed)
            }
            else -> copy(apiKey = trimmed)
        }
    }

    fun effectiveSystemInstruction(): String {
        val sections = mutableListOf<String>()
        val idLine = identityDirective()
        if (idLine.isNotBlank()) {
            sections.add(idLine)
        }
        if (unfilteredDirectStyle) {
            sections.add("Direct output mode: zero filler, preambles, or hedging.")
        }
        if (strictVeracityMode) {
            sections.add(VeracityContract.DIRECTIVE_TEXT)
        }
        if (systemInstruction.isNotBlank()) {
            sections.add(systemInstruction.trim())
        }
        sections.add(SystemArchitectureRouter.buildSystemContract(this))
        return sections.joinToString("\n\n")
    }

    fun toExportJson(includeSecrets: Boolean): String {
        val obj = JSONObject()
        obj.put("aiName", aiName)
        obj.put("injectAiIdentity", injectAiIdentity)
        obj.put("enginePreset", enginePreset)
        obj.put("quotaHopperEnabled", quotaHopperEnabled)
        obj.put("protocol", protocol.name)
        obj.put("baseUrl", baseUrl)
        obj.put("apiVersion", apiVersion)
        obj.put("authMode", authMode.name)
        if (includeSecrets) {
            obj.put("apiKey", apiKey)
            obj.put("customHeadersJson", customHeadersJson)
        }
        obj.put("connectTimeoutSec", connectTimeoutSec)
        obj.put("readTimeoutSec", readTimeoutSec)
        obj.put("writeTimeoutSec", writeTimeoutSec)
        obj.put("model", model)
        obj.put("streamSse", streamSse)
        obj.put("autoFallbackRetries", autoFallbackRetries)
        obj.put("thinkingStyle", thinkingStyle.name)
        obj.put("thinkingLevel", thinkingLevel.name)
        obj.put("customThinkingBudget", customThinkingBudget)
        obj.put("includeThoughts", includeThoughts)
        obj.put("temperature", temperature)
        obj.put("topP", topP)
        obj.put("topK", topK)
        obj.put("maxOutputTokens", maxOutputTokens)
        obj.put("candidateCount", candidateCount)
        obj.put("seed", seed)
        obj.put("presencePenalty", presencePenalty)
        obj.put("frequencyPenalty", frequencyPenalty)
        obj.put("stopSequencesRaw", stopSequencesRaw)
        obj.put("responseMimeType", responseMimeType)
        obj.put("responseSchemaJson", responseSchemaJson)
        obj.put("responseLogprobs", responseLogprobs)
        obj.put("logprobsCount", logprobsCount)
        obj.put("strictVeracityMode", strictVeracityMode)
        obj.put("enableGoogleSearch", enableGoogleSearch)
        obj.put("enableCodeExecution", enableCodeExecution)
        obj.put("enableUrlContext", enableUrlContext)
        obj.put("toolCallingMode", toolCallingMode)
        obj.put("customToolsJson", customToolsJson)
        obj.put("globalSafetyMode", globalSafetyMode)

        val safetyObj = JSONObject()
        for ((cat, thresh) in perCategorySafety) {
            safetyObj.put(cat, thresh)
        }
        obj.put("perCategorySafety", safetyObj)
        obj.put("systemInstruction", systemInstruction)
        obj.put("rawJsonOverride", rawJsonOverride)
        if (includeSecrets) {
            obj.put("anthropicKey", anthropicKey)
            obj.put("bridgeAuthToken", bridgeAuthToken)
        }
        obj.put("localBridgeUrl", localBridgeUrl)
        obj.put("unfilteredDirectStyle", unfilteredDirectStyle)
        obj.put("noLimitsMode", noLimitsMode)
        obj.put("noGuardsMode", noGuardsMode)
        obj.put("autoRetryModelFallback", autoRetryModelFallback)
        obj.put("selfLearningMemory", selfLearningMemory)
        obj.put("autoLockTimeoutMins", autoLockTimeoutMins)
        obj.put("discreetScreenShield", discreetScreenShield)
        obj.put("smartAutoThinking", smartAutoThinking)
        obj.put("outboundSecretDlp", outboundSecretDlp)
        obj.put("showTechnicalTelemetry", showTechnicalTelemetry)
        return obj.toString(2)
    }

    companion object {
        fun generateRandomHexToken(byteLen: Int = 24): String {
            val bytes = ByteArray(byteLen)
            SecureRandom().nextBytes(bytes)
            val sb = StringBuilder(byteLen * 2)
            for (b in bytes) {
                sb.append(String.format("%02x", b))
            }
            return sb.toString()
        }

        fun fromJson(rawJson: String, fallbackApiKey: String = "", fallbackHeaders: String = ""): AppConfig {
            val obj = JSONObject(rawJson)
            val perCat = mutableMapOf<String, String>()
            val safetyObj = obj.optJSONObject("perCategorySafety")
            for (cat in ALL_HARM_CATEGORIES) {
                perCat[cat] = safetyObj?.optString(cat, "OFF") ?: "OFF"
            }
            return AppConfig(
                aiName = obj.optString("aiName", DEFAULT_AI_NAME),
                injectAiIdentity = obj.optBoolean("injectAiIdentity", true),
                enginePreset = obj.optString("enginePreset", EngineLeverPreset.GEMINI_FREE_ROTATOR.name),
                quotaHopperEnabled = obj.optBoolean("quotaHopperEnabled", true),
                protocol = ApiProtocol.fromName(obj.optString("protocol", "GEMINI_REST")),
                baseUrl = obj.optString("baseUrl", "https://generativelanguage.googleapis.com"),
                apiVersion = obj.optString("apiVersion", "v1beta"),
                authMode = AuthMode.fromName(obj.optString("authMode", "QUERY_KEY")),
                apiKey = if (obj.has("apiKey")) obj.optString("apiKey", "") else fallbackApiKey,
                customHeadersJson = if (obj.has("customHeadersJson")) obj.optString("customHeadersJson", "") else fallbackHeaders,
                connectTimeoutSec = obj.optInt("connectTimeoutSec", 60).coerceAtLeast(1),
                readTimeoutSec = obj.optInt("readTimeoutSec", 240).coerceAtLeast(1),
                writeTimeoutSec = obj.optInt("writeTimeoutSec", 60).coerceAtLeast(1),
                model = obj.optString("model", "gemini-3.8-flash"),
                streamSse = obj.optBoolean("streamSse", true),
                autoFallbackRetries = obj.optBoolean("autoFallbackRetries", true),
                thinkingStyle = ThinkingConfigStyle.fromName(obj.optString("thinkingStyle", "LEVEL")),
                thinkingLevel = ThinkingLevel.fromName(obj.optString("thinkingLevel", "MEDIUM")),
                customThinkingBudget = obj.optString("customThinkingBudget", ""),
                includeThoughts = obj.optBoolean("includeThoughts", true),
                temperature = obj.optString("temperature", "1.0"),
                topP = obj.optString("topP", ""),
                topK = obj.optString("topK", ""),
                maxOutputTokens = obj.optString("maxOutputTokens", ""),
                candidateCount = obj.optString("candidateCount", ""),
                seed = obj.optString("seed", ""),
                presencePenalty = obj.optString("presencePenalty", ""),
                frequencyPenalty = obj.optString("frequencyPenalty", ""),
                stopSequencesRaw = obj.optString("stopSequencesRaw", ""),
                responseMimeType = obj.optString("responseMimeType", ""),
                responseSchemaJson = obj.optString("responseSchemaJson", ""),
                responseLogprobs = obj.optBoolean("responseLogprobs", false),
                logprobsCount = obj.optString("logprobsCount", ""),
                strictVeracityMode = obj.optBoolean("strictVeracityMode", false),
                enableGoogleSearch = obj.optBoolean("enableGoogleSearch", false),
                enableCodeExecution = obj.optBoolean("enableCodeExecution", false),
                enableUrlContext = obj.optBoolean("enableUrlContext", false),
                toolCallingMode = obj.optString("toolCallingMode", ""),
                customToolsJson = obj.optString("customToolsJson", ""),
                globalSafetyMode = obj.optString("globalSafetyMode", "OFF"),
                perCategorySafety = perCat,
                systemInstruction = obj.optString("systemInstruction", ""),
                rawJsonOverride = obj.optString("rawJsonOverride", ""),
                anthropicKey = obj.optString("anthropicKey", ""),
                localBridgeUrl = obj.optString("localBridgeUrl", "http://127.0.0.1:8765/exec"),
                bridgeAuthToken = obj.optString("bridgeAuthToken", ""),
                unfilteredDirectStyle = obj.optBoolean("unfilteredDirectStyle", true),
                noLimitsMode = obj.optBoolean("noLimitsMode", true),
                noGuardsMode = obj.optBoolean("noGuardsMode", true),
                autoRetryModelFallback = obj.optBoolean("autoRetryModelFallback", true),
                selfLearningMemory = obj.optBoolean("selfLearningMemory", true),
                autoLockTimeoutMins = obj.optInt("autoLockTimeoutMins", 0),
                discreetScreenShield = obj.optBoolean("discreetScreenShield", true),
                smartAutoThinking = obj.optBoolean("smartAutoThinking", true),
                outboundSecretDlp = obj.optBoolean("outboundSecretDlp", true),
                showTechnicalTelemetry = obj.optBoolean("showTechnicalTelemetry", false)
            )
        }
    }
}

class ConfigStore(context: Context, private val authManager: AdminAuthManager) {
    private val pqcVault = QuantumVaultManager(context)
    val prefs: SharedPreferences =
        context.getSharedPreferences("zombi_admin_config_v75_pqc", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_CONFIG_JSON = "config_non_secret_json"
        private const val KEY_ENC_API_KEY = "enc_api_key"
        private const val KEY_ENC_HEADERS = "enc_custom_headers"
        private const val KEY_ENC_ANTHROPIC = "enc_anthropic_key"
        private const val KEY_ENC_BRIDGE_TOKEN = "enc_bridge_token"
    }

    fun load(): AppConfig {
        val apiKey = pqcVault.decryptQuantumHybrid(prefs.getString(KEY_ENC_API_KEY, "") ?: "")
        val headers = pqcVault.decryptQuantumHybrid(prefs.getString(KEY_ENC_HEADERS, "") ?: "")
        val anthropicKey = pqcVault.decryptQuantumHybrid(prefs.getString(KEY_ENC_ANTHROPIC, "") ?: "")
        var bridgeToken = pqcVault.decryptQuantumHybrid(prefs.getString(KEY_ENC_BRIDGE_TOKEN, "") ?: "")

        val rawJson = prefs.getString(KEY_CONFIG_JSON, null)
        val base = if (rawJson.isNullOrBlank()) {
            AppConfig(apiKey = apiKey, customHeadersJson = headers)
        } else {
            try {
                AppConfig.fromJson(rawJson, fallbackApiKey = apiKey, fallbackHeaders = headers)
            } catch (_: Exception) {
                AppConfig(apiKey = apiKey, customHeadersJson = headers)
            }
        }

        if (bridgeToken.isBlank() && base.bridgeAuthToken.isBlank()) {
            bridgeToken = AppConfig.generateRandomHexToken(24)
            val encBridge = pqcVault.encryptQuantumHybrid(bridgeToken)
            prefs.edit().putString(KEY_ENC_BRIDGE_TOKEN, encBridge).apply()
        }

        val resolvedModel = if (base.model == "gemini-4-carbon" &&
            base.enginePreset == EngineLeverPreset.GEMINI_FREE_ROTATOR.name
        ) {
            "gemini-3.8-flash"
        } else {
            base.model
        }

        return base.copy(
            model = resolvedModel,
            apiKey = apiKey.ifEmpty { base.apiKey },
            customHeadersJson = headers.ifEmpty { base.customHeadersJson },
            anthropicKey = anthropicKey.ifEmpty { base.anthropicKey },
            bridgeAuthToken = bridgeToken.ifEmpty { base.bridgeAuthToken }
        )
    }

    fun save(config: AppConfig) {
        val ensuredBridge = config.bridgeAuthToken.trim().ifEmpty { AppConfig.generateRandomHexToken(24) }
        val normalized = config.withSmartKeyAutoRouting(config.apiKey).copy(
            bridgeAuthToken = ensuredBridge,
            maxOutputTokens = if (config.noLimitsMode) "" else config.maxOutputTokens,
            globalSafetyMode = if (config.noGuardsMode) "OFF" else config.globalSafetyMode
        )
        val nonSecretJson = normalized.toExportJson(includeSecrets = false)
        val encKey = pqcVault.encryptQuantumHybrid(normalized.apiKey.trim())
        val encHeaders = pqcVault.encryptQuantumHybrid(normalized.customHeadersJson.trim())
        val encAnthropic = pqcVault.encryptQuantumHybrid(normalized.anthropicKey.trim())
        val encBridge = pqcVault.encryptQuantumHybrid(ensuredBridge)
        prefs.edit()
            .putString(KEY_CONFIG_JSON, nonSecretJson)
            .putString(KEY_ENC_API_KEY, encKey)
            .putString(KEY_ENC_HEADERS, encHeaders)
            .putString(KEY_ENC_ANTHROPIC, encAnthropic)
            .putString(KEY_ENC_BRIDGE_TOKEN, encBridge)
            .apply()
    }
}

object ChatHistorySerializer {
    fun exportMessages(messages: List<ChatMessage>): String {
        val arr = JSONArray()
        for (m in messages) {
            val obj = JSONObject()
            obj.put("role", m.role)
            obj.put("text", m.text)
            obj.put("thoughts", m.thoughts)
            obj.put("thoughtsTokens", m.thoughtsTokens)
            obj.put("metaBadge", m.metaBadge)
            obj.put("isError", m.isError)
            obj.put("excludeFromHistory", m.excludeFromHistory)
            arr.put(obj)
        }
        return arr.toString(2)
    }

    fun importMessages(rawJson: String, startId: Long): List<ChatMessage> {
        val arr = JSONArray(rawJson)
        val out = mutableListOf<ChatMessage>()
        var nextId = startId
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val role = obj.optString("role", "user")
            if (role != "user" && role != "model" && role != "system") continue
            out.add(
                ChatMessage(
                    id = nextId++,
                    role = if (role == "system") "user" else role,
                    text = obj.optString("text", ""),
                    thoughts = obj.optString("thoughts", ""),
                    thoughtsTokens = obj.optInt("thoughtsTokens", 0),
                    metaBadge = obj.optString("metaBadge", "imported"),
                    isError = obj.optBoolean("isError", false),
                    excludeFromHistory = obj.optBoolean("excludeFromHistory", false)
                )
            )
        }
        return out
    }
}

class SelfLearningMemoryStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("zombi_memory_v62", Context.MODE_PRIVATE)

    fun loadFacts(): List<String> {
        val raw = prefs.getString("facts_json", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.optString(i, "").trim().takeIf { it.isNotEmpty() } }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun recordTurnFacts(userText: String, assistantText: String) {
        val existing = loadFacts().toMutableList()
        val candidates = listOf(userText, assistantText)
            .flatMap { it.lines() }
            .map { it.trim() }
            .filter { line ->
                line.length in 12..220 &&
                    (line.contains(":") || line.startsWith("- ") || line.contains("build", ignoreCase = true) || line.contains("config", ignoreCase = true))
            }
        for (c in candidates.take(4)) {
            if (existing.none { it.equals(c, ignoreCase = true) }) {
                existing.add(c)
            }
        }
        val trimmed = existing.takeLast(40)
        val arr = JSONArray()
        trimmed.forEach { arr.put(it) }
        prefs.edit().putString("facts_json", arr.toString()).apply()
    }

    fun formatContextBlock(): String {
        val facts = loadFacts()
        if (facts.isEmpty()) return ""
        return "Remembered session facts:\n" + facts.takeLast(12).joinToString("\n") { "- $it" }
    }

    fun clear() {
        prefs.edit().remove("facts_json").apply()
    }
}
