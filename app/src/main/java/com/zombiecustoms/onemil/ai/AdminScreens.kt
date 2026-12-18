package com.zombiecustoms.onemil.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val presetModelChips = listOf(
    "4 Carbon" to "gemini-4-carbon",
    "4 Argon" to "gemini-4-argon",
    "4 Hydrogen Thinking" to "gemini-4-hydrogen-thinking",
    "2.5 Pro" to "gemini-2.5-pro",
    "2.5 Flash" to "gemini-2.5-flash"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminGateScreen(
    authManager: AdminAuthManager,
    onAuthenticated: () -> Unit,
    onCancelIfOptional: (() -> Unit)? = null
) {
    val isProvisioned = remember { mutableStateOf(authManager.isProvisioned()) }
    var username by remember {
        mutableStateOf(if (isProvisioned.value) authManager.getAdminUsername() else "admin")
    }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var requireOnLaunch by remember { mutableStateOf(true) }
    var showPassword by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF090C0E))
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .background(Color(0xFF12181B), RoundedCornerShape(16.dp))
                .padding(22.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = APP_DISPLAY_NAME,
                style = MaterialTheme.typography.labelLarge,
                color = Color(0xFF39FF88),
                fontWeight = FontWeight.Bold
            )

            Text(
                text = if (isProvisioned.value) "ZOMBI ADMIN / DEV LOGIN" else "PROVISION ZOMBI ADMIN / DEV ROOT",
                style = MaterialTheme.typography.titleMedium,
                color = Color(0xFFE6F4EC),
                fontWeight = FontWeight.Bold
            )

            Text(
                text = if (isProvisioned.value) {
                    "Authenticate with your local PBKDF2-HMAC-SHA256 Admin credentials to unlock Zombi and full API, safety, grounding, and raw wire controls."
                } else {
                    "Create local Admin / Developer credentials for 1MilZombieCustomsAI. Passwords are hashed with PBKDF2-HMAC-SHA256 (120,000 rounds + 16-byte SecureRandom salt), and API secrets are encrypted via AndroidKeyStore AES-256-GCM."
                },
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF9AA8A1)
            )

            OutlinedTextField(
                value = username,
                onValueChange = {
                    username = it
                    errorMessage = ""
                },
                label = { Text("Admin Username") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = password,
                onValueChange = {
                    password = it
                    errorMessage = ""
                },
                label = { Text("Admin Password") },
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                trailingIcon = {
                    TextButton(onClick = { showPassword = !showPassword }) {
                        Text(if (showPassword) "Hide" else "Show")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            if (!isProvisioned.value) {
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = {
                        confirmPassword = it
                        errorMessage = ""
                    },
                    label = { Text("Confirm Password") },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Require Admin Login at App Launch",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFD5E5DC)
                    )
                    Switch(
                        checked = requireOnLaunch,
                        onCheckedChange = { requireOnLaunch = it }
                    )
                }
            }

            if (errorMessage.isNotEmpty()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFFF8A80)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
            ) {
                if (onCancelIfOptional != null) {
                    OutlinedButton(onClick = onCancelIfOptional) {
                        Text("Cancel")
                    }
                }

                Button(
                    onClick = {
                        if (!isProvisioned.value) {
                            if (password != confirmPassword) {
                                errorMessage = "Passwords do not match."
                                return@Button
                            }
                            when (val res = authManager.provisionAdmin(username, password, requireOnLaunch)) {
                                is AuthResult.Success -> {
                                    isProvisioned.value = true
                                    onAuthenticated()
                                }
                                is AuthResult.Failure -> errorMessage = res.reason
                            }
                        } else {
                            when (val res = authManager.verifyLogin(username, password)) {
                                is AuthResult.Success -> onAuthenticated()
                                is AuthResult.Failure -> errorMessage = res.reason
                            }
                        }
                    }
                ) {
                    Text(if (isProvisioned.value) "Unlock Zombi Admin" else "Provision & Unlock")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminControlCenterDialog(
    initialConfig: AppConfig,
    authManager: AdminAuthManager,
    client: GeminiClient,
    messages: List<ChatMessage>,
    onSaveConfig: (AppConfig) -> Unit,
    onInjectTurn: (role: String, text: String) -> Unit,
    onReplaceMessages: (List<ChatMessage>) -> Unit,
    onLockSession: () -> Unit,
    onWipeAll: () -> Unit,
    onOpenWireInspector: (WireTrace) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var draft by remember { mutableStateOf(initialConfig) }
    var activeTab by remember { mutableIntStateOf(0) }
    var validationBanner by remember { mutableStateOf("") }

    var showApiKey by remember { mutableStateOf(false) }
    var fetchedModels by remember { mutableStateOf(listOf<RemoteModelInfo>()) }
    var isFetchingModels by remember { mutableStateOf(false) }
    var fetchStatus by remember { mutableStateOf("") }

    // Turn injection state
    var injectRole by remember { mutableStateOf("user") }
    var injectText by remember { mutableStateOf("") }

    // Config & Chat JSON import/export buffer
    var jsonTransferBuffer by remember { mutableStateOf("") }
    var includeSecretsOnExport by remember { mutableStateOf(false) }

    // Credential rotation state
    var currentPwd by remember { mutableStateOf("") }
    var newAdminUser by remember { mutableStateOf(authManager.getAdminUsername()) }
    var newAdminPwd by remember { mutableStateOf("") }
    var securityStatus by remember { mutableStateOf("") }
    var requireOnLaunch by remember { mutableStateOf(authManager.isLoginRequiredOnLaunch()) }
    var autoLockMinutes by remember { mutableIntStateOf(authManager.getAutoLockMinutes()) }
    var enforceCooldown by remember { mutableStateOf(authManager.isCooldownEnforced()) }
    var confirmWipeStep by remember { mutableStateOf(false) }

    fun validateDraftJsonFields(cfg: AppConfig): String? {
        if (cfg.baseUrl.trim().isEmpty()) return "Base URL cannot be empty."
        if (cfg.model.trim().isEmpty()) return "Model ID cannot be empty."
        if (cfg.customHeadersJson.isNotBlank()) {
            try {
                JSONObject(cfg.customHeadersJson.trim())
            } catch (e: Exception) {
                return "Custom Headers JSON error: ${e.message}"
            }
        }
        if (cfg.responseSchemaJson.isNotBlank()) {
            try {
                JSONObject(cfg.responseSchemaJson.trim())
            } catch (e: Exception) {
                return "Response Schema JSON error: ${e.message}"
            }
        }
        if (cfg.customToolsJson.isNotBlank()) {
            try {
                val t = cfg.customToolsJson.trim()
                if (t.startsWith("[")) JSONArray(t) else JSONObject(t)
            } catch (e: Exception) {
                return "Custom Tools JSON error: ${e.message}"
            }
        }
        if (cfg.rawJsonOverride.isNotBlank()) {
            try {
                JSONObject(cfg.rawJsonOverride.trim())
            } catch (e: Exception) {
                return "Raw Root JSON Override error: ${e.message}"
            }
        }
        return null
    }

    val tabTitles = listOf(
        "Endpoint & Auth",
        "Gen & Thinking",
        "Veracity & Tools",
        "Zombi & Safety",
        "Wire & Security"
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0A0D10)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF12191D))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "$APP_DISPLAY_NAME • ${draft.resolvedAiDisplayName()} Console",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFFE6F4EC),
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Root: '${authManager.getAdminUsername()}' • Keystore AES-256-GCM",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF39FF88)
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onDismiss) {
                            Text("Close")
                        }
                        Button(
                            onClick = {
                                val err = validateDraftJsonFields(draft)
                                if (err != null) {
                                    validationBanner = err
                                } else {
                                    validationBanner = ""
                                    onSaveConfig(draft)
                                    onDismiss()
                                }
                            }
                        ) {
                            Text("Apply")
                        }
                    }
                }

                if (validationBanner.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF5A1D25))
                            .padding(10.dp)
                    ) {
                        Text(
                            text = validationBanner,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFFD7D7)
                        )
                    }
                }

                ScrollableTabRow(
                    selectedTabIndex = activeTab,
                    edgePadding = 8.dp,
                    containerColor = Color(0xFF0F1418),
                    contentColor = Color(0xFF39FF88)
                ) {
                    tabTitles.forEachIndexed { idx, title ->
                        Tab(
                            selected = activeTab == idx,
                            onClick = { activeTab = idx },
                            text = { Text(title, maxLines = 1) }
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (activeTab) {
                        0 -> {
                            SectionHeader("API Protocol & Host")
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                for (proto in ApiProtocol.entries) {
                                    FilterChip(
                                        selected = draft.protocol == proto,
                                        onClick = { draft = draft.copy(protocol = proto) },
                                        label = { Text(proto.label) }
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = draft.baseUrl,
                                onValueChange = { draft = draft.copy(baseUrl = it) },
                                label = { Text("Base URL (Gemini, Vertex Proxy, Ollama, vLLM, etc.)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            if (draft.protocol == ApiProtocol.GEMINI_REST) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.horizontalScroll(rememberScrollState())
                                ) {
                                    Text("API Version:", style = MaterialTheme.typography.labelMedium)
                                    for (ver in listOf("v1beta", "v1alpha", "v1")) {
                                        FilterChip(
                                            selected = draft.apiVersion.equals(ver, ignoreCase = true),
                                            onClick = { draft = draft.copy(apiVersion = ver) },
                                            label = { Text(ver) }
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = draft.apiVersion,
                                    onValueChange = { draft = draft.copy(apiVersion = it) },
                                    label = { Text("Custom API Version Segment") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Authentication & Custom Headers")

                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                for (am in AuthMode.entries) {
                                    FilterChip(
                                        selected = draft.authMode == am,
                                        onClick = { draft = draft.copy(authMode = am) },
                                        label = { Text(am.label) }
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = draft.apiKey,
                                onValueChange = { draft = draft.copy(apiKey = it) },
                                label = { Text("API Key / Bearer Token (AES-256-GCM Encrypted)") },
                                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                                singleLine = true,
                                trailingIcon = {
                                    TextButton(onClick = { showApiKey = !showApiKey }) {
                                        Text(if (showApiKey) "Hide" else "Show")
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )

                            OutlinedTextField(
                                value = draft.customHeadersJson,
                                onValueChange = { draft = draft.copy(customHeadersJson = it) },
                                label = { Text("Custom HTTP Headers JSON Object (optional)") },
                                placeholder = { Text("{\"X-Custom-Header\": \"value\"}") },
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = draft.connectTimeoutSec.toString(),
                                    onValueChange = { v ->
                                        v.filter { it.isDigit() }.toIntOrNull()?.let {
                                            draft = draft.copy(connectTimeoutSec = it)
                                        }
                                    },
                                    label = { Text("Connect (s)") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = draft.readTimeoutSec.toString(),
                                    onValueChange = { v ->
                                        v.filter { it.isDigit() }.toIntOrNull()?.let {
                                            draft = draft.copy(readTimeoutSec = it)
                                        }
                                    },
                                    label = { Text("Read (s)") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = draft.writeTimeoutSec.toString(),
                                    onValueChange = { v ->
                                        v.filter { it.isDigit() }.toIntOrNull()?.let {
                                            draft = draft.copy(writeTimeoutSec = it)
                                        }
                                    },
                                    label = { Text("Write (s)") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Zombi Backing Model & Live Discovery")

                            OutlinedTextField(
                                value = draft.model,
                                onValueChange = { draft = draft.copy(model = it) },
                                label = { Text("Arbitrary Model ID Slug Backing Zombi") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                for ((label, slug) in presetModelChips) {
                                    FilterChip(
                                        selected = draft.model.equals(slug, ignoreCase = true),
                                        onClick = { draft = draft.copy(model = slug) },
                                        label = { Text(label) }
                                    )
                                }
                            }

                            OutlinedButton(
                                enabled = !isFetchingModels,
                                onClick = {
                                    isFetchingModels = true
                                    fetchStatus = "Querying models endpoint..."
                                    scope.launch {
                                        val res = client.listAvailableModels(draft)
                                        isFetchingModels = false
                                        res.fold(
                                            onSuccess = { list ->
                                                fetchedModels = list
                                                fetchStatus = "Discovered ${list.size} models (tap any chip below to select):"
                                            },
                                            onFailure = { err ->
                                                fetchStatus = err.message ?: "Model discovery failed."
                                            }
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (isFetchingModels) "Querying Endpoint..." else "Fetch Live Models From Configured Endpoint")
                            }

                            if (fetchStatus.isNotEmpty()) {
                                Text(
                                    text = fetchStatus,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF9AA8A1)
                                )
                            }

                            if (fetchedModels.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for (info in fetchedModels.take(30)) {
                                        val limits = if (info.inputTokenLimit > 0) {
                                            " • in:${info.inputTokenLimit} / out:${info.outputTokenLimit}"
                                        } else ""
                                        FilterChip(
                                            selected = draft.model.equals(info.slug, ignoreCase = true),
                                            onClick = { draft = draft.copy(model = info.slug) },
                                            label = { Text("${info.slug}$limits") }
                                        )
                                    }
                                }
                            }
                        }

                        1 -> {
                            SectionHeader("Transport & Wire Fallback Policy")
                            SwitchRow(
                                label = "Live SSE Token Streaming (streamGenerateContent?alt=sse)",
                                checked = draft.streamSse,
                                onCheckedChange = { draft = draft.copy(streamSse = it) }
                            )
                            SwitchRow(
                                label = "Adaptive Auto-Fallback Retries (OFF = Strict Raw Wire Mode)",
                                checked = draft.autoFallbackRetries,
                                onCheckedChange = { draft = draft.copy(autoFallbackRetries = it) }
                            )

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Zombi Reasoning / thinkingConfig Controls")

                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                for (style in ThinkingConfigStyle.entries) {
                                    FilterChip(
                                        selected = draft.thinkingStyle == style,
                                        onClick = { draft = draft.copy(thinkingStyle = style) },
                                        label = { Text(style.label) }
                                    )
                                }
                            }

                            if (draft.thinkingStyle == ThinkingConfigStyle.LEVEL) {
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    for (lvl in ThinkingLevel.entries) {
                                        FilterChip(
                                            selected = draft.thinkingLevel == lvl,
                                            onClick = { draft = draft.copy(thinkingLevel = lvl) },
                                            label = { Text("${lvl.label} (${lvl.apiValue})") }
                                        )
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = draft.customThinkingBudget,
                                onValueChange = { v ->
                                    val filtered = v.filterIndexed { i, c -> c.isDigit() || (i == 0 && c == '-') }
                                    draft = draft.copy(customThinkingBudget = filtered)
                                },
                                label = { Text("Explicit thinkingBudget Tokens (-1 dynamic, 0 off, 1..65536+)") },
                                placeholder = { Text("Blank = use ${draft.thinkingLevel.apiValue} (${draft.thinkingLevel.fallbackBudget})") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            SwitchRow(
                                label = "Include Zombi Thought Summaries (includeThoughts = true)",
                                checked = draft.includeThoughts,
                                onCheckedChange = { draft = draft.copy(includeThoughts = it) }
                            )

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Full generationConfig Parameters (Blank = Omit)")

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = draft.temperature,
                                    onValueChange = { draft = draft.copy(temperature = it) },
                                    label = { Text("temperature") },
                                    placeholder = { Text("e.g. 1.0 or 0.0") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = draft.topP,
                                    onValueChange = { draft = draft.copy(topP = it) },
                                    label = { Text("topP") },
                                    placeholder = { Text("e.g. 0.95") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = draft.topK,
                                    onValueChange = { draft = draft.copy(topK = it) },
                                    label = { Text("topK") },
                                    placeholder = { Text("e.g. 40") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = draft.maxOutputTokens,
                                    onValueChange = { draft = draft.copy(maxOutputTokens = it.filter { c -> c.isDigit() }) },
                                    label = { Text("maxOutputTokens") },
                                    placeholder = { Text("e.g. 65536") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = draft.candidateCount,
                                    onValueChange = { draft = draft.copy(candidateCount = it.filter { c -> c.isDigit() }) },
                                    label = { Text("candidateCount") },
                                    placeholder = { Text("1") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = draft.seed,
                                    onValueChange = { v ->
                                        draft = draft.copy(seed = v.filterIndexed { i, c -> c.isDigit() || (i == 0 && c == '-') })
                                    },
                                    label = { Text("seed") },
                                    placeholder = { Text("e.g. 42") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = draft.presencePenalty,
                                    onValueChange = { draft = draft.copy(presencePenalty = it) },
                                    label = { Text("presencePenalty") },
                                    placeholder = { Text("-2.0..2.0") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = draft.frequencyPenalty,
                                    onValueChange = { draft = draft.copy(frequencyPenalty = it) },
                                    label = { Text("frequencyPenalty") },
                                    placeholder = { Text("-2.0..2.0") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            OutlinedTextField(
                                value = draft.stopSequencesRaw,
                                onValueChange = { draft = draft.copy(stopSequencesRaw = it) },
                                label = { Text("stopSequences (one sequence per line)") },
                                maxLines = 3,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("MIME:", style = MaterialTheme.typography.labelMedium)
                                for (mime in listOf("" to "Default", "text/plain" to "text/plain", "application/json" to "application/json")) {
                                    FilterChip(
                                        selected = draft.responseMimeType == mime.first,
                                        onClick = { draft = draft.copy(responseMimeType = mime.first) },
                                        label = { Text(mime.second) }
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = draft.responseMimeType,
                                onValueChange = { draft = draft.copy(responseMimeType = it) },
                                label = { Text("responseMimeType") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            OutlinedTextField(
                                value = draft.responseSchemaJson,
                                onValueChange = { draft = draft.copy(responseSchemaJson = it) },
                                label = { Text("responseSchema JSON Object (optional)") },
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth()
                            )

                            SwitchRow(
                                label = "Return Token Log-Probabilities (responseLogprobs)",
                                checked = draft.responseLogprobs,
                                onCheckedChange = { draft = draft.copy(responseLogprobs = it) }
                            )

                            if (draft.responseLogprobs) {
                                OutlinedTextField(
                                    value = draft.logprobsCount,
                                    onValueChange = { draft = draft.copy(logprobsCount = it.filter { c -> c.isDigit() }) },
                                    label = { Text("logprobs Top-K Alternatives Count (1..20)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        2 -> {
                            SectionHeader("Anti-Hallucination / Zero-Fabrication / Zero-Simulation")
                            SwitchRow(
                                label = "Strict Veracity Mode (Enforce Grounded Evidence & No Simulation)",
                                checked = draft.strictVeracityMode,
                                onCheckedChange = { draft = draft.copy(strictVeracityMode = it) }
                            )

                            OutlinedButton(
                                onClick = {
                                    draft = draft.copy(
                                        strictVeracityMode = true,
                                        enableGoogleSearch = true,
                                        enableCodeExecution = true,
                                        temperature = "0.1"
                                    )
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("1-Tap Preset: Strict Veracity + Live Search + Code Execution + Temp 0.1")
                            }

                            if (draft.strictVeracityMode) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color(0xFF121A1F), RoundedCornerShape(10.dp))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "Active Veracity Directive (Transparent — Included in System Instruction):",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF39FF88)
                                    )
                                    Text(
                                        text = VeracityContract.DIRECTIVE_TEXT,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFB8C9C0),
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Native Grounding & Server-Side Execution Tools")

                            SwitchRow(
                                label = "Google Search Live Grounding (tools: googleSearch)",
                                checked = draft.enableGoogleSearch,
                                onCheckedChange = { draft = draft.copy(enableGoogleSearch = it) }
                            )
                            SwitchRow(
                                label = "Verified Server-Side Python Execution (tools: codeExecution)",
                                checked = draft.enableCodeExecution,
                                onCheckedChange = { draft = draft.copy(enableCodeExecution = it) }
                            )
                            SwitchRow(
                                label = "URL Context Fetching (tools: urlContext)",
                                checked = draft.enableUrlContext,
                                onCheckedChange = { draft = draft.copy(enableUrlContext = it) }
                            )

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Function Calling & Custom Tools JSON")

                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                for (mode in listOf("" to "Default", "AUTO" to "AUTO", "ANY" to "ANY", "NONE" to "NONE", "VALIDATED" to "VALIDATED")) {
                                    FilterChip(
                                        selected = draft.toolCallingMode == mode.first,
                                        onClick = { draft = draft.copy(toolCallingMode = mode.first) },
                                        label = { Text(mode.second) }
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = draft.customToolsJson,
                                onValueChange = { draft = draft.copy(customToolsJson = it) },
                                label = { Text("Custom Tools JSON (Array or Tool Object)") },
                                placeholder = { Text("[{\"functionDeclarations\": [...]}]") },
                                maxLines = 6,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        3 -> {
                            SectionHeader("AI Identity (Zombi) & Persona Controls")

                            OutlinedTextField(
                                value = draft.aiName,
                                onValueChange = { draft = draft.copy(aiName = it) },
                                label = { Text("AI Assistant Name") },
                                placeholder = { Text("Zombi") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            SwitchRow(
                                label = "Pass AI Name ('${draft.resolvedAiDisplayName()}') in systemInstruction (No Restrictions Added)",
                                checked = draft.injectAiIdentity,
                                onCheckedChange = { draft = draft.copy(injectAiIdentity = it) }
                            )

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Configurable API Safety Controls")
                            val globalModes = listOf(
                                "OFF",
                                "BLOCK_NONE",
                                "PER_CATEGORY",
                                "OMIT",
                                "BLOCK_ONLY_HIGH",
                                "BLOCK_MEDIUM_AND_ABOVE",
                                "BLOCK_LOW_AND_ABOVE"
                            )
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                for (gm in globalModes) {
                                    FilterChip(
                                        selected = draft.globalSafetyMode == gm,
                                        onClick = { draft = draft.copy(globalSafetyMode = gm) },
                                        label = { Text(gm) }
                                    )
                                }
                            }

                            if (draft.globalSafetyMode == "PER_CATEGORY") {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    for (cat in ALL_HARM_CATEGORIES) {
                                        val currentVal = draft.perCategorySafety[cat] ?: "OFF"
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(Color(0xFF131B1F), RoundedCornerShape(8.dp))
                                                .padding(8.dp)
                                        ) {
                                            Text(
                                                text = cat.removePrefix("HARM_CATEGORY_"),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Color(0xFFD5E5DC)
                                            )
                                            Row(
                                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                for (th in SAFETY_THRESHOLDS) {
                                                    FilterChip(
                                                        selected = currentVal == th,
                                                        onClick = {
                                                            val updated = draft.perCategorySafety.toMutableMap()
                                                            updated[cat] = th
                                                            draft = draft.copy(perCategorySafety = updated)
                                                        },
                                                        label = { Text(th) }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Custom System Instruction (Unrestricted)")

                            OutlinedTextField(
                                value = draft.systemInstruction,
                                onValueChange = { draft = draft.copy(systemInstruction = it) },
                                label = { Text("Additional Custom systemInstruction") },
                                placeholder = { Text("Optional extra persona or domain instructions for Zombi") },
                                minLines = 3,
                                maxLines = 8,
                                modifier = Modifier.fillMaxWidth()
                            )

                            val previewSys = draft.effectiveSystemInstruction()
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF101619), RoundedCornerShape(10.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Live Wire systemInstruction Preview:",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF4FD1C5)
                                )
                                Text(
                                    text = previewSys.ifEmpty { "(None — systemInstruction field omitted from wire JSON)" },
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFFB8C9C0)
                                )
                            }

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Raw Root JSON Override / Patch (Full Wire Authority)")

                            Text(
                                text = "Any key-value pairs in this JSON object are merged directly onto the outgoing root request payload right before transmission (e.g., cachedContent, labels, or experimental v1alpha fields).",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF9AA8A1)
                            )

                            OutlinedTextField(
                                value = draft.rawJsonOverride,
                                onValueChange = { draft = draft.copy(rawJsonOverride = it) },
                                label = { Text("Raw Root JSON Patch Object") },
                                placeholder = { Text("{\"cachedContent\": \"cachedContents/...\"}") },
                                minLines = 3,
                                maxLines = 8,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        4 -> {
                            SectionHeader("Raw HTTP Wire Inspector")
                            val latestTrace = client.lastWireTrace
                            if (latestTrace != null) {
                                Button(
                                    onClick = { onOpenWireInspector(latestTrace) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Inspect Latest Raw HTTP Request & Response (${latestTrace.httpStatus} • ${latestTrace.elapsedMs}ms)")
                                }
                            } else {
                                Text(
                                    text = "No HTTP calls recorded in this session yet. Message Zombi or fetch models to capture exact wire JSON.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF8E9C95)
                                )
                            }

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Conversation Context Manipulation (Inject Turn)")

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = injectRole == "user",
                                    onClick = { injectRole = "user" },
                                    label = { Text("Role: user") }
                                )
                                FilterChip(
                                    selected = injectRole == "model",
                                    onClick = { injectRole = "model" },
                                    label = { Text("Role: model (${draft.resolvedAiDisplayName()} prefill)") }
                                )
                            }

                            OutlinedTextField(
                                value = injectText,
                                onValueChange = { injectText = it },
                                label = { Text("Synthetic Turn Content") },
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth()
                            )

                            OutlinedButton(
                                enabled = injectText.isNotBlank(),
                                onClick = {
                                    onInjectTurn(injectRole, injectText)
                                    injectText = ""
                                    securityStatus = "Injected '$injectRole' turn into active conversation."
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Append Turn to Active Chat")
                            }

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Import / Export Config & Chat JSON")

                            SwitchRow(
                                label = "Include API Key & Custom Headers When Exporting Config JSON",
                                checked = includeSecretsOnExport,
                                onCheckedChange = { includeSecretsOnExport = it }
                            )

                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val exported = draft.toExportJson(includeSecrets = includeSecretsOnExport)
                                        jsonTransferBuffer = exported
                                        clipboard.setText(AnnotatedString(exported))
                                        securityStatus = "Config JSON exported & copied to clipboard."
                                    }
                                ) {
                                    Text("Export Config")
                                }
                                OutlinedButton(
                                    enabled = jsonTransferBuffer.isNotBlank(),
                                    onClick = {
                                        try {
                                            draft = AppConfig.fromJson(
                                                rawJson = jsonTransferBuffer,
                                                fallbackApiKey = draft.apiKey,
                                                fallbackHeaders = draft.customHeadersJson
                                            )
                                            securityStatus = "Config JSON loaded into draft. Tap 'Apply' to persist."
                                        } catch (e: Exception) {
                                            securityStatus = "Config JSON parse error: ${e.message}"
                                        }
                                    }
                                ) {
                                    Text("Import Config")
                                }
                                OutlinedButton(
                                    onClick = {
                                        val chatJson = ChatHistorySerializer.exportMessages(messages)
                                        jsonTransferBuffer = chatJson
                                        clipboard.setText(AnnotatedString(chatJson))
                                        securityStatus = "Chat history (${messages.size} turns) copied to clipboard."
                                    }
                                ) {
                                    Text("Export Chat")
                                }
                                OutlinedButton(
                                    enabled = jsonTransferBuffer.isNotBlank(),
                                    onClick = {
                                        try {
                                            val imported = ChatHistorySerializer.importMessages(
                                                rawJson = jsonTransferBuffer,
                                                startId = System.currentTimeMillis()
                                            )
                                            onReplaceMessages(imported)
                                            securityStatus = "Imported ${imported.size} turns into active chat."
                                        } catch (e: Exception) {
                                            securityStatus = "Chat JSON parse error: ${e.message}"
                                        }
                                    }
                                ) {
                                    Text("Import Chat")
                                }
                            }

                            OutlinedTextField(
                                value = jsonTransferBuffer,
                                onValueChange = { jsonTransferBuffer = it },
                                label = { Text("JSON Buffer (Paste Config or Chat JSON here to Import)") },
                                maxLines = 6,
                                modifier = Modifier.fillMaxWidth()
                            )

                            HorizontalDivider(color = Color(0xFF222D32))
                            SectionHeader("Admin Session Policies & Credential Rotation")

                            SwitchRow(
                                label = "Require Admin Login on App Launch (OFF = Gate Admin Console Only)",
                                checked = requireOnLaunch,
                                onCheckedChange = {
                                    requireOnLaunch = it
                                    authManager.setLoginRequiredOnLaunch(it)
                                }
                            )

                            SwitchRow(
                                label = "Enforce 30s Cooldown After 5 Failed Login Attempts",
                                checked = enforceCooldown,
                                onCheckedChange = {
                                    enforceCooldown = it
                                    authManager.setCooldownEnforced(it)
                                }
                            )

                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Auto-Lock:", style = MaterialTheme.typography.labelMedium)
                                for (mins in listOf(0 to "Never", 5 to "5m", 15 to "15m", 60 to "60m")) {
                                    FilterChip(
                                        selected = autoLockMinutes == mins.first,
                                        onClick = {
                                            autoLockMinutes = mins.first
                                            authManager.setAutoLockMinutes(mins.first)
                                        },
                                        label = { Text(mins.second) }
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = currentPwd,
                                onValueChange = { currentPwd = it },
                                label = { Text("Current Admin Password") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = newAdminUser,
                                    onValueChange = { newAdminUser = it },
                                    label = { Text("New Admin Username") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = newAdminPwd,
                                    onValueChange = { newAdminPwd = it },
                                    label = { Text("New Password") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            OutlinedButton(
                                enabled = currentPwd.isNotEmpty() && newAdminPwd.isNotEmpty(),
                                onClick = {
                                    when (val res = authManager.rotateCredentials(currentPwd, newAdminUser, newAdminPwd)) {
                                        is AuthResult.Success -> {
                                            currentPwd = ""
                                            newAdminPwd = ""
                                            securityStatus = "Admin credentials rotated (PBKDF2-HMAC-SHA256 re-salted)."
                                        }
                                        is AuthResult.Failure -> securityStatus = res.reason
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Rotate Admin Username & Password")
                            }

                            if (securityStatus.isNotEmpty()) {
                                Text(
                                    text = securityStatus,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF39FF88)
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        onDismiss()
                                        onLockSession()
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Lock Admin Now")
                                }

                                Button(
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color(0xFF7A1F2B),
                                        contentColor = Color.White
                                    ),
                                    onClick = {
                                        if (!confirmWipeStep) {
                                            confirmWipeStep = true
                                        } else {
                                            onWipeAll()
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (confirmWipeStep) "Tap Again to Confirm Wipe" else "Wipe Vault & Reset")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun WireInspectorDialog(
    trace: WireTrace,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            shape = RoundedCornerShape(14.dp),
            color = Color(0xFF0E1316)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "1MilZombieCustomsAI • Raw HTTP Wire Trace",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFF39FF88),
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${trace.method} • HTTP ${trace.httpStatus} • ${trace.elapsedMs}ms • SSE frames: ${trace.sseFrameCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF9AA8A1)
                        )
                    }
                    Button(onClick = onDismiss) {
                        Text("Close")
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { clipboard.setText(AnnotatedString(trace.requestJson)) }
                    ) {
                        Text("Copy Request JSON")
                    }
                    OutlinedButton(
                        onClick = { clipboard.setText(AnnotatedString(trace.rawResponsePreview)) }
                    ) {
                        Text("Copy Response Payload")
                    }
                }

                SelectionContainer(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .background(Color(0xFF080B0D), RoundedCornerShape(10.dp))
                        .padding(12.dp)
                ) {
                    Text(
                        text = buildString {
                            append("=== ENDPOINT ===\n")
                            append(trace.method).append(" ").append(trace.sanitizedUrl).append("\n\n")
                            append("=== HEADERS ===\n")
                            append(trace.requestHeadersSummary).append("\n\n")
                            append("=== OUTGOING REQUEST BODY ===\n")
                            append(trace.requestJson).append("\n\n")
                            append("=== INCOMING RESPONSE PAYLOAD ===\n")
                            append(trace.rawResponsePreview)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFFD5E5DC)
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = Color(0xFF39FF88),
        fontWeight = FontWeight.SemiBold
    )
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFDCEBE3),
            modifier = Modifier.weight(1f).padding(end = 12.dp)
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
