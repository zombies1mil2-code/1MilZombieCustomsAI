package com.zombiecustoms.onemil.ai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.File

class ManageSpaceLockActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiscreetPrivacyGuard.setScreenCaptureProtection(this, enabled = true)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF090C0E))
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 420.dp)
                            .fillMaxWidth()
                            .background(Color(0xFF12181C), RoundedCornerShape(16.dp))
                            .padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "IMMUTABLE PQC OWNER VAULT",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color(0xFF39FF88),
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Owner identity and ML-KEM-1024 + ML-DSA-87 cryptographic bindings are permanently sealed and cannot be reset or wiped from storage management.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFD5E5DC)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    // Clear only non-sensitive camera temp cache, preserving all PQC & Owner records
                                    File(cacheDir, "camera_captures").deleteRecursively()
                                    finish()
                                }
                            ) {
                                Text("Purge Temp Cache Only")
                            }
                            Button(onClick = { finish() }) {
                                Text("Close")
                            }
                        }
                    }
                }
            }
        }
    }
}
