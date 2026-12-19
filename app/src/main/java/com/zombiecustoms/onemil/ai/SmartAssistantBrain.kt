package com.zombiecustoms.onemil.ai

data class SmartPromptPlan(
    val sanitizedPrompt: String,
    val recommendedThinking: ThinkingLevel,
    val redactedSecretsCount: Int,
    val routingReason: String
)

object SmartAssistantBrain {
    private val credentialPatterns = listOf(
        Regex("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"),
        Regex("\\bAIza[0-9A-Za-z\\-_]{35}\\b"),
        Regex("\\bghp_[0-9A-Za-z]{36}\\b"),
        Regex("\\bgithub_pat_[0-9A-Za-z_]{50,}\\b"),
        Regex("\\bsk-ant-[0-9A-Za-z\\-_]{24,}\\b"),
        Regex("\\bAKIA[0-9A-Z]{16}\\b")
    )

    private val deepReasoningSignals = listOf(
        "architect", "refactor", "prove", "cryptograph", "deadlock", "race condition",
        "root cause", "traceback", "exception", "optimize", "security audit", "gradle",
        "coroutine", "keystore", "ml-kem", "schema", "compare"
    )

    fun analyzeAndOptimize(
        rawPrompt: String,
        baseConfig: AppConfig,
        autoRedactOutboundSecrets: Boolean = true,
        smartThinkingRouting: Boolean = true
    ): Pair<AppConfig, SmartPromptPlan> {
        var workingText = rawPrompt
        var hits = 0
        for (regex in credentialPatterns) {
            val found = regex.findAll(workingText).count()
            if (found > 0) {
                hits += found
                if (autoRedactOutboundSecrets) {
                    workingText = regex.replace(workingText, "[REDACTED_LOCAL_SECRET]")
                }
            }
        }

        val (level, reason) = if (!smartThinkingRouting) {
            baseConfig.thinkingLevel to "manual(${baseConfig.thinkingLevel.apiValue})"
        } else {
            classifyComplexity(workingText)
        }

        val tunedConfig = baseConfig.copy(thinkingLevel = level)
        return Pair(
            tunedConfig,
            SmartPromptPlan(
                sanitizedPrompt = workingText,
                recommendedThinking = level,
                redactedSecretsCount = hits,
                routingReason = reason
            )
        )
    }

    private fun classifyComplexity(prompt: String): Pair<ThinkingLevel, String> {
        val lower = prompt.lowercase()
        val lineCount = prompt.lines().size
        val hasCodeFence = "```" in prompt || lineCount >= 14
        val signalMatches = deepReasoningSignals.count { it in lower }

        return when {
            hasCodeFence || signalMatches >= 2 || prompt.length > 700 ->
                ThinkingLevel.HIGH to "smart-high(signals=$signalMatches, len=${prompt.length})"
            signalMatches == 1 || prompt.length in 180..700 ->
                ThinkingLevel.MEDIUM to "smart-medium(len=${prompt.length})"
            else ->
                ThinkingLevel.LOW to "smart-fast(len=${prompt.length})"
        }
    }
}
