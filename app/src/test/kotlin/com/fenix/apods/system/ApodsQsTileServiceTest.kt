package com.fenix.apods.system

import com.fenix.apods.protocol.model.ListeningMode
import org.junit.Assert.assertEquals
import org.junit.Test

class ApodsQsTileServiceTest {

    @Test
    fun testNextCycleModeAdvancesCleanlyWithAndWithoutOffMode() {
        assertEquals(
            ListeningMode.TRANSPARENCY,
            ApodsQsTileService.nextCycleMode(
                currentMode = ListeningMode.ANC,
                pendingMode = null,
                allowOffMode = false
            )
        )
        assertEquals(
            ListeningMode.ANC,
            ApodsQsTileService.nextCycleMode(
                currentMode = ListeningMode.ADAPTIVE,
                pendingMode = null,
                allowOffMode = false
            )
        )
        assertEquals(
            ListeningMode.OFF,
            ApodsQsTileService.nextCycleMode(
                currentMode = ListeningMode.ADAPTIVE,
                pendingMode = null,
                allowOffMode = true
            )
        )
        assertEquals(
            ListeningMode.ANC,
            ApodsQsTileService.nextCycleMode(
                currentMode = ListeningMode.OFF,
                pendingMode = null,
                allowOffMode = true
            )
        )
    }

    @Test
    fun testNextCycleModeUsesPendingModeOnRapidTapAndRecoversFromHiddenOffMode() {
        assertEquals(
            ListeningMode.ADAPTIVE,
            ApodsQsTileService.nextCycleMode(
                currentMode = ListeningMode.ANC,
                pendingMode = ListeningMode.TRANSPARENCY,
                allowOffMode = false
            )
        )
        assertEquals(
            ListeningMode.ANC,
            ApodsQsTileService.nextCycleMode(
                currentMode = ListeningMode.OFF,
                pendingMode = null,
                allowOffMode = false
            )
        )
    }
}
