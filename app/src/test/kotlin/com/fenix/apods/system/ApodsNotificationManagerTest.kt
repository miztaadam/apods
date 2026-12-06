package com.fenix.apods.system

import com.fenix.apods.protocol.model.ListeningMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApodsNotificationManagerTest {

    @Test
    fun testNotificationActionModesNeverExceedThreeAndIncludeOffWhenAllowed() {
        for (active in ListeningMode.entries) {
            val withOff = ApodsNotificationManager.notificationActionModes(
                listeningMode = active,
                allowOffMode = true
            )
            assertTrue("Android caps notification actions at 3", withOff.size <= 3)
            assertEquals(3, withOff.size)
            assertFalse("Active mode should be omitted so all other modes fit in 3 slots", active in withOff)
            if (active != ListeningMode.OFF) {
                assertTrue("Off action must stay reachable when allowOffMode=true", ListeningMode.OFF in withOff)
            }
        }

        val withoutOff = ApodsNotificationManager.notificationActionModes(
            listeningMode = ListeningMode.ANC,
            allowOffMode = false
        )
        assertEquals(
            listOf(ListeningMode.ANC, ListeningMode.TRANSPARENCY, ListeningMode.ADAPTIVE),
            withoutOff
        )
    }
}
