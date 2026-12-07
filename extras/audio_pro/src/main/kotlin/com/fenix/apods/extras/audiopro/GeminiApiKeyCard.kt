package com.fenix.apods.extras.audiopro

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.VerifiedUser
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
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.fenix.apods.engine.store.MagicKeyStore
import com.fenix.apods.extras.audiopro.translation.LiveTranslationCoordinator
import kotlinx.coroutines.CancellationException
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
    val haptics = LocalHapticFeedback.current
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
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val emeraldColor = if (isDark) KeyConfiguredGreen else Color(0xFF1B8A3A)
    val topSpecular = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f)
    val bottomBorder = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
    val borderBrush = remember(topSpecular, bottomBorder) {
        Brush.verticalGradient(listOf(topSpecular, bottomBorder))
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, borderBrush),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = "CLOUD VOICE CREDENTIAL",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                        ),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Gemini Live API Key",
                        style = MaterialTheme.typography.titleMedium,
                        // Wraps rather than truncates: the Keystore badge shares this row.
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = if (isConfigured) {
                        emeraldColor.copy(alpha = 0.16f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isConfigured) {
                            emeraldColor.copy(alpha = 0.34f)
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isConfigured) {
                            Icon(
                                imageVector = Icons.Rounded.VerifiedUser,
                                contentDescription = null,
                                tint = emeraldColor,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                        }
                        Text(
                            text = if (isConfigured) "Encrypted in Keystore" else "Not Set",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = if (isConfigured) {
                                emeraldColor
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (isConfigured) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        emeraldColor.copy(alpha = 0.28f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = emeraldColor,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = maskApiKey(savedKey.orEmpty()),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum"
                                ),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Text(
                            text = "Auto → Gemini Live",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Text(
                    text = "Optional AI Studio key for Gemini Live voice-to-voice translation. Without a key, Auto mode uses Offline ML Kit.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = draftKey,
                onValueChange = { draftKey = it },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                label = { Text("Paste Gemini API Key") },
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii
                ),
                visualTransformation = if (revealDraft) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                ),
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

            AnimatedVisibility(
                visible = !statusText.isNullOrBlank(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Text(
                    text = statusText.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        val cleaned = draftKey.trim()
                        if (cleaned.isEmpty() || isBusy) return@Button
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                statusText = "Failed to save key: ${t.message ?: "keystore error"}"
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                    enabled = !isBusy && draftKey.isNotBlank(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                ) {
                    Text("Save Key", style = MaterialTheme.typography.labelLarge)
                }
                if (isConfigured) {
                    OutlinedButton(
                        onClick = {
                            if (isBusy) return@OutlinedButton
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            isBusy = true
                            scope.launch {
                                try {
                                    keyStore.deleteSecret(LiveTranslationCoordinator.GEMINI_API_KEY_SECRET_NAME)
                                    savedKey = null
                                    draftKey = ""
                                    statusText = "Cleared Gemini API key — Auto uses offline ML Kit"
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (t: Throwable) {
                                    statusText = "Failed to clear key: ${t.message ?: "keystore error"}"
                                } finally {
                                    isBusy = false
                                }
                            }
                        },
                        enabled = !isBusy,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp)
                    ) {
                        Text("Clear", style = MaterialTheme.typography.labelLarge)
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
