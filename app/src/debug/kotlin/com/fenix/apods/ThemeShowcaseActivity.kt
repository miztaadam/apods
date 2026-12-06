package com.fenix.apods

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import com.fenix.apods.engine.audio.PhoneEqualizer
import com.fenix.apods.engine.audio.ProfileDriverTier
import com.fenix.apods.engine.audio.ProfileResult
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.EarDetectionPolicy
import com.fenix.apods.engine.transport.CommandResult
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.engine.transport.PacketLogEntry
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.CustomEq
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.EarPlacement
import com.fenix.apods.protocol.model.HeadphoneAccommodation
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.protocol.model.PodComponent
import com.fenix.apods.ui.theme.ApodsTheme
import com.fenix.apods.ui.theme.ApodsThemeStyle
import com.fenix.apods.ui.theme.rememberApodsThemeStyle
import com.fenix.apods.viewmodel.ApodsActions
import com.fenix.apods.viewmodel.ApodsViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Debug builds only: draws the app with made-up AirPods data so each theme can be looked at and
 * screenshotted without real earbuds.
 *
 *     adb shell am start -n com.fenix.apods/.ThemeShowcaseActivity --es theme EMBER --es route settings --es mode dark
 */
class ThemeShowcaseActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val theme = intent.getStringExtra(EXTRA_THEME)?.let(ApodsThemeStyle::fromKey)
        val route = intent.getStringExtra(EXTRA_ROUTE)
        val mode = intent.getStringExtra(EXTRA_MODE)
        val viewModel = ApodsViewModel(DemoApodsActions())
        setContent {
            val dark = when (mode) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            ApodsTheme(darkTheme = dark, style = theme ?: rememberApodsThemeStyle()) {
                ApodsRoot(
                    viewModel = viewModel,
                    setupComplete = true,
                    pendingExtraRoute = null,
                    onConsumedExtraRoute = {},
                    onOpenOnboarding = {},
                    startTabRoute = route ?: "pods"
                )
            }
        }
    }

    private companion object {
        const val EXTRA_THEME = "theme"
        const val EXTRA_ROUTE = "route"
        const val EXTRA_MODE = "mode"
    }
}

internal class DemoApodsActions : ApodsActions {
    private val _snapshot = MutableStateFlow(
        ApodsSnapshot(
            targetMac = "00:00:00:00:00:00",
            targetName = "AirPods Pro 3",
            connectionPhase = ConnectionPhase.READY,
            leftBattery = reading(PodComponent.LEFT, 84, ChargeStatus.DISCHARGING),
            rightBattery = reading(PodComponent.RIGHT, 79, ChargeStatus.DISCHARGING),
            caseBattery = reading(PodComponent.CASE, 62, ChargeStatus.CHARGING),
            leftPlacement = EarPlacement.IN_EAR,
            rightPlacement = EarPlacement.IN_EAR,
            listeningMode = ListeningMode.ANC,
            conversationAwarenessEnabled = true,
            personalizedVolume = true,
            customEq = CustomEq(enabled = true, low = 58, mid = 50, high = 62)
        )
    )
    override val snapshot: StateFlow<ApodsSnapshot> = _snapshot.asStateFlow()
    override val diagnostics: StateFlow<List<PacketLogEntry>> = MutableStateFlow(emptyList())
    override val events: SharedFlow<AacpEvent> = MutableSharedFlow<AacpEvent>().asSharedFlow()
    override val confirmedControls: StateFlow<Map<ControlId, ByteArray>> = MutableStateFlow(emptyMap())
    override val phoneEq: StateFlow<PhoneEqualizer.State> = MutableStateFlow(
        PhoneEqualizer.State(CustomEq(enabled = false, low = 50, mid = 50, high = 50), attachedSessions = 0)
    )
    override var earDetectionPolicy: EarDetectionPolicy = EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
    override var autoConnectEnabled: Boolean = true
    override var shizukuFallbackEnabled: Boolean = false

    override suspend fun connect(): ProfileResult = ProfileResult.Connected(ProfileDriverTier.DIRECT_A2DP)
    override suspend fun disconnect(): ProfileResult = ProfileResult.Disconnected(ProfileDriverTier.DIRECT_A2DP)

    override suspend fun setListeningMode(mode: ListeningMode): CommandResult {
        _snapshot.value = _snapshot.value.copy(listeningMode = mode)
        return CommandResult.Confirmed(byteArrayOf(mode.wireByte))
    }

    override suspend fun setAdaptiveStrength(strength: Int) = update { copy(adaptiveStrength = strength) }
    override suspend fun setConversationAwareness(enabled: Boolean) = update { copy(conversationAwarenessEnabled = enabled) }
    override suspend fun setPersonalizedVolume(enabled: Boolean) = update { copy(personalizedVolume = enabled) }
    override suspend fun setOneBudAnc(enabled: Boolean) = update { copy(oneBudAnc = enabled) }
    override suspend fun setAllowOffMode(enabled: Boolean) = update { copy(allowOffMode = enabled) }
    override suspend fun setSleepDetection(enabled: Boolean) = update { copy(sleepDetectionEnabled = enabled) }
    override suspend fun setPpe(enabled: Boolean, capLevel: Int) = update { copy(ppeEnabled = enabled, ppeCapLevel = capLevel) }
    override suspend fun setPpeCapLevel(capLevel: Int) = update { copy(ppeCapLevel = capLevel) }
    override suspend fun setDynamicEndOfCharge(enabled: Boolean) = update { copy(dynamicEndOfCharge = enabled) }
    override fun setPhoneEq(eq: CustomEq) = Unit
    override suspend fun setHeadphoneAccommodation(accommodation: HeadphoneAccommodation): Boolean = true
    override suspend fun renameAirPods(name: String): Boolean = true
    override suspend fun setControl(id: ControlId, value: ByteArray): CommandResult = CommandResult.Confirmed(value)
    override fun selectTargetDevice(mac: String, name: String) = Unit
    override fun dismissErrorBanner() = Unit

    private fun update(transform: ApodsSnapshot.() -> ApodsSnapshot): CommandResult {
        _snapshot.value = _snapshot.value.transform()
        return CommandResult.Confirmed(byteArrayOf(0x01))
    }

    private companion object {
        fun reading(component: PodComponent, level: Int, status: ChargeStatus) =
            BatteryReading(component, level, status, DataSource.AACP, timestampElapsedMs = 0L)
    }
}
