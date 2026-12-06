package com.fenix.apods.extras.handoff

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanDiscoveryNeededTest {

    private val peer = PairedPeer(deviceId = "peer-1", displayName = "Find X8")

    private fun presence(online: Boolean) = mapOf(
        "peer-1" to PeerPresence(
            deviceId = "peer-1",
            displayName = "Find X8",
            isOnline = online,
            lastSeenEpochMs = 0L
        )
    )

    @Test
    fun noPairedPhoneNeverSearches() {
        assertFalse(lanDiscoveryNeeded(emptyList(), emptyMap()))
    }

    @Test
    fun pairedPhoneAlreadyConnectedSkipsSearch() {
        assertFalse(lanDiscoveryNeeded(listOf(peer), presence(online = true)))
    }

    @Test
    fun pairedPhoneUnreachableSearches() {
        assertTrue(lanDiscoveryNeeded(listOf(peer), presence(online = false)))
        assertTrue(lanDiscoveryNeeded(listOf(peer), emptyMap()))
    }
}
