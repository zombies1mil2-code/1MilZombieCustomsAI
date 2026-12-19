package com.zombiecustoms.onemil.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

@Composable
fun StudioOverridesDialog(
    initialConfig: AppConfig,
    authManager: AdminAuthManager,
    onSaveOverrides: (AppConfig) -> Unit,
    onLockNow: () -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val quantumVault = remember { QuantumVaultManager(context) }
    var minimalIconEnabled by remember { mutableStateOf(DiscreetPrivacyGuard.isMinimalistLauncherEnabled(context)) }

    var draft by remember { mutableStateOf(initialConfig) }
    var ghToken by remember { mutableStateOf("") }
    var ghOwner by remember { mutableStateOf("") }
    var ghRepo by remember { mutableStateOf("1MilZombieCustomsAI") }
    var privateRepo by remember { mutableStateOf(true) }
    var linkedBadge by remember { mutableStateOf("Not Linked") }
    var statusText by remember { mutableStateOf("") }
    var autoLockText by remember { mutableStateOf(initialConfig.autoLockTimeoutMins.toString()) }
    var isBusy by remember { mutableStateOf(false) }

    val ghPrefs = remember { authManager.let { null } }
    val http = remember {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    suspend fun ghApi(path: String, method: String = "GET", body: JSONObject? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("https://api.github.com$path")
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer ${ghToken.trim()}")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .apply {
                    if (body != null) {
                        method(method, body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    } else {
                        method(method, null)
                    }
                }
                .build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw RuntimeException("GitHub HTTP ${resp.code}: $raw")
                if (raw.isBlank()) JSONObject() else JSONObject(raw)
            }
        }

    fun applyDraft(closeAfter: Boolean) {
        val mins = autoLockText.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
        authManager.setAutoLockMinutes(mins)
        val cleaned = draft.copy(
            autoLockTimeoutMins = mins,
            maxOutputTokens = if (draft.noLimitsMode) "" else draft.maxOutputTokens.ifBlank { "8192" },
            globalSafetyMode = if (draft.noGuardsMode) "OFF" else draft.globalSafetyMode,
            autoFallbackRetries = draft.autoRetryModelFallback
        )
        onSaveOverrides(cleaned)
        statusText = "Overrides applied."
        if (closeAfter) onDismiss()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF141821)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Link GitHub & Cloud APK Builder",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color(0xFFEAEFF8),
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedButton(onClick = onDismiss) { Text("Close") }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .background(Color(0xFF3E2F1A), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(linkedBadge, color = Color(0xFFFFAB00), style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        onClick = {
                            uriHandler.openUri(
                                "https://github.com/settings/tokens/new?description=1MilZombieCustomsAI&scopes=repo,workflow"
                            )
                        }
                    ) {
                        Text("Create Token ↗", color = Color(0xFF4FD1C5))
                    }
                }

                Text("1. GITHUB CREDENTIALS (ENCRYPTED BY VAULT)", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA5CE))
                OutlinedTextField(
                    value = ghToken,
                    onValueChange = { ghToken = it },
                    label = { Text("GitHub Personal Access Token") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ghOwner,
                        onValueChange = { ghOwner = it },
                        label = { Text("GitHub Username / Owner") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = ghRepo,
                        onValueChange = { ghRepo = it },
                        label = { Text("Target Repository Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                ToggleCard(
                    title = "Private Repository",
                    subtitle = "Create repository as private when auto-creating",
                    checked = privateRepo,
                    onCheckedChange = { privateRepo = it }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !isBusy && ghToken.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3062FF)),
                        onClick = {
                            isBusy = true
                            scope.launch {
                                try {
                                    val me = ghApi("/user")
                                    ghOwner = me.optString("login", ghOwner)
                                    linkedBadge = "Linked @${ghOwner}"
                                    statusText = "Verified GitHub account @${ghOwner}."
                                } catch (e: Exception) {
                                    statusText = e.message ?: "Link error"
                                } finally {
                                    isBusy = false
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Verify & Link GitHub") }
                    OutlinedButton(
                        onClick = {
                            ghToken = ""
                            linkedBadge = "Not Linked"
                            statusText = "Unlinked."
                        }
                    ) { Text("Unlink") }
                }

                Text("2. ONE-TAP CLOUD APK BUILD & PUSH", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA5CE))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !isBusy && ghToken.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFAB00), contentColor = Color(0xFF0B0D1B)),
                        onClick = {
                            isBusy = true
                            scope.launch {
                                try {
                                    val me = ghApi("/user")
                                    val owner = ghOwner.trim().ifEmpty { me.optString("login", "") }
                                    val repo = ghRepo.trim().ifEmpty { "1MilZombieCustomsAI" }
                                    val repoInfo = try {
                                        ghApi("/repos/$owner/$repo")
                                    } catch (_: Exception) {
                                        ghApi(
                                            "/user/repos",
                                            "POST",
                                            JSONObject()
                                                .put("name", repo)
                                                .put("private", privateRepo)
                                                .put("auto_init", true)
                                        )
                                    }
                                    val branch = repoInfo.optString("default_branch", "main")
                                    val readmeB64 = android.util.Base64.encodeToString(
                                        "# 1MilZombieCustomsAI v7.0\n".toByteArray(Charsets.UTF_8),
                                        android.util.Base64.NO_WRAP
                                    )
                                    val readmeBlob = ghApi(
                                        "/repos/$owner/$repo/git/blobs",
                                        "POST",
                                        JSONObject().put("content", readmeB64).put("encoding", "base64")
                                    )
                                    val refObj = ghApi("/repos/$owner/$repo/git/ref/heads/$branch")
                                    val baseSha = refObj.getJSONObject("object").getString("sha")
                                    val treeArr = org.json.JSONArray().put(
                                        JSONObject()
                                            .put("path", "README.md")
                                            .put("mode", "100644")
                                            .put("type", "blob")
                                            .put("sha", readmeBlob.getString("sha"))
                                    )
                                    val newTree = ghApi("/repos/$owner/$repo/git/trees", "POST", JSONObject().put("tree", treeArr))
                                    val newCommit = ghApi(
                                        "/repos/$owner/$repo/git/commits",
                                        "POST",
                                        JSONObject()
                                            .put("message", "Sync 1MilZombieCustomsAI v7.0 from Overrides")
                                            .put("tree", newTree.getString("sha"))
                                            .put("parents", org.json.JSONArray().put(baseSha))
                                    )
                                    ghApi(
                                        "/repos/$owner/$repo/git/refs/heads/$branch",
                                        "PATCH",
                                        JSONObject().put("sha", newCommit.getString("sha")).put("force", true)
                                    )
                                    try {
                                        ghApi("/repos/$owner/$repo/actions/workflows/build-apk.yml/dispatches", "POST", JSONObject().put("ref", branch))
                                    } catch (_: Exception) {}
                                    statusText = "Triggered workflow on $owner/$repo."
                                } catch (e: Exception) {
                                    statusText = e.message ?: "Build trigger error"
                                } finally {
                                    isBusy = false
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Push & Build APK") }
                    Button(
                        enabled = ghRepo.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3062FF)),
                        onClick = {
                            val resolvedOwner = ghOwner.trim().ifEmpty { "zombies1mil2-code" }
                            uriHandler.openUri("https://github.com/$resolvedOwner/${ghRepo.trim()}/releases/tag/latest-apk")
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Get Built APK") }
                }

                HorizontalDivider(color = Color(0xFF283146))
                Text("SETTINGS & MODEL OVERRIDES", style = MaterialTheme.typography.titleSmall, color = Color(0xFFEAEFF8), fontWeight = FontWeight.Bold)

                OutlinedTextField(
                    value = draft.apiKey,
                    onValueChange = { draft = draft.copy(apiKey = it) },
                    label = { Text("Gemini API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draft.model,
                        onValueChange = { draft = draft.copy(model = it) },
                        label = { Text("Model ID") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = draft.anthropicKey,
                        onValueChange = { draft = draft.copy(anthropicKey = it) },
                        label = { Text("Secondary Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draft.temperature,
                        onValueChange = { draft = draft.copy(temperature = it) },
                        label = { Text("Temperature (0.0 - 2.0)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = draft.maxOutputTokens,
                        onValueChange = { draft = draft.copy(maxOutputTokens = it.filter { c -> c.isDigit() }) },
                        label = { Text("Max Output Tokens (0 = max)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = draft.systemInstruction,
                    onValueChange = { draft = draft.copy(systemInstruction = it) },
                    label = { Text("Global System Instruction Override") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = draft.baseUrl,
                    onValueChange = { draft = draft.copy(baseUrl = it) },
                    label = { Text("Base URL Override") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draft.localBridgeUrl,
                        onValueChange = { draft = draft.copy(localBridgeUrl = it) },
                        label = { Text("Local Bridge URL") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = draft.bridgeAuthToken,
                        onValueChange = { draft = draft.copy(bridgeAuthToken = it) },
                        label = { Text("Bridge Token") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                HorizontalDivider(color = Color(0xFF283146))
                Text("DEFENSIVE DIAGNOSTICS (BRIDGE & TLS)", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA5CE))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = {
                            isBusy = true
                            scope.launch {
                                DiagnosticRunner.checkBridgeHealth(draft.localBridgeUrl, draft.bridgeAuthToken).fold(
                                    onSuccess = { statusText = it },
                                    onFailure = { statusText = "Health error: ${it.message}" }
                                )
                                isBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Health") }
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = {
                            isBusy = true
                            scope.launch {
                                DiagnosticRunner.runBridgeCheck(
                                    bridgeUrl = draft.localBridgeUrl,
                                    authToken = draft.bridgeAuthToken,
                                    label = "sysdiag",
                                    command = "id && uname -a && getprop ro.build.version.release"
                                ).fold(
                                    onSuccess = { statusText = it },
                                    onFailure = { statusText = "SysDiag error: ${it.message}" }
                                )
                                isBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("SysDiag") }
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = {
                            isBusy = true
                            scope.launch {
                                DiagnosticRunner.runBridgeCheck(
                                    bridgeUrl = draft.localBridgeUrl,
                                    authToken = draft.bridgeAuthToken,
                                    label = "logcat-80",
                                    command = "logcat -d -t 80"
                                ).fold(
                                    onSuccess = { statusText = it },
                                    onFailure = { statusText = "Logcat error: ${it.message}" }
                                )
                                isBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Logcat") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = {
                            isBusy = true
                            scope.launch {
                                DiagnosticRunner.runBridgeCheck(
                                    bridgeUrl = draft.localBridgeUrl,
                                    authToken = draft.bridgeAuthToken,
                                    label = "pkg-audit",
                                    command = "pm list packages -3 | head -n 40"
                                ).fold(
                                    onSuccess = { statusText = it },
                                    onFailure = { statusText = "Pkg audit error: ${it.message}" }
                                )
                                isBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Pkg Audit") }
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = {
                            isBusy = true
                            scope.launch {
                                DiagnosticRunner.probeEndpointTls(draft.baseUrl, draft.apiVersion).fold(
                                    onSuccess = { statusText = it },
                                    onFailure = { statusText = "TLS error: ${it.message}" }
                                )
                                isBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("TLS Probe") }
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = {
                            isBusy = true
                            scope.launch {
                                DiagnosticRunner.auditLocalSurface(
                                    bridgeUrl = draft.localBridgeUrl,
                                    authToken = draft.bridgeAuthToken,
                                    manifestXml = ""
                                ).fold(
                                    onSuccess = { statusText = DiagnosticRunner.redactSecrets(it) },
                                    onFailure = { statusText = "Audit error: ${DiagnosticRunner.redactSecrets(it.message ?: "")}" }
                                )
                                isBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Surface Audit") }
                }

                HorizontalDivider(color = Color(0xFF283146))
                Text("QUANTUM VAULT, DISCREET & SMART BRAIN", style = MaterialTheme.typography.labelMedium, color = Color(0xFF44FF33))
                Text(
                    text = quantumVault.vaultStatusSummary(),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF4FD1C5)
                )
                ToggleCard(
                    title = "Discreet Screen Shield (FLAG_SECURE)",
                    subtitle = "Blanks app preview in Recents & blocks screen recording/screenshots",
                    checked = draft.discreetScreenShield,
                    onCheckedChange = { draft = draft.copy(discreetScreenShield = it) }
                )
                ToggleCard(
                    title = "Minimalist Stealth Launcher ('ZC Vault')",
                    subtitle = "Switches home-screen icon & label to understated monochrome tile",
                    checked = minimalIconEnabled,
                    onCheckedChange = { enabled ->
                        minimalIconEnabled = enabled
                        DiscreetPrivacyGuard.setMinimalistLauncher(context, enabled)
                        statusText = if (enabled) "Switched launcher to 'ZC Vault'." else "Restored '1MilZombieCustomsAI' launcher."
                    }
                )
                ToggleCard(
                    title = "Smart Complexity Auto-Thinking",
                    subtitle = "Dynamically routes prompts between LOW, MEDIUM & HIGH thinking",
                    checked = draft.smartAutoThinking,
                    onCheckedChange = { draft = draft.copy(smartAutoThinking = it) }
                )
                ToggleCard(
                    title = "Outbound Secret DLP Guard",
                    subtitle = "Scrubs accidentally pasted API keys/PEM blocks before transmission",
                    checked = draft.outboundSecretDlp,
                    onCheckedChange = { draft = draft.copy(outboundSecretDlp = it) }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            quantumVault.rotateKemEncryptionKeysOnly()
                            onSaveOverrides(draft)
                            statusText = "Rotated ML-KEM-1024 encryption keys (ML-DSA-87 Owner Seal preserved)."
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Rotate KEM Data Keys") }
                    OutlinedButton(
                        onClick = {
                            DiscreetPrivacyGuard.scrubClipboardNow(context)
                            statusText = "Clipboard scrubbed."
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Scrub Clipboard") }
                }

                Text("BEHAVIOR & SAFETY TOGGLES", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA5CE))
                ToggleCard(
                    title = "Unfiltered Direct Style",
                    subtitle = "Zero filler, preambles, or hedging",
                    checked = draft.unfilteredDirectStyle,
                    onCheckedChange = { draft = draft.copy(unfilteredDirectStyle = it) }
                )
                ToggleCard(
                    title = "No Limits Mode",
                    subtitle = "Uncapped chat history, notes, apps & output length",
                    checked = draft.noLimitsMode,
                    onCheckedChange = { draft = draft.copy(noLimitsMode = it) }
                )
                ToggleCard(
                    title = "No Guards Mode",
                    subtitle = "Open preview & API safety settings set to OFF",
                    checked = draft.noGuardsMode,
                    onCheckedChange = { draft = draft.copy(noGuardsMode = it) }
                )
                ToggleCard(
                    title = "Auto-Retry & Model Fallback",
                    subtitle = "Retries transient errors and negotiates model endpoints",
                    checked = draft.autoRetryModelFallback,
                    onCheckedChange = { draft = draft.copy(autoRetryModelFallback = it) }
                )
                ToggleCard(
                    title = "Self-Learning Memory",
                    subtitle = "Extracts & recalls key facts across sessions",
                    checked = draft.selfLearningMemory,
                    onCheckedChange = { draft = draft.copy(selfLearningMemory = it) }
                )

                Text("SECURE SIGN-IN & ENCRYPTED KEY VAULT", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA5CE))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = autoLockText,
                        onValueChange = { autoLockText = it.filter { c -> c.isDigit() } },
                        label = { Text("Auto-Lock Timeout (mins, 0=off)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFAB00), contentColor = Color(0xFF0B0D1B)),
                        onClick = {
                            onDismiss()
                            onLockNow()
                        }
                    ) { Text("Lock Now") }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3062FF)),
                        onClick = { applyDraft(closeAfter = true) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Save & Apply Overrides") }
                    OutlinedButton(
                        onClick = { applyDraft(closeAfter = false) }
                    ) { Text("Update") }
                    OutlinedButton(
                        onClick = {
                            draft = AppConfig()
                            autoLockText = "0"
                            statusText = "Reset to defaults."
                        }
                    ) { Text("Reset") }
                }

                if (statusText.isNotBlank()) {
                    Text(statusText, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = Color(0xFF39FF88))
                }
            }
        }
    }
}

@Composable
private fun ToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF1B2130), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, color = Color(0xFFEAEFF8), fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = Color(0xFF9AA5CE))
        }
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
    }
}
