package com.fenix.apods.engine

import com.fenix.apods.engine.ble.BleScanPriority
import com.fenix.apods.engine.transport.ConnectionPhase
import org.junit.Assert.assertEquals
import org.junit.Test

class DesiredBleScanPriorityTest {

    private fun priority(
        phase: ConnectionPhase,
        screenInteractive: Boolean = false,
        appForegroundActive: Boolean = false,
        presenceBoostActive: Boolean = false,
        radarHighPriorityRequested: Boolean = false
    ) = desiredBleScanPriority(
        phase = phase,
        radarHighPriorityRequested = radarHighPriorityRequested,
        appForegroundActive = appForegroundActive,
        presenceBoostActive = presenceBoostActive,
        screenInteractive = screenInteractive
    )

    @Test
    fun screenOnWhileNotConnectedScansAtFullDuty() {
        for (phase in listOf(ConnectionPhase.DISCONNECTED, ConnectionPhase.BLE_NEARBY, ConnectionPhase.RECONNECTING)) {
            assertEquals(phase.name, BleScanPriority.HIGH_ACCURACY, priority(phase, screenInteractive = true))
        }
    }

    @Test
    fun screenOffWhileNotConnectedStaysBalanced() {
        assertEquals(BleScanPriority.BALANCED, priority(ConnectionPhase.DISCONNECTED))
    }

    @Test
    fun connectingOrConnectedStaysLowPowerEvenWithScreenOn() {
        for (phase in listOf(
            ConnectionPhase.CONNECTING_AUDIO,
            ConnectionPhase.CONNECTING_AACP,
            ConnectionPhase.HANDSHAKING,
            ConnectionPhase.READY
        )) {
            assertEquals(
                phase.name,
                BleScanPriority.LOW_POWER,
                priority(phase, screenInteractive = true, appForegroundActive = true)
            )
        }
    }

    @Test
    fun radarAlwaysWinsAndForegroundOrBoostStillGiveFullDuty() {
        assertEquals(BleScanPriority.HIGH_ACCURACY, priority(ConnectionPhase.READY, radarHighPriorityRequested = true))
        assertEquals(BleScanPriority.HIGH_ACCURACY, priority(ConnectionPhase.DISCONNECTED, appForegroundActive = true))
        assertEquals(BleScanPriority.HIGH_ACCURACY, priority(ConnectionPhase.DISCONNECTED, presenceBoostActive = true))
    }
}
