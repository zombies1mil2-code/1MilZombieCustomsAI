package com.zombiecustoms.onemil.ai

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

object TermuxBridgeBootstrapBuilder {
    fun buildOneTapTermuxCommand(bridgeToken: String): String {
        val safeToken = bridgeToken.trim().ifEmpty { "zombi-local-bridge" }
        return buildString {
            append("pkg update -y && pkg install -y python && cat <<'EOF' > ~/bridge.py\n")
            append("import json, os, subprocess, time\n")
            append("from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer\n\n")
            append("TOKEN = \"").append(safeToken).append("\"\n\n")
            append("class Handler(BaseHTTPRequestHandler):\n")
            append("    def _ok(self):\n")
            append("        return self.headers.get(\"Authorization\", \"\") == f\"Bearer {TOKEN}\"\n")
            append("    def _json(self, code, obj):\n")
            append("        raw = json.dumps(obj).encode(\"utf-8\")\n")
            append("        self.send_response(code)\n")
            append("        self.send_header(\"Content-Type\", \"application/json\")\n")
            append("        self.send_header(\"Content-Length\", str(len(raw)))\n")
            append("        self.end_headers()\n")
            append("        self.wfile.write(raw)\n")
            append("    def do_GET(self):\n")
            append("        if not self._ok(): return self._json(401, {\"error\": \"unauthorized\"})\n")
            append("        return self._json(200, {\"ok\": True, \"service\": \"zombi-termux-bridge\"})\n")
            append("    def do_POST(self):\n")
            append("        if not self._ok(): return self._json(401, {\"error\": \"unauthorized\"})\n")
            append("        n = int(self.headers.get(\"Content-Length\", \"0\"))\n")
            append("        body = json.loads(self.rfile.read(n) or b\"{}\")\n")
            append("        t0 = time.monotonic()\n")
            append("        p = subprocess.run([\"sh\", \"-c\", body.get(\"command\", \"\")], capture_output=True, text=True, timeout=float(body.get(\"timeout_sec\", 20.0)))\n")
            append("        self._json(200, {\"exit_code\": p.returncode, \"duration_ms\": int((time.monotonic()-t0)*1000), \"stdout\": p.stdout, \"stderr\": p.stderr})\n\n")
            append("print(\"Zombi Bridge ONLINE on 127.0.0.1:8765\")\n")
            append("ThreadingHTTPServer((\"127.0.0.1\", 8765), Handler).serve_forever()\n")
            append("EOF\n")
            append("python3 ~/bridge.py\n")
        }
    }

    fun launchTermuxIfInstalled(context: Context): Boolean {
        return try {
            val launchIntent: Intent? = context.packageManager.getLaunchIntentForPackage("com.termux")
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }
}

@Composable
fun MasterLeversDialog(
    initialConfig: AppConfig,
    client: GeminiClient,
    memoryStore: SelfLearningMemoryStore,
    onSaveConfig: (AppConfig) -> Unit,
    onOpenAdvancedAdmin: () -> Unit,
    onOpenCloudBuilder: () -> Unit,
    onLockSession: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    var draft by remember {
        val seededToken = initialConfig.bridgeAuthToken.ifBlank { AppConfig.generateRandomHexToken(24) }
        mutableStateOf(initialConfig.copy(bridgeAuthToken = seededToken))
    }
    var showKey by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf("") }
    var isTestingBridge by remember { mutableStateOf(false) }
    var isTestingAi by remember { mutableStateOf(false) }
    var minimalIconEnabled by remember {
        mutableStateOf(DiscreetPrivacyGuard.isMinimalistLauncherEnabled(context))
    }

    val activePreset = EngineLeverPreset.fromName(draft.enginePreset)

    fun persistNow(updated: AppConfig, banner: String = "") {
        draft = updated
        onSaveConfig(updated)
        if (banner.isNotEmpty()) {
            statusBanner = banner
        }
    }

    Dialog(
        onDismissRequest = {
            onSaveConfig(draft)
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF131314)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1E1F20))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Settings",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color(0xFFA8C7FA),
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Choose your AI model and preferences.",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF9AA8A1)
                        )
                    }
                    Button(
                        onClick = {
                            onSaveConfig(draft)
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFA8C7FA),
                            contentColor = Color(0xFF062E6F)
                        )
                    ) {
                        Text("Done", fontWeight = FontWeight.Bold)
                    }
                }

                if (statusBanner.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF132A20))
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = statusBanner,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFFA8C7FA)
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // STEP 1: ONE-BOX SMART API KEY
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF1E1F20), RoundedCornerShape(14.dp))
                            .border(1.dp, Color(0xFF333537), RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "API Key",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFFA8C7FA),
                            fontWeight = FontWeight.Bold
                        )

                        if (activePreset != EngineLeverPreset.LOCAL_PC_UNLIMITED) {
                            OutlinedTextField(
                                value = draft.apiKey,
                                onValueChange = { pasted ->
                                    val autoRouted = draft.withSmartKeyAutoRouting(pasted)
                                    persistNow(autoRouted)
                                },
                                label = {
                                    Text(
                                        if (draft.protocol == ApiProtocol.OPENAI_COMPAT)
                                            "OpenRouter Key (sk-or-v1-...)"
                                        else
                                            "Google Gemini Key (AIza...)"
                                    )
                                },
                                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                                singleLine = true,
                                trailingIcon = {
                                    Row {
                                        TextButton(onClick = {
                                            val clip = clipboard.getText()?.text?.trim().orEmpty()
                                            if (clip.isNotEmpty()) {
                                                val autoRouted = draft.withSmartKeyAutoRouting(clip)
                                                persistNow(autoRouted, "Key pasted & auto-configured (${autoRouted.model}).")
                                            }
                                        }) {
                                            Text("Paste")
                                        }
                                        TextButton(onClick = { showKey = !showKey }) {
                                            Text(if (showKey) "Hide" else "Show")
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { uriHandler.openUri("https://aistudio.google.com/apikey") },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Get Free Gemini Key ↗", style = MaterialTheme.typography.labelSmall)
                                }
                                OutlinedButton(
                                    onClick = { uriHandler.openUri("https://openrouter.ai/settings/keys") },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Get OpenRouter Key ↗", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = draft.baseUrl,
                                onValueChange = { url ->
                                    persistNow(draft.copy(baseUrl = url))
                                },
                                label = { Text("Local PC Ollama / LM Studio URL (No Key Needed)") },
                                placeholder = { Text("http://192.168.1.100:11434/v1") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        Button(
                            enabled = !isTestingAi && (activePreset == EngineLeverPreset.LOCAL_PC_UNLIMITED || draft.apiKey.isNotBlank()),
                            onClick = {
                                isTestingAi = true
                                statusBanner = "Testing live AI connection & discovering active models..."
                                scope.launch {
                                    val res = client.listAvailableModels(draft)
                                    isTestingAi = false
                                    res.fold(
                                        onSuccess = { list ->
                                            val names = list.take(4).joinToString(", ") { it.slug }
                                            statusBanner = "AI READY • ${list.size} models unlocked ($names)"
                                        },
                                        onFailure = { err ->
                                            statusBanner = "Key check failed: ${DiagnosticRunner.redactSecrets(err.message ?: "error")}"
                                        }
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F3B34), contentColor = Color(0xFFA8C7FA))
                        ) {
                            Text(if (isTestingAi) "Checking Key..." else "Verify Key & Test AI Connection")
                        }
                    }

                    // STEP 2: 1-TAP ENGINE LEVER SELECTOR
                    Text(
                        text = "Model Preset",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFA8C7FA),
                        fontWeight = FontWeight.Bold
                    )

                    for (preset in EngineLeverPreset.entries) {
                        val isSelected = activePreset == preset
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (isSelected) Color(0xFF1F2B3D) else Color(0xFF1E1F20),
                                    RoundedCornerShape(12.dp)
                                )
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) Color(0xFFA8C7FA) else Color(0xFF222C38),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable {
                                    val updated = preset.applyTo(draft)
                                    persistNow(updated, "Switched lever: ${preset.title} -> ${updated.model}")
                                }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(
                                    text = preset.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isSelected) Color(0xFFA8C7FA) else Color(0xFFEAF4EE),
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = preset.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF9AA8A1)
                                )
                            }
                            RadioButton(
                                selected = isSelected,
                                onClick = {
                                    val updated = preset.applyTo(draft)
                                    persistNow(updated, "Switched lever: ${preset.title} -> ${updated.model}")
                                }
                            )
                        }
                    }

                    // STEP 3: MASTER POWER LEVERS
                    Text(
                        text = "Features & Preferences",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFA8C7FA),
                        fontWeight = FontWeight.Bold
                    )

                    MasterSwitchLeverCard(
                        title = "Auto Quota-Hopper & Failover",
                        subtitle = "Automatically jumps across free models on HTTP 429 rate-limits or 404 errors so you don't get stuck",
                        checked = draft.quotaHopperEnabled,
                        onToggle = { on ->
                            persistNow(
                                draft.copy(
                                    quotaHopperEnabled = on,
                                    autoFallbackRetries = on,
                                    autoRetryModelFallback = on
                                )
                            )
                        }
                    )

                    MasterSwitchLeverCard(
                        title = "Token-Saver Smart Auto-Thinking",
                        subtitle = "Uses low thinking tokens on normal chat & high reasoning only on complex code/debugging",
                        checked = draft.smartAutoThinking,
                        onToggle = { on ->
                            persistNow(draft.copy(smartAutoThinking = on))
                        }
                    )

                    MasterSwitchLeverCard(
                        title = "Uncapped Full-Length Replies (No Limits)",
                        subtitle = "Removes maxOutputTokens cap so long code files and responses never cut off early",
                        checked = draft.noLimitsMode,
                        onToggle = { on ->
                            persistNow(
                                draft.copy(
                                    noLimitsMode = on,
                                    maxOutputTokens = if (on) "" else "8192"
                                )
                            )
                        }
                    )

                    MasterSwitchLeverCard(
                        title = "Zero-Guard Unfiltered Direct Wire",
                        subtitle = "Sets all 5 API safety filters to OFF and strips robotic filler/preambles",
                        checked = draft.noGuardsMode && draft.unfilteredDirectStyle,
                        onToggle = { on ->
                            persistNow(
                                draft.copy(
                                    noGuardsMode = on,
                                    unfilteredDirectStyle = on,
                                    globalSafetyMode = if (on) "OFF" else "BLOCK_ONLY_HIGH"
                                )
                            )
                        }
                    )

                    MasterSwitchLeverCard(
                        title = "Live Web Search + Python Execution + URL Reader",
                        subtitle = "1-tap master lever for live Google Search grounding, URL context, and server-side Python",
                        checked = draft.enableGoogleSearch && draft.enableCodeExecution,
                        onToggle = { on ->
                            persistNow(
                                draft.copy(
                                    enableGoogleSearch = on,
                                    enableCodeExecution = on,
                                    enableUrlContext = on
                                )
                            )
                        }
                    )

                    MasterSwitchLeverCard(
                        title = "Strict Anti-Hallucination Veracity Lock",
                        subtitle = "Forbids fabricated citations, guessed facts, or simulated terminal runs",
                        checked = draft.strictVeracityMode,
                        onToggle = { on ->
                            persistNow(draft.copy(strictVeracityMode = on))
                        }
                    )

                    MasterSwitchLeverCard(
                        title = "Self-Learning Persistent Memory (${memoryStore.loadFacts().size} facts)",
                        subtitle = "Automatically remembers project & session facts across restarts",
                        checked = draft.selfLearningMemory,
                        onToggle = { on ->
                            persistNow(draft.copy(selfLearningMemory = on))
                        }
                    )

                    MasterSwitchLeverCard(
                        title = "Outbound Secret DLP Shield",
                        subtitle = "Automatically scrubs accidentally pasted private keys/tokens before sending to cloud APIs",
                        checked = draft.outboundSecretDlp,
                        onToggle = { on ->
                            persistNow(draft.copy(outboundSecretDlp = on))
                        }
                    )

                    MasterSwitchLeverCard(
                        title = "Discreet Screen Shield (FLAG_SECURE)",
                        subtitle = "Blocks screenshots/recording and hides app preview in Android Recents",
                        checked = draft.discreetScreenShield,
                        onToggle = { on ->
                            persistNow(draft.copy(discreetScreenShield = on))
                        }
                    )

                    MasterSwitchLeverCard(
                        title = "Stealth Home Icon ('ZC Vault')",
                        subtitle = "Swaps launcher icon & name to minimal monochrome 'ZC Vault' tile",
                        checked = minimalIconEnabled,
                        onToggle = { on ->
                            minimalIconEnabled = on
                            DiscreetPrivacyGuard.setMinimalistLauncher(context, on)
                            statusBanner = if (on) "Stealth launcher 'ZC Vault' enabled." else "Standard launcher icon restored."
                        }
                    )

                    MasterSwitchLeverCard(
                        title = "Developer Telemetry & Wire JSON",
                        subtitle = "Off by default for a clean chat look; turn on to view token counts and raw HTTP JSON",
                        checked = draft.showTechnicalTelemetry,
                        onToggle = { on ->
                            persistNow(draft.copy(showTechnicalTelemetry = on))
                        }
                    )

                    // STEP 4: ZERO-SETUP PRE-SYNCED TERMUX BRIDGE LEVER
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF1E1F20), RoundedCornerShape(14.dp))
                            .border(1.dp, Color(0xFF2B3E4E), RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Local Terminal Integration (Optional)",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFFFFAB00),
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Your Bridge URL (127.0.0.1:8765) and cryptographic Bridge Token are ALREADY generated and synced inside Zombi. Tap below to copy the ready-to-run installer & jump straight into Termux — just long-press -> Paste -> Enter in Termux.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFB7C5CE)
                        )

                        Button(
                            onClick = {
                                val cmd = TermuxBridgeBootstrapBuilder.buildOneTapTermuxCommand(draft.bridgeAuthToken)
                                clipboard.setText(AnnotatedString(cmd))
                                onSaveConfig(draft)
                                val opened = TermuxBridgeBootstrapBuilder.launchTermuxIfInstalled(context)
                                statusBanner = if (opened) {
                                    "Copied pre-synced installer & opened Termux! Paste + press Enter."
                                } else {
                                    "Copied pre-synced Termux command! Open Termux (F-Droid) -> Paste + Enter."
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFFFAB00),
                                contentColor = Color(0xFF0B0D14)
                            )
                        ) {
                            Text("1-Tap Copy Auto-Bridge & Open Termux", fontWeight = FontWeight.Bold)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                enabled = !isTestingBridge,
                                onClick = {
                                    isTestingBridge = true
                                    scope.launch {
                                        val res = DiagnosticRunner.checkBridgeHealth(
                                            draft.localBridgeUrl,
                                            draft.bridgeAuthToken
                                        )
                                        isTestingBridge = false
                                        res.fold(
                                            onSuccess = { statusBanner = "TERMUX BRIDGE ONLINE • $it" },
                                            onFailure = { err ->
                                                statusBanner = "Bridge offline (paste command in Termux first): ${err.message}"
                                            }
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(if (isTestingBridge) "Pinging..." else "Test Bridge Status")
                            }
                            OutlinedButton(
                                onClick = {
                                    val fresh = AppConfig.generateRandomHexToken(24)
                                    persistNow(
                                        draft.copy(
                                            localBridgeUrl = "http://127.0.0.1:8765/exec",
                                            bridgeAuthToken = fresh
                                        ),
                                        "Rotated pre-synced Bridge Token. Re-copy Termux command to sync."
                                    )
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("New Bridge Token")
                            }
                        }
                    }

                    // Advanced / Cloud / Memory quick tools
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                onSaveConfig(draft)
                                onDismiss()
                                onOpenCloudBuilder()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("GitHub & Diagnostics", style = MaterialTheme.typography.labelSmall)
                        }
                        OutlinedButton(
                            onClick = {
                                onSaveConfig(draft)
                                onDismiss()
                                onOpenAdvancedAdmin()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Raw Wire Console", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                memoryStore.clear()
                                statusBanner = "Cleared remembered session facts."
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Wipe Learned Memory", style = MaterialTheme.typography.labelSmall)
                        }
                        OutlinedButton(
                            onClick = {
                                onSaveConfig(draft)
                                onDismiss()
                                onLockSession()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Lock Vault Now", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MasterSwitchLeverCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (checked) Color(0xFF1E242E) else Color(0xFF1E1F20),
                RoundedCornerShape(12.dp)
            )
            .border(
                1.dp,
                if (checked) Color(0xFF3A4C66) else Color(0xFF202934),
                RoundedCornerShape(12.dp)
            )
            .clickable { onToggle(!checked) }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFECF5F0),
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF9AA8A1)
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onToggle
        )
    }
}
