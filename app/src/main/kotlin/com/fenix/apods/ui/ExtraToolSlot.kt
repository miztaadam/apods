package com.fenix.apods.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Plug-in slots wired progressively by Tasks 7–11 without introducing stubs in `:app`.
 */
enum class ExtraSlotId {
    HEART_RATE,
    LIVE_TRANSLATION,
    HI_RES_RECORDER,
    GESTURES_POSTURE,
    CAMERA_REMOTE,
    PEER_HANDOFF_STATUS,
    PEER_HANDOFF_SETTINGS,
    GEMINI_API_KEY,
    FIND_MY
}

@Immutable
data class ExtraToolDestination(
    val id: ExtraSlotId,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val route: String,
    val content: @Composable (onBack: () -> Unit) -> Unit
)

@Immutable
data class ExtraInlineSlot(
    val id: ExtraSlotId,
    val content: @Composable () -> Unit
)

/**
 * Thread-safe registry allowing `:extras:*` modules to attach cards, routes, and inline status
 * widgets to `Pods`, `Audio`, `Tools`, and `Settings` at startup.
 */
object ExtraToolRegistry {
    private val _toolDestinations = MutableStateFlow<Map<ExtraSlotId, ExtraToolDestination>>(emptyMap())
    val toolDestinations: StateFlow<Map<ExtraSlotId, ExtraToolDestination>> = _toolDestinations.asStateFlow()

    private val _inlineSlots = MutableStateFlow<Map<ExtraSlotId, ExtraInlineSlot>>(emptyMap())
    val inlineSlots: StateFlow<Map<ExtraSlotId, ExtraInlineSlot>> = _inlineSlots.asStateFlow()

    fun registerTool(destination: ExtraToolDestination) {
        _toolDestinations.update { current ->
            LinkedHashMap(current).apply { put(destination.id, destination) }
        }
    }

    fun registerInline(slot: ExtraInlineSlot) {
        _inlineSlots.update { current ->
            LinkedHashMap(current).apply { put(slot.id, slot) }
        }
    }
}
