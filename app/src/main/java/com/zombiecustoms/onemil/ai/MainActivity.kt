package com.zombiecustoms.onemil.ai

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var authManager: AdminAuthManager
    private lateinit var configStore: ConfigStore
    private var lastBackgroundElapsedMs: Long = 0L
    private val adminUnlockedState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authManager = AdminAuthManager(this)
        configStore = ConfigStore(this, authManager)

        setContent {
            val darkScheme = darkColorScheme(
                primary = Color(0xFF39FF88),
                onPrimary = Color(0xFF06150C),
                secondary = Color(0xFF4FD1C5),
                background = Color(0xFF090C0E),
                surface = Color(0xFF12181C)
            )
            MaterialTheme(colorScheme = darkScheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MainRoot(
                        authManager = authManager,
                        configStore = configStore,
                        adminUnlockedState = adminUnlockedState
                    )
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        lastBackgroundElapsedMs = SystemClock.elapsedRealtime()
    }

    override fun onResume() {
        super.onResume()
        val autoLockMins = authManager.getAutoLockMinutes()
        if (adminUnlockedState.value && autoLockMins > 0 && lastBackgroundElapsedMs > 0L) {
            val awayMs = SystemClock.elapsedRealtime() - lastBackgroundElapsedMs
            if (awayMs >= autoLockMins * 60_000L) {
                adminUnlockedState.value = false
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainRoot(
    authManager: AdminAuthManager,
    configStore: ConfigStore,
    adminUnlockedState: MutableState<Boolean>
) {
    var isProvisioned by remember { mutableStateOf(authManager.isProvisioned()) }
    var isUnlocked by adminUnlockedState
    var showConsoleLoginPrompt by remember { mutableStateOf(false) }
    var openConsoleAfterLogin by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val activity = context as? android.app.Activity
    val memoryStore = remember { SelfLearningMemoryStore(context) }
    val quantumVault = remember { QuantumVaultManager(context) }
    var config by remember { mutableStateOf(configStore.load()) }
    LaunchedEffect(config.discreetScreenShield, activity) {
        if (activity != null) {
            DiscreetPrivacyGuard.setScreenCaptureProtection(activity, config.discreetScreenShield)
        }
    }
    var showAdminConsole by remember { mutableStateOf(false) }
    var showOverrides by remember { mutableStateOf(false) }
    var inspectedTrace by remember { mutableStateOf<WireTrace?>(null) }

    val mustBlockEntireApp = !isProvisioned || !isUnlocked

    if (mustBlockEntireApp) {
        AdminGateScreen(
            authManager = authManager,
            onAuthenticated = {
                isProvisioned = authManager.isProvisioned()
                isUnlocked = true
                config = configStore.load()
                if (config.apiKey.isBlank() && config.authMode != AuthMode.NONE) {
                    showAdminConsole = true
                }
            }
        )
        return
    }

    if (showConsoleLoginPrompt) {
        AdminGateScreen(
            authManager = authManager,
            onAuthenticated = {
                isUnlocked = true
                showConsoleLoginPrompt = false
                if (openConsoleAfterLogin) {
                    openConsoleAfterLogin = false
                    showAdminConsole = true
                }
            },
            onCancelIfOptional = {
                showConsoleLoginPrompt = false
                openConsoleAfterLogin = false
            }
        )
        return
    }

    val client = remember { GeminiClient() }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var nextMessageId by remember { mutableLongStateOf(1L) }
    var messages by remember { mutableStateOf(listOf<ChatMessage>()) }
    var inputText by remember { mutableStateOf("") }
    var pendingAttachments by remember { mutableStateOf(listOf<MediaAttachment>()) }
    var attachmentStatus by remember { mutableStateOf("") }
    var isUploadingMedia by remember { mutableStateOf(false) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    var showAttachBar by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var editingMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var editingDraftText by remember { mutableStateOf("") }

    val aiLabel = config.resolvedAiDisplayName()

    fun ingestSelectedUris(uris: List<Uri>, forceFilesApi: Boolean = false) {
        if (uris.isEmpty()) return
        isUploadingMedia = true
        scope.launch {
            for (u in uris) {
                val res = MediaAttachmentManager.ingestUri(
                    context = context,
                    uri = u,
                    config = config,
                    forceFilesApi = forceFilesApi,
                    onProgress = { status -> attachmentStatus = status }
                )
                res.fold(
                    onSuccess = { att ->
                        pendingAttachments = pendingAttachments + att
                        attachmentStatus = ""
                    },
                    onFailure = { err ->
                        attachmentStatus = "Attach error: ${err.message ?: "failed"}"
                    }
                )
            }
            isUploadingMedia = false
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { captured ->
        val camUri = pendingCameraUri
        if (captured && camUri != null) {
            ingestSelectedUris(listOf(camUri), forceFilesApi = false)
        }
    }

    fun launchCameraCapture() {
        try {
            val photoFile = MediaAttachmentManager.createTempCameraFile(context)
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                photoFile
            )
            pendingCameraUri = uri
            takePictureLauncher.launch(uri)
        } catch (e: Exception) {
            attachmentStatus = "Camera launch error: ${e.message}"
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            attachmentStatus = "Camera permission denied."
        }
    }

    val photoGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris -> ingestSelectedUris(uris, forceFilesApi = false) }

    val docsPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> ingestSelectedUris(uris, forceFilesApi = false) }

    val audioVideoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> ingestSelectedUris(uris, forceFilesApi = true) }

    suspend fun scrollToBottom() {
        val total = listState.layoutInfo.totalItemsCount
        if (total > 0) {
            listState.scrollToItem(total - 1)
        }
    }

    fun dispatchConversation(historyForApi: List<ChatMessage>) {
        val assistantMsgId = nextMessageId++
        val placeholder = ChatMessage(
            id = assistantMsgId,
            role = "model",
            text = "",
            isStreaming = true,
            metaBadge = "$aiLabel (${config.model}) • connecting..."
        )
        messages = historyForApi + placeholder
        isLoading = true

        val job = scope.launch {
            scrollToBottom()
            try {
                val lastUserText = historyForApi.lastOrNull { it.role == "user" }?.text.orEmpty()
                val (smartTunedConfig, smartPlan) = SmartAssistantBrain.analyzeAndOptimize(
                    rawPrompt = lastUserText,
                    baseConfig = config,
                    autoRedactOutboundSecrets = config.outboundSecretDlp,
                    smartThinkingRouting = config.smartAutoThinking
                )
                val sanitizedHistory = if (smartPlan.redactedSecretsCount > 0 && historyForApi.isNotEmpty()) {
                    historyForApi.dropLast(1) + historyForApi.last().copy(text = smartPlan.sanitizedPrompt)
                } else historyForApi
                val effectiveConfig = if (smartTunedConfig.selfLearningMemory) {
                    val memBlock = memoryStore.formatContextBlock()
                    if (memBlock.isNotBlank()) {
                        val mergedSys = listOf(smartTunedConfig.systemInstruction.trim(), memBlock)
                            .filter { it.isNotEmpty() }
                            .joinToString("\n\n")
                        smartTunedConfig.copy(systemInstruction = mergedSys)
                    } else smartTunedConfig
                } else smartTunedConfig
                val result = client.sendConversation(
                    history = sanitizedHistory,
                    config = effectiveConfig,
                    onStreamUpdate = { snap ->
                        messages = messages.map { existing ->
                            if (existing.id == assistantMsgId) {
                                existing.copy(
                                    text = snap.text,
                                    thoughts = snap.thoughts,
                                    thoughtsTokens = snap.thoughtsTokens,
                                    codeBlocks = snap.codeBlocks,
                                    groundedSources = snap.groundedSources,
                                    searchQueries = snap.searchQueries,
                                    functionCalls = snap.functionCalls,
                                    metaBadge = "$aiLabel • ${snap.resolvedModel} • ${snap.modeSummary}",
                                    isStreaming = true
                                )
                            } else {
                                existing
                            }
                        }
                        scrollToBottom()
                    }
                )

                messages = result.fold(
                    onSuccess = { reply ->
                        if (!reply.resolvedModel.equals(config.model, ignoreCase = true)) {
                            val updatedCfg = config.copy(model = reply.resolvedModel)
                            config = updatedCfg
                            configStore.save(updatedCfg)
                        }
                        val tokenInfo = if (reply.usage.totalTokens > 0) {
                            " • tok:${reply.usage.promptTokens}/${reply.usage.outputTokens}" +
                                if (reply.usage.thoughtsTokens > 0) "(think:${reply.usage.thoughtsTokens})" else ""
                        } else ""
                        val lpInfo = reply.usage.avgLogprobs?.let { " • logp:${"%.2f".format(it)}" } ?: ""
                        val frInfo = if (reply.finishReason.isNotBlank()) " • ${reply.finishReason}" else ""
                        if (config.selfLearningMemory) {
                            val lastUser = historyForApi.lastOrNull { it.role == "user" }?.text.orEmpty()
                            memoryStore.recordTurnFacts(lastUser, reply.text)
                        }

                        messages.map { existing ->
                            if (existing.id == assistantMsgId) {
                                existing.copy(
                                    text = reply.text,
                                    thoughts = reply.thoughts,
                                    thoughtsTokens = reply.usage.thoughtsTokens,
                                    codeBlocks = reply.codeBlocks,
                                    groundedSources = reply.groundedSources,
                                    searchQueries = reply.searchQueries,
                                    functionCalls = reply.functionCalls,
                                    usage = reply.usage,
                                    wireTrace = reply.wireTrace,
                                    metaBadge = "$aiLabel • ${reply.resolvedModel} • ${reply.modeSummary}$tokenInfo$lpInfo$frInfo",
                                    isStreaming = false
                                )
                            } else {
                                existing
                            }
                        }
                    },
                    onFailure = { err ->
                        val errTrace = (err as? WireException)?.wireTrace ?: client.lastWireTrace
                        messages.map { existing ->
                            if (existing.id == assistantMsgId) {
                                existing.copy(
                                    text = DiagnosticRunner.redactSecrets(err.message ?: "Request failed"),
                                    wireTrace = errTrace,
                                    metaBadge = "$aiLabel ERROR" + (errTrace?.let { " • HTTP ${it.httpStatus}" } ?: ""),
                                    isStreaming = false,
                                    isError = true
                                )
                            } else {
                                existing
                            }
                        }
                    }
                )
                scrollToBottom()
            } catch (_: CancellationException) {
                messages = messages.map { existing ->
                    if (existing.id == assistantMsgId) {
                        val hasAnswer = existing.text.isNotBlank()
                        val display = when {
                            hasAnswer -> existing.text
                            existing.thoughts.isNotBlank() -> "(Stopped during $aiLabel reasoning)"
                            else -> "(Stopped)"
                        }
                        existing.copy(
                            text = display,
                            isStreaming = false,
                            excludeFromHistory = !hasAnswer,
                            metaBadge = "$aiLabel • ${config.model} • stopped"
                        )
                    } else {
                        existing
                    }
                }
            } finally {
                isLoading = false
                activeJob = null
            }
        }
        activeJob = job
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = APP_DISPLAY_NAME,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Box(
                            modifier = Modifier
                                .background(
                                    if (isUnlocked) Color(0xFF123624) else Color(0xFF33261A),
                                    RoundedCornerShape(6.dp)
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = if (isUnlocked) "ADMIN" else "LOCKED",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isUnlocked) Color(0xFF39FF88) else Color(0xFFFFB74D),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    val streamTag = if (config.streamSse) "SSE" else "Unary"
                    val veracityTag = if (config.strictVeracityMode) " • Veracity" else ""
                    val searchTag = if (config.enableGoogleSearch) " • Search" else ""
                    val codeTag = if (config.enableCodeExecution) " • PyExec" else ""
                    Text(
                        text = "AI: $aiLabel • ${config.model} • $streamTag • safety=${config.globalSafetyMode}$veracityTag$searchTag$codeTag",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF9AA8A1),
                        maxLines = 1
                    )
                }
            },
            actions = {
                TextButton(
                    onClick = {
                        activeJob?.cancel()
                        activeJob = null
                        isLoading = false
                        messages = emptyList()
                    }
                ) {
                    Text("Clear")
                }
                if (isUnlocked) {
                    TextButton(onClick = { isUnlocked = false }) {
                        Text("Lock")
                    }
                }
                TextButton(
                    onClick = {
                        if (isUnlocked) {
                            showOverrides = true
                        } else {
                            showConsoleLoginPrompt = true
                        }
                    }
                ) {
                    Text("Overrides")
                }
                TextButton(
                    onClick = {
                        config = configStore.load()
                        authManager.setAutoLockMinutes(config.autoLockTimeoutMins)
                        val memCount = memoryStore.loadFacts().size
                        messages = messages + ChatMessage(
                            id = nextMessageId++,
                            role = "model",
                            text = "Config updated (v7.0): model=${config.model}, safety=${config.globalSafetyMode}, memoryFacts=$memCount.",
                            metaBadge = "system-sync",
                            excludeFromHistory = true
                        )
                    }
                ) {
                    Text("Update")
                }
                TextButton(
                    onClick = {
                        if (isUnlocked) {
                            showAdminConsole = true
                        } else {
                            openConsoleAfterLogin = true
                            showConsoleLoginPrompt = true
                        }
                    }
                ) {
                    Text("Admin")
                }
            }
        )

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (messages.isEmpty()) {
                item(key = "zombi_ready_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF11191C), RoundedCornerShape(12.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "$APP_DISPLAY_NAME • $aiLabel Online",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFF39FF88),
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "$aiLabel is wired to ${config.protocol.label} (${config.apiVersion}) • Model: ${config.model} • Thinking: ${config.thinkingLevel.apiValue} • Safety: ${config.globalSafetyMode} • Wire Mode: ${if (config.autoFallbackRetries) "Adaptive" else "Strict Raw"}. Tap 'Admin' for full generationConfig, persona, grounding tools, raw JSON patches, and live HTTP Wire Traces.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF9BA9A2)
                        )
                    }
                }
            }

            items(items = messages, key = { it.id }) { msg ->
                MessageBubble(
                    msg = msg,
                    aiName = aiLabel,
                    isAdminUnlocked = isUnlocked,
                    isBusy = isLoading,
                    onEdit = {
                        editingMessage = msg
                        editingDraftText = msg.text
                    },
                    onDelete = {
                        messages = messages.filterNot { it.id == msg.id }
                    },
                    onRetryFromHere = {
                        val idx = messages.indexOfFirst { it.id == msg.id }
                        if (idx >= 0) {
                            val truncated = if (msg.role == "user") {
                                messages.subList(0, idx + 1).toList()
                            } else {
                                messages.subList(0, idx).toList()
                            }
                            if (truncated.isNotEmpty()) {
                                dispatchConversation(truncated)
                            }
                        }
                    },
                    onInspectWire = { trace ->
                        if (isUnlocked) {
                            inspectedTrace = trace
                        } else {
                            showConsoleLoginPrompt = true
                        }
                    }
                )
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(2.dp))
            }
        }

        if (isLoading || isUploadingMedia) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (attachmentStatus.isNotEmpty()) {
            Text(
                text = attachmentStatus,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF4FD1C5),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }

        if (pendingAttachments.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for (att in pendingAttachments) {
                    val modeTag = if (att.transport == AttachmentTransport.GEMINI_FILE_URI) "FilesAPI" else "Inline"
                    FilterChip(
                        selected = true,
                        onClick = {
                            pendingAttachments = pendingAttachments.filterNot { it.id == att.id }
                        },
                        label = { Text("${att.displayName} ($modeTag) ✕") }
                    )
                }
            }
        }

        if (showAttachBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .background(Color(0xFF10171B))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    enabled = !isUploadingMedia,
                    onClick = {
                        val hasPerm = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasPerm) {
                            launchCameraCapture()
                        } else {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    }
                ) {
                    Text("Camera")
                }
                OutlinedButton(
                    enabled = !isUploadingMedia,
                    onClick = { photoGalleryLauncher.launch("image/*") }
                ) {
                    Text("Photos")
                }
                OutlinedButton(
                    enabled = !isUploadingMedia,
                    onClick = {
                        docsPickerLauncher.launch(
                            arrayOf(
                                "application/pdf",
                                "text/*",
                                "application/json",
                                "application/csv",
                                "*/*"
                            )
                        )
                    }
                ) {
                    Text("PDF / Docs / Code")
                }
                OutlinedButton(
                    enabled = !isUploadingMedia,
                    onClick = {
                        audioVideoPickerLauncher.launch(arrayOf("audio/*", "video/*"))
                    }
                ) {
                    Text("Audio / Video (Files API)")
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = { showAttachBar = !showAttachBar },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text(if (showAttachBar) "−" else "+")
            }
            Spacer(modifier = Modifier.width(6.dp))
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Message $aiLabel (${config.model})...") },
                maxLines = 5
            )
            Spacer(modifier = Modifier.width(8.dp))

            if (isLoading) {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF8A2C38),
                        contentColor = Color.White
                    ),
                    onClick = { activeJob?.cancel() }
                ) {
                    Text("Stop")
                }
            } else {
                Button(
                    enabled = !isUploadingMedia && (inputText.isNotBlank() || pendingAttachments.isNotEmpty()),
                    onClick = {
                        val userText = inputText.trim()
                        val attached = pendingAttachments
                        inputText = ""
                        pendingAttachments = emptyList()
                        showAttachBar = false
                        val userMsg = ChatMessage(
                            id = nextMessageId++,
                            role = "user",
                            text = userText,
                            attachments = attached
                        )
                        val routed = SystemArchitectureRouter.parse(userMsg.text)
                if (routed != null && routed.route == "/agent" && attached.isEmpty()) {
                    val updatedMessages = messages + userMsg
                    messages = updatedMessages
                    isLoading = true
                    val job = scope.launch {
                        val cmdToRun = routed.argument.ifBlank { "id && getprop ro.build.version.release" }
                        val diagRes = SystemArchitectureRouter.executeBridgeWithBackoff(
                            bridgeUrl = config.localBridgeUrl,
                            authToken = config.bridgeAuthToken,
                            endpointPath = "/exec",
                            command = cmdToRun
                        )
                        val replyText = diagRes.fold(
                            onSuccess = { raw -> "[/agent • /exec]\n$raw" },
                            onFailure = { err ->
                                "[/agent • bridge unavailable: ${DiagnosticRunner.redactSecrets(err.message ?: "error")}]\nForwarding goal to $aiLabel."
                            }
                        )
                        messages = updatedMessages + ChatMessage(
                            id = nextMessageId++,
                            role = "model",
                            text = replyText,
                            metaBadge = "$aiLabel • /agent"
                        )
                        isLoading = false
                    }
                    activeJob = job
                } else {
                    dispatchConversation(messages + userMsg)
                }
                    }
                ) {
                    Text("Send")
                }
            }
        }
    }

    if (editingMessage != null) {
        val target = editingMessage!!
        AlertDialog(
            onDismissRequest = { editingMessage = null },
            title = { Text("Edit '${target.role}' Turn") },
            text = {
                OutlinedTextField(
                    value = editingDraftText,
                    onValueChange = { editingDraftText = it },
                    minLines = 3,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            dismissButton = {
                TextButton(onClick = { editingMessage = null }) {
                    Text("Cancel")
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        messages = messages.map { existing ->
                            if (existing.id == target.id) {
                                existing.copy(text = editingDraftText, isError = false)
                            } else {
                                existing
                            }
                        }
                        editingMessage = null
                    }
                ) {
                    Text("Update Turn")
                }
            }
        )
    }

    if (showOverrides && isUnlocked) {
        StudioOverridesDialog(
            initialConfig = config,
            authManager = authManager,
            onSaveOverrides = { updated ->
                config = updated
                configStore.save(updated)
            },
            onLockNow = { isUnlocked = false },
            onDismiss = { showOverrides = false }
        )
    }

    if (showAdminConsole && isUnlocked) {
        AdminControlCenterDialog(
            initialConfig = config,
            authManager = authManager,
            client = client,
            messages = messages,
            onSaveConfig = { updated ->
                config = updated
                configStore.save(updated)
            },
            onInjectTurn = { role, text ->
                messages = messages + ChatMessage(
                    id = nextMessageId++,
                    role = role,
                    text = text,
                    metaBadge = "injected ($role)"
                )
            },
            onReplaceMessages = { imported ->
                messages = imported
                nextMessageId = (imported.maxOfOrNull { it.id } ?: 0L) + 1L
            },
            onLockSession = {
                isUnlocked = false
            },
            onOpenWireInspector = { trace ->
                inspectedTrace = trace
            },
            onDismiss = { showAdminConsole = false }
        )
    }

    if (inspectedTrace != null) {
        WireInspectorDialog(
            trace = inspectedTrace!!,
            onDismiss = { inspectedTrace = null }
        )
    }
}

@Composable
fun MessageBubble(
    msg: ChatMessage,
    aiName: String,
    isAdminUnlocked: Boolean,
    isBusy: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onRetryFromHere: () -> Unit,
    onInspectWire: (WireTrace) -> Unit
) {
    val isUser = msg.role == "user"
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current

    val bubbleColor = when {
        msg.isError -> Color(0xFF4A1C24)
        isUser -> Color(0xFF183629)
        else -> Color(0xFF141B20)
    }

    var manualToggle by remember(msg.id) { mutableStateOf<Boolean?>(null) }
    val autoExpandDuringThinking = msg.isStreaming && msg.thoughts.isNotBlank() && msg.text.isEmpty()
    val thoughtsExpanded = manualToggle ?: autoExpandDuringThinking

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 345.dp)
                .background(bubbleColor, RoundedCornerShape(14.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 0. Sender Name Badge (Zombi vs You)
            Text(
                text = if (isUser) "You" else aiName,
                style = MaterialTheme.typography.labelSmall,
                color = if (isUser) Color(0xFF9BD6B8) else Color(0xFF39FF88),
                fontWeight = FontWeight.Bold
            )

            if (msg.attachments.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0E1D17), RoundedCornerShape(8.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (att in msg.attachments) {
                        val kb = (att.sizeBytes / 1024L).coerceAtLeast(1L)
                        val via = if (att.transport == AttachmentTransport.GEMINI_FILE_URI) "Files API" else "inlineData"
                        Text(
                            text = "📎 ${att.displayName} • ${att.mimeType} (${kb} KB • $via)",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF4FD1C5)
                        )
                    }
                }
            }

            // 1. Live / Collapsible Zombi Reasoning Trace
            val showReasoning = !isUser && (
                msg.thoughts.isNotBlank() ||
                    msg.thoughtsTokens > 0 ||
                    (msg.isStreaming && msg.text.isEmpty() && msg.codeBlocks.isEmpty())
                )
            if (showReasoning) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0C1114), RoundedCornerShape(10.dp))
                        .clickable { manualToggle = !thoughtsExpanded }
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val tokSuffix = if (msg.thoughtsTokens > 0) " (${msg.thoughtsTokens} tokens)" else ""
                    val arrow = if (thoughtsExpanded) "▾" else "▸"
                    val label = if (msg.isStreaming && msg.text.isEmpty()) {
                        "$arrow $aiName Thinking live...$tokSuffix"
                    } else {
                        "$arrow $aiName Reasoning Trace$tokSuffix"
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF4FD1C5),
                        fontWeight = FontWeight.SemiBold
                    )
                    if (thoughtsExpanded && msg.thoughts.isNotBlank()) {
                        SelectionContainer {
                            Text(
                                text = msg.thoughts,
                                style = MaterialTheme.typography.bodySmall,
                                fontStyle = FontStyle.Italic,
                                color = Color(0xFFB5C7BF)
                            )
                        }
                    }
                }
            }

            // 2. Server-Side Executed Code & Verified Output Blocks
            for (cb in msg.codeBlocks) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0A0F12), RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Executed ${cb.language}" + (if (cb.outcome.isNotBlank()) " • ${cb.outcome}" else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF39FF88),
                        fontWeight = FontWeight.Bold
                    )
                    if (cb.code.isNotBlank()) {
                        SelectionContainer {
                            Text(
                                text = cb.code.trim(),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFD5E5DC)
                            )
                        }
                    }
                    if (cb.output.isNotBlank()) {
                        HorizontalDivider(color = Color(0xFF202A2E))
                        SelectionContainer {
                            Text(
                                text = cb.output.trim(),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFA5D6A7)
                            )
                        }
                    }
                }
            }

            // 3. Function Call Payloads
            for (fn in msg.functionCalls) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0F161B), RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Function Call: ${fn.name}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFFFCC80),
                        fontWeight = FontWeight.Bold
                    )
                    SelectionContainer {
                        Text(
                            text = fn.argsJson,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFFD5E5DC)
                        )
                    }
                }
            }

            // 4. Primary Answer Text
            if (msg.text.isNotEmpty() || isUser) {
                SelectionContainer {
                    val cursor = if (msg.isStreaming) " ▍" else ""
                    Text(
                        text = msg.text + cursor,
                        color = Color(0xFFECF5F0),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            // 5. Verified Grounded Web Citations & Search Queries
            if (msg.searchQueries.isNotEmpty() || msg.groundedSources.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0D1418), RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (msg.searchQueries.isNotEmpty()) {
                        Text(
                            text = "Grounded Search: ${msg.searchQueries.joinToString(" • ")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF4FD1C5)
                        )
                    }
                    for (src in msg.groundedSources) {
                        Text(
                            text = "↗ ${src.title}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF39FF88),
                            modifier = Modifier.clickable {
                                try {
                                    uriHandler.openUri(src.uri)
                                } catch (_: Exception) {
                                    clipboard.setText(AnnotatedString(src.uri))
                                }
                            }
                        )
                    }
                }
            }

            // 6. Telemetry Badge & Per-Turn Admin Controls
            if (!isUser && msg.metaBadge.isNotBlank()) {
                Text(
                    text = msg.metaBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF7D8E86)
                )
            }

            if (!msg.isStreaming) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Copy",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF9AA8A1),
                        modifier = Modifier.clickable {
                            clipboard.setText(AnnotatedString(msg.text))
                        }
                    )
                    if (isAdminUnlocked && !isBusy) {
                        Text(
                            text = "Edit",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF39FF88),
                            modifier = Modifier.clickable { onEdit() }
                        )
                        Text(
                            text = if (isUser) "Resend" else "Regenerate",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF39FF88),
                            modifier = Modifier.clickable { onRetryFromHere() }
                        )
                        Text(
                            text = "Delete",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFFF8A80),
                            modifier = Modifier.clickable { onDelete() }
                        )
                    }
                    if (msg.wireTrace != null) {
                        Text(
                            text = "Wire JSON",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF4FD1C5),
                            modifier = Modifier.clickable { onInspectWire(msg.wireTrace) }
                        )
                    }
                }
            }
        }
    }
}
