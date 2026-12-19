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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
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
            val cleanChatScheme = darkColorScheme(
                primary = Color(0xFFA8C7FA),
                onPrimary = Color(0xFF062E6F),
                secondary = Color(0xFFC2E7FF),
                onSecondary = Color(0xFF003355),
                background = Color(0xFF131314),
                onBackground = Color(0xFFE3E3E3),
                surface = Color(0xFF1E1F20),
                onSurface = Color(0xFFE3E3E3),
                surfaceVariant = Color(0xFF282A2C),
                onSurfaceVariant = Color(0xFFC4C7C5),
                outline = Color(0xFF444746)
            )
            MaterialTheme(colorScheme = cleanChatScheme) {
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

private fun friendlyModelLabel(slug: String): String {
    val clean = slug.trim().removePrefix("models/")
    return when {
        clean.equals("gemini-3.8-flash", ignoreCase = true) -> "Gemini 3.8 Flash"
        clean.equals("gemini-4-hydrogen", ignoreCase = true) -> "Gemini 4 Hydrogen"
        clean.equals("gemini-3.5-flash-lite", ignoreCase = true) -> "Gemini 3.5 Flash-Lite"
        clean.equals("gemini-3.6-flash", ignoreCase = true) -> "Gemini 3.6 Flash"
        clean.equals("gemini-4-carbon", ignoreCase = true) -> "Gemini 4 Carbon"
        clean.equals("openrouter/free", ignoreCase = true) -> "Auto (Free)"
        else -> clean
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
    var config by remember { mutableStateOf(configStore.load()) }

    LaunchedEffect(config.discreetScreenShield, activity) {
        if (activity != null) {
            DiscreetPrivacyGuard.setScreenCaptureProtection(activity, config.discreetScreenShield)
        }
    }

    var showMasterLevers by remember { mutableStateOf(false) }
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
                    showMasterLevers = true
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
                    showMasterLevers = true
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
                        attachmentStatus = "Could not attach file: ${err.message ?: "failed"}"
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
            attachmentStatus = "Camera error: ${e.message}"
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
            metaBadge = ""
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
                                    metaBadge = "${snap.resolvedModel} • ${snap.modeSummary}",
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
                        if (!reply.resolvedModel.equals(config.model, ignoreCase = true) &&
                            !reply.modeSummary.contains("auto-hopped")
                        ) {
                            val updatedCfg = config.copy(model = reply.resolvedModel)
                            config = updatedCfg
                            configStore.save(updatedCfg)
                        }
                        val tokenInfo = if (reply.usage.totalTokens > 0) {
                            " • ${reply.usage.promptTokens}/${reply.usage.outputTokens} tok"
                        } else ""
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
                                    metaBadge = "${reply.resolvedModel} • ${reply.modeSummary}$tokenInfo",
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
                                    text = DiagnosticRunner.redactSecrets(err.message ?: "Unable to reach AI model. Check your API key in Settings."),
                                    wireTrace = errTrace,
                                    metaBadge = errTrace?.let { "HTTP ${it.httpStatus}" } ?: "Error",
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
                        existing.copy(
                            text = if (hasAnswer) existing.text else "Stopped.",
                            isStreaming = false,
                            excludeFromHistory = !hasAnswer,
                            metaBadge = "Stopped"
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

    fun sendUserPrompt(rawPrompt: String) {
        val userText = rawPrompt.trim()
        val attached = pendingAttachments
        if (userText.isEmpty() && attached.isEmpty()) return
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
                    onSuccess = { raw -> raw },
                    onFailure = { err ->
                        "Local terminal unavailable (${DiagnosticRunner.redactSecrets(err.message ?: "offline")})."
                    }
                )
                messages = updatedMessages + ChatMessage(
                    id = nextMessageId++,
                    role = "model",
                    text = replyText,
                    metaBadge = "/agent"
                )
                isLoading = false
            }
            activeJob = job
        } else {
            dispatchConversation(messages + userMsg)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF131314))
    ) {
        // Minimal, clean Consumer AI Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showMasterLevers = true }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = aiLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(0xFFE3E3E3),
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = friendlyModelLabel(config.model) + " ▾",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF9AA0A6),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (messages.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            activeJob?.cancel()
                            activeJob = null
                            isLoading = false
                            messages = emptyList()
                        }
                    ) {
                        Text("New chat", color = Color(0xFFC4C7C5))
                    }
                }
                TextButton(
                    onClick = { showMasterLevers = true }
                ) {
                    Text("Settings", color = Color(0xFFA8C7FA))
                }
            }
        }

        // Main Chat Stream or Clean Centered Welcome Screen
        if (messages.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier.widthIn(max = 520.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color(0xFF1E1F20), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "✦",
                            fontSize = 22.sp,
                            color = Color(0xFFA8C7FA)
                        )
                    }

                    Text(
                        text = "How can I help you today?",
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color(0xFFE3E3E3),
                        fontWeight = FontWeight.Medium
                    )

                    if (config.apiKey.isBlank() && config.authMode != AuthMode.NONE) {
                        Surface(
                            onClick = { showMasterLevers = true },
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xFF1F2B3D)
                        ) {
                            Text(
                                text = "Tap here to paste your API key in Settings",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color(0xFFA8C7FA),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                    } else {
                        val suggestions = listOf(
                            "Explain a complex topic simply" to "Explain how quantum computers work in simple, everyday terms.",
                            "Help me write or polish text" to "Help me draft a clear, professional message.",
                            "Brainstorm ideas" to "Give me 5 creative project ideas I can build this weekend.",
                            "Debug or write code" to "Review a piece of code and suggest clean improvements."
                        )
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            for ((label, prompt) in suggestions) {
                                Surface(
                                    onClick = { sendUserPrompt(prompt) },
                                    shape = RoundedCornerShape(16.dp),
                                    color = Color(0xFF1E1F20),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color(0xFFC4C7C5),
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                items(items = messages, key = { it.id }) { msg ->
                    MessageBubble(
                        msg = msg,
                        aiName = aiLabel,
                        showTelemetry = config.showTechnicalTelemetry,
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
                            inspectedTrace = trace
                        }
                    )
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }

        if (isUploadingMedia) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xFFA8C7FA),
                trackColor = Color(0xFF1E1F20)
            )
        }

        if (attachmentStatus.isNotEmpty()) {
            Text(
                text = attachmentStatus,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFA8C7FA),
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
            )
        }

        if (pendingAttachments.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (att in pendingAttachments) {
                    FilterChip(
                        selected = true,
                        onClick = {
                            pendingAttachments = pendingAttachments.filterNot { it.id == att.id }
                        },
                        label = { Text("${att.displayName}  ✕") }
                    )
                }
            }
        }

        if (showAttachBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AssistChip(
                    enabled = !isUploadingMedia,
                    onClick = {
                        val hasPerm = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasPerm) launchCameraCapture()
                        else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    label = { Text("Camera") }
                )
                AssistChip(
                    enabled = !isUploadingMedia,
                    onClick = { photoGalleryLauncher.launch("image/*") },
                    label = { Text("Photos") }
                )
                AssistChip(
                    enabled = !isUploadingMedia,
                    onClick = {
                        docsPickerLauncher.launch(
                            arrayOf("application/pdf", "text/*", "application/json", "application/csv", "*/*")
                        )
                    },
                    label = { Text("Files") }
                )
                AssistChip(
                    enabled = !isUploadingMedia,
                    onClick = {
                        audioVideoPickerLauncher.launch(arrayOf("audio/*", "video/*"))
                    },
                    label = { Text("Audio & Video") }
                )
            }
        }

        // Modern Floating Pill Composer Bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1E1F20), RoundedCornerShape(28.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = { showAttachBar = !showAttachBar },
                    shape = CircleShape,
                    color = Color(0xFF282A2C),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (showAttachBar) "−" else "+",
                            fontSize = 20.sp,
                            color = Color(0xFFC4C7C5)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (inputText.isEmpty()) {
                        Text(
                            text = "Message $aiLabel",
                            color = Color(0xFF8E918F),
                            fontSize = 16.sp
                        )
                    }
                    BasicTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        textStyle = TextStyle(
                            color = Color(0xFFE3E3E3),
                            fontSize = 16.sp,
                            lineHeight = 22.sp
                        ),
                        cursorBrush = SolidColor(Color(0xFFA8C7FA)),
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (isLoading) {
                    Surface(
                        onClick = { activeJob?.cancel() },
                        shape = CircleShape,
                        color = Color(0xFF3C4043),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "■",
                                fontSize = 14.sp,
                                color = Color(0xFFE3E3E3)
                            )
                        }
                    }
                } else {
                    val canSend = !isUploadingMedia && (inputText.isNotBlank() || pendingAttachments.isNotEmpty())
                    Surface(
                        onClick = { if (canSend) sendUserPrompt(inputText) },
                        shape = CircleShape,
                        color = if (canSend) Color(0xFFA8C7FA) else Color(0xFF282A2C),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "↑",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (canSend) Color(0xFF062E6F) else Color(0xFF6E7275)
                            )
                        }
                    }
                }
            }
        }
    }

    if (editingMessage != null) {
        val target = editingMessage!!
        AlertDialog(
            onDismissRequest = { editingMessage = null },
            title = { Text("Edit message") },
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
                    Text("Save")
                }
            }
        )
    }

    if (showMasterLevers && isUnlocked) {
        MasterLeversDialog(
            initialConfig = config,
            client = client,
            memoryStore = memoryStore,
            onSaveConfig = { updated ->
                config = updated
                configStore.save(updated)
            },
            onOpenAdvancedAdmin = { showAdminConsole = true },
            onOpenCloudBuilder = { showOverrides = true },
            onLockSession = { isUnlocked = false },
            onDismiss = { showMasterLevers = false }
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
            onLockSession = { isUnlocked = false },
            onOpenWireInspector = { trace -> inspectedTrace = trace },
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
    showTelemetry: Boolean,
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

    var thoughtsExpanded by remember(msg.id) { mutableStateOf(false) }

    if (isUser) {
        // Clean right-aligned user pill (no "You" label, no extra chrome)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 310.dp)
                    .background(Color(0xFF282A2C), RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                    .padding(horizontal = 16.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (msg.attachments.isNotEmpty()) {
                    for (att in msg.attachments) {
                        Text(
                            text = "📎 ${att.displayName}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFFA8C7FA)
                        )
                    }
                }
                if (msg.text.isNotEmpty()) {
                    SelectionContainer {
                        Text(
                            text = msg.text,
                            color = Color(0xFFE3E3E3),
                            fontSize = 15.5.sp,
                            lineHeight = 22.sp
                        )
                    }
                }
            }
        }
        return
    }

    // Regular borderless AI response row (Gemini / ChatGPT style)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (msg.isError) {
                    Modifier
                        .background(Color(0xFF3A1D21), RoundedCornerShape(16.dp))
                        .padding(14.dp)
                } else {
                    Modifier.padding(vertical = 2.dp)
                }
            ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Small clean avatar + Assistant name
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .background(Color(0xFF1E1F20), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "✦",
                    fontSize = 12.sp,
                    color = Color(0xFFA8C7FA)
                )
            }
            Text(
                text = aiName,
                style = MaterialTheme.typography.labelLarge,
                color = Color(0xFFE3E3E3),
                fontWeight = FontWeight.Medium
            )
        }

        // Subtle collapsible "Thought process" pill
        val showReasoning = msg.thoughts.isNotBlank() ||
            (msg.isStreaming && msg.text.isEmpty() && msg.codeBlocks.isEmpty())
        if (showReasoning) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xFF1E1F20))
                        .clickable { thoughtsExpanded = !thoughtsExpanded }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val arrow = if (thoughtsExpanded) "▾" else "▸"
                    val label = if (msg.isStreaming && msg.text.isEmpty()) {
                        "Thinking... $arrow"
                    } else {
                        "Show thinking $arrow"
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF9AA0A6)
                    )
                }
                if (thoughtsExpanded && msg.thoughts.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, Color(0xFF2D2F31), RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        SelectionContainer {
                            Text(
                                text = msg.thoughts,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF9AA0A6),
                                lineHeight = 19.sp
                            )
                        }
                    }
                }
            }
        }

        // Executed Python / Code blocks (clean neutral card)
        for (cb in msg.codeBlocks) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1E1F20), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = cb.language.lowercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF9AA0A6)
                )
                if (cb.code.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            text = cb.code.trim(),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFFE3E3E3)
                        )
                    }
                }
                if (cb.output.isNotBlank()) {
                    HorizontalDivider(color = Color(0xFF2D2F31))
                    SelectionContainer {
                        Text(
                            text = cb.output.trim(),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFFC4C7C5)
                        )
                    }
                }
            }
        }

        // Primary Assistant Reply
        if (msg.text.isNotEmpty()) {
            SelectionContainer {
                val cursor = if (msg.isStreaming) " ●" else ""
                Text(
                    text = msg.text + cursor,
                    color = Color(0xFFE3E3E3),
                    fontSize = 15.5.sp,
                    lineHeight = 23.sp
                )
            }
        }

        // Clean Source Chips when Web Search is active
        if (msg.groundedSources.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (src in msg.groundedSources) {
                    Surface(
                        onClick = {
                            try {
                                uriHandler.openUri(src.uri)
                            } catch (_: Exception) {
                                clipboard.setText(AnnotatedString(src.uri))
                            }
                        },
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFF1E1F20)
                    ) {
                        Text(
                            text = src.title,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFA8C7FA),
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        // Optional Developer Telemetry (Hidden by default!)
        if (showTelemetry && msg.metaBadge.isNotBlank()) {
            Text(
                text = msg.metaBadge,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF757A7F)
            )
        }

        // Quiet subtle footer actions (Copy, Regenerate, Edit)
        if (!msg.isStreaming) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = "Copy",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF8E918F),
                    modifier = Modifier.clickable {
                        clipboard.setText(AnnotatedString(msg.text))
                    }
                )
                if (isAdminUnlocked && !isBusy) {
                    Text(
                        text = "Regenerate",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF8E918F),
                        modifier = Modifier.clickable { onRetryFromHere() }
                    )
                    Text(
                        text = "Edit",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF8E918F),
                        modifier = Modifier.clickable { onEdit() }
                    )
                }
                if (showTelemetry && msg.wireTrace != null) {
                    Text(
                        text = "Wire JSON",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFA8C7FA),
                        modifier = Modifier.clickable { onInspectWire(msg.wireTrace) }
                    )
                }
            }
        }
    }
}
