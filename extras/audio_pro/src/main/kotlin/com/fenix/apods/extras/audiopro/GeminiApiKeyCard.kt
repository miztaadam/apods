package com.fenix.apods.extras.audiopro

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.fenix.apods.engine.store.MagicKeyStore
import com.fenix.apods.extras.audiopro.translation.LiveTranslationCoordinator
import kotlinx.coroutines.launch

private val KeyConfiguredGreen = Color(0xFF30D158)

/**
 * Inline Settings card storing and clearing Operator's Gemini Live API key inside Keystore-backed
 * [MagicKeyStore] (`gemini_api_key`).
 */
@Composable
fun GeminiApiKeyCard(
    keyStore: MagicKeyStore,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var savedKey by remember { mutableStateOf<String?>(null) }
    var draftKey by remember { mutableStateOf("") }
    var revealDraft by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    LaunchedEffect(keyStore) {
        savedKey = runCatching {
            keyStore.getSecret(LiveTranslationCoordinator.GEMINI_API_KEY_SECRET_NAME)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    val isConfigured = !savedKey.isNullOrBlank()

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Gemini Live API Key", style = MaterialTheme.typography.titleMedium)
                }

                Surface(
                    shape = CircleShape,
                    color = if (isConfigured) {
                        KeyConfiguredGreen.copy(alpha = 0.16f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Text(
                        text = if (isConfigured) "Configured" else "Not Set",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isConfigured) {
                            KeyConfiguredGreen
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (isConfigured) {
                    "Active key: ${maskApiKey(savedKey.orEmpty())} (encrypted in Android Keystore). Auto mode uses Gemini Live."
                } else {
                    "Optional: enter an AI Studio Gemini API key for Gemini Live voice-to-voice translation. Without a key, Auto mode uses offline ML Kit."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = draftKey,
                onValueChange = { draftKey = it },
                singleLine = true,
                label = { Text("Paste Gemini API Key") },
                visualTransformation = if (revealDraft) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(onClick = { revealDraft = !revealDraft }) {
                        Icon(
                            imageVector = if (revealDraft) {
                                Icons.Rounded.VisibilityOff
                            } else {
                                Icons.Rounded.Visibility
                            },
                            contentDescription = if (revealDraft) "Hide API key" else "Show API key"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            if (!statusText.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = statusText.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        val cleaned = draftKey.trim()
                        if (cleaned.isEmpty() || isBusy) return@Button
                        isBusy = true
                        scope.launch {
                            try {
                                keyStore.putSecret(
                                    LiveTranslationCoordinator.GEMINI_API_KEY_SECRET_NAME,
                                    cleaned
                                )
                                savedKey = cleaned
                                draftKey = ""
                                statusText = "Saved Gemini API key to encrypted Keystore"
                            } catch (t: Throwable) {
                                statusText = "Failed to save key: ${t.message ?: "keystore error"}"
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                    enabled = !isBusy && draftKey.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Save Key")
                }
                if (isConfigured) {
                    OutlinedButton(
                        onClick = {
                            if (isBusy) return@OutlinedButton
                            isBusy = true
                            scope.launch {
                                try {
                                    keyStore.deleteSecret(LiveTranslationCoordinator.GEMINI_API_KEY_SECRET_NAME)
                                    savedKey = null
                                    draftKey = ""
                                    statusText = "Cleared Gemini API key — Auto uses offline ML Kit"
                                } catch (t: Throwable) {
                                    statusText = "Failed to clear key: ${t.message ?: "keystore error"}"
                                } finally {
                                    isBusy = false
                                }
                            }
                        },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Clear")
                    }
                }
            }
        }
    }
}

private fun maskApiKey(key: String): String {
    val trimmed = key.trim()
    if (trimmed.length <= 8) return "••••"
    return "${trimmed.take(4)}••••${trimmed.takeLast(4)}"
}
