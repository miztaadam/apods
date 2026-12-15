package com.fenix.apods.engine

import com.fenix.apods.engine.ble.BleScanPriority
import com.fenix.apods.engine.transport.ConnectionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DesiredBleScanPriorityTest {

    private fun priority(
        phase: ConnectionPhase,
        autoConnectEnabled: Boolean = false,
        screenInteractive: Boolean = false,
        appForegroundActive: Boolean = false,
        presenceBoostActive: Boolean = false,
        radarHighPriorityRequested: Boolean = false
    ) = desiredBleScanPriority(
        phase = phase,
        autoConnectEnabled = autoConnectEnabled,
        radarHighPriorityRequested = radarHighPriorityRequested,
        appForegroundActive = appForegroundActive,
        presenceBoostActive = presenceBoostActive,
        screenInteractive = screenInteractive
    )

    @Test
    fun manualConnectModeStopsBackgroundBleScanEvenWithScreenOn() {
        for (phase in listOf(ConnectionPhase.DISCONNECTED, ConnectionPhase.BLE_NEARBY, ConnectionPhase.RECONNECTING)) {
            assertNull(phase.name, priority(phase, autoConnectEnabled = false, screenInteractive = true))
            assertNull(phase.name, priority(phase, autoConnectEnabled = false, screenInteractive = false))
            assertNull(phase.name, priority(phase, autoConnectEnabled = false, presenceBoostActive = true))
        }
    }

    @Test
    fun manualConnectModeUsesBalancedOnlyWhileAppIsOpen() {
        assertEquals(
            BleScanPriority.BALANCED,
            priority(ConnectionPhase.DISCONNECTED, autoConnectEnabled = false, appForegroundActive = true)
        )
    }

    @Test
    fun autoConnectModeUsesBalancedOnScreenOnAndLowPowerOnScreenOff() {
        for (phase in listOf(ConnectionPhase.DISCONNECTED, ConnectionPhase.BLE_NEARBY, ConnectionPhase.RECONNECTING)) {
            assertEquals(phase.name, BleScanPriority.BALANCED, priority(phase, autoConnectEnabled = true, screenInteractive = true))
            assertEquals(phase.name, BleScanPriority.LOW_POWER, priority(phase, autoConnectEnabled = true, screenInteractive = false))
        }
    }

    @Test
    fun connectingOrConnectedStopsBleScanEvenWithScreenOnAndAppOpen() {
        for (phase in listOf(
            ConnectionPhase.CONNECTING_AUDIO,
            ConnectionPhase.CONNECTING_AACP,
            ConnectionPhase.HANDSHAKING,
            ConnectionPhase.READY
        )) {
            assertNull(
                phase.name,
                priority(phase, autoConnectEnabled = true, screenInteractive = true, appForegroundActive = true)
            )
        }
    }

    @Test
    fun radarAlwaysWinsAndAutoConnectForegroundOrBoostGiveHighAccuracy() {
        assertEquals(BleScanPriority.HIGH_ACCURACY, priority(ConnectionPhase.READY, radarHighPriorityRequested = true))
        assertEquals(BleScanPriority.HIGH_ACCURACY, priority(ConnectionPhase.DISCONNECTED, autoConnectEnabled = false, radarHighPriorityRequested = true))
        assertEquals(BleScanPriority.HIGH_ACCURACY, priority(ConnectionPhase.DISCONNECTED, autoConnectEnabled = true, appForegroundActive = true))
        assertEquals(BleScanPriority.HIGH_ACCURACY, priority(ConnectionPhase.DISCONNECTED, autoConnectEnabled = true, presenceBoostActive = true))
    }
}
