package com.zombiecustoms.onemil.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

@Composable
fun RishBridgeDialog(
    initialBaseUrl: String = "http://127.0.0.1:8765",
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var baseUrl by remember { mutableStateOf(initialBaseUrl) }
    var endpoint by remember { mutableStateOf("/exec/stream") }
    var command by remember { mutableStateOf("id && getprop ro.build.version.release") }
    var statusText by remember { mutableStateOf("Idle • 127.0.0.1:8765") }
    var outputLog by remember { mutableStateOf("") }
    var isRunning by remember { mutableStateOf(false) }

    val client = remember(baseUrl) { RishiBridgeClient(baseUrl) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            shape = RoundedCornerShape(14.dp),
            color = Color(0xFF0B0D1B)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "1MilZombieCustomsAI • Rish Bridge",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color(0xFF39FF88),
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFFFAB00)
                        )
                    }
                    OutlinedButton(onClick = onDismiss) {
                        Text("Close")
                    }
                }

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Bridge Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (ep in listOf("/exec/stream", "/exec", "/termux/stream", "/termux")) {
                        FilterChip(
                            selected = endpoint == ep,
                            onClick = { endpoint = ep },
                            label = { Text(ep) }
                        )
                    }
                }

                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    label = { Text("Shell Command (~/rish or Termux)") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = !isRunning && command.isNotBlank(),
                        onClick = {
                            isRunning = true
                            outputLog += "\n$ [$endpoint] $command\n"
                            scope.launch {
                                if (endpoint.endsWith("/stream")) {
                                    val res = client.execStream(command, endpoint) { chunk ->
                                        outputLog += chunk
                                    }
                                    statusText = res.fold(
                                        onSuccess = { "Stream complete" },
                                        onFailure = { "Stream error: ${it.message}" }
                                    )
                                } else {
                                    val res = client.execSync(command, endpoint)
                                    res.fold(
                                        onSuccess = { r ->
                                            outputLog += r.stdout
                                            if (r.stderr.isNotBlank()) outputLog += "\n[stderr]\n${r.stderr}"
                                            statusText = "exit=${r.exitCode} • ${r.durationMs}ms"
                                        },
                                        onFailure = { err ->
                                            statusText = "Error: ${err.message}"
                                        }
                                    )
                                }
                                isRunning = false
                            }
                        }
                    ) {
                        Text(if (isRunning) "Running..." else "Execute")
                    }

                    OutlinedButton(
                        enabled = !isRunning,
                        onClick = {
                            isRunning = true
                            scope.launch {
                                val res = client.health()
                                res.fold(
                                    onSuccess = { h ->
                                        statusText = "ONLINE • rish=${if (h.rishPresent) "OK" else "MISSING"} • jobs=${h.activeJobs}"
                                        outputLog += "\n[health] ${h.rawJson}\n"
                                    },
                                    onFailure = { err ->
                                        statusText = "OFFLINE: ${err.message}"
                                    }
                                )
                                isRunning = false
                            }
                        }
                    ) {
                        Text("Health")
                    }

                    OutlinedButton(
                        enabled = !isRunning,
                        onClick = {
                            isRunning = true
                            scope.launch {
                                val res = client.sysDiag()
                                res.fold(
                                    onSuccess = { diag ->
                                        statusText = "SysDiag OK"
                                        outputLog += "\n[sysdiag]\n$diag\n"
                                    },
                                    onFailure = { err ->
                                        statusText = "SysDiag error: ${err.message}"
                                    }
                                )
                                isRunning = false
                            }
                        }
                    ) {
                        Text("SysDiag")
                    }

                    OutlinedButton(onClick = { outputLog = "" }) {
                        Text("Clear")
                    }
                }

                SelectionContainer(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color(0xFF151930), RoundedCornerShape(10.dp))
                        .padding(12.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = outputLog.ifEmpty { "Ready. Start zombi_rish_bridge.py in Termux and tap Health." },
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFEEF2FF)
                    )
                }
            }
        }
    }
}
