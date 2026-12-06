package com.fenix.apods.engine.audio

import com.fenix.apods.engine.store.EarDetectionPolicy
import com.fenix.apods.engine.store.MonotonicClock
import com.fenix.apods.protocol.model.EarPlacement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class EarDetectionAudioControllerTest {

    private class FakeClock(var elapsedMs: Long = 1_000L) : MonotonicClock {
        override fun elapsedRealtimeMs(): Long = elapsedMs
    }

    private class FakeMediaPlaybackBridge : MediaPlaybackBridge {
        var musicActive: Boolean = false
        var currentVolume: Int = 12
        var maxVolume: Int = 15
        var inVoiceCall: Boolean = false

        var pauseCount: Int = 0
        var playCount: Int = 0
        var routeEarpieceCount: Int = 0
        var routeBluetoothCount: Int = 0
        val setVolumeHistory = mutableListOf<Int>()

        override fun isMusicActive(): Boolean = musicActive
        override fun sendPause() {
            pauseCount++
            musicActive = false
        }

        override fun sendPlay() {
            playCount++
            musicActive = true
        }

        override fun getMusicVolume(): Int = currentVolume
        override fun getMaxMusicVolume(): Int = maxVolume
        override fun setMusicVolume(index: Int) {
            currentVolume = index.coerceIn(0, maxVolume)
            setVolumeHistory.add(currentVolume)
        }

        override fun isInVoiceCall(): Boolean = inVoiceCall
        override fun routeCallToEarpiece() {
            routeEarpieceCount++
        }

        override fun routeCallToBluetooth() {
            routeBluetoothCount++
        }
    }

    @Test
    fun testEarRemovalPausesMediaAndReinsertResumesOnlyIfApodsPausedIt() {
        val clock = FakeClock(elapsedMs = 1_000L)
        val bridge = FakeMediaPlaybackBridge()
        val controller = EarDetectionAudioController(bridge, clock, resumeWindowMs = 300_000L)

        // 1. Both buds start in ear while music is actively playing.
        bridge.musicActive = true
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(0, bridge.pauseCount)

        // Removing 1 bud pauses playback under PAUSE_ON_SINGLE_REMOVAL.
        clock.elapsedMs = 2_000L
        controller.onEarPlacementChanged(
            EarPlacement.OUT_OF_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(1, bridge.pauseCount)
        assertEquals(0, bridge.playCount)

        // Reinserting within 5 minutes resumes playback because Apods paused it.
        clock.elapsedMs = 60_000L
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(1, bridge.playCount)

        // Removing first bud pauses, removing second bud immediately after keeps pausedByApods intact
        // so reinserting both buds still resumes playback cleanly.
        clock.elapsedMs = 62_000L
        controller.onEarPlacementChanged(
            EarPlacement.OUT_OF_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(2, bridge.pauseCount)
        clock.elapsedMs = 63_000L
        controller.onEarPlacementChanged(
            EarPlacement.OUT_OF_EAR,
            EarPlacement.OUT_OF_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(2, bridge.pauseCount)
        clock.elapsedMs = 65_000L
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.OUT_OF_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(1, bridge.playCount)
        clock.elapsedMs = 66_000L
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(2, bridge.playCount)

        // 2. If user manually paused BEFORE removing buds, reinsertion must NOT resume!
        bridge.musicActive = false
        clock.elapsedMs = 70_000L
        controller.onEarPlacementChanged(
            EarPlacement.OUT_OF_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(2, bridge.pauseCount)
        clock.elapsedMs = 75_000L
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(2, bridge.playCount)

        // 3. Resume window (> 5 minutes) expires without unexpected playback start.
        bridge.musicActive = true
        clock.elapsedMs = 80_000L
        controller.onEarPlacementChanged(
            EarPlacement.OUT_OF_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(3, bridge.pauseCount)
        clock.elapsedMs = 80_000L + 300_001L
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(2, bridge.playCount)

        // 4. PAUSE_ON_BOTH_REMOVED does not pause when 1 bud stays in ear; pauses only when both out.
        bridge.musicActive = true
        clock.elapsedMs = 400_000L
        controller.onEarPlacementChanged(
            EarPlacement.OUT_OF_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_BOTH_REMOVED
        )
        assertEquals(3, bridge.pauseCount)
        controller.onEarPlacementChanged(
            EarPlacement.OUT_OF_EAR,
            EarPlacement.OUT_OF_EAR,
            EarDetectionPolicy.PAUSE_ON_BOTH_REMOVED
        )
        assertEquals(4, bridge.pauseCount)

        // Reinserting a bud resumes playback.
        clock.elapsedMs = 405_000L
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.OUT_OF_EAR,
            EarDetectionPolicy.PAUSE_ON_BOTH_REMOVED
        )
        assertEquals(3, bridge.playCount)

        // 5. Active voice call routes to earpiece when both buds removed and back to Bluetooth on reinsert.
        bridge.musicActive = false
        bridge.inVoiceCall = true
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        controller.onEarPlacementChanged(
            EarPlacement.OUT_OF_EAR,
            EarPlacement.OUT_OF_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(1, bridge.routeEarpieceCount)
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.OUT_OF_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(1, bridge.routeBluetoothCount)
    }

    @Test
    fun testConversationalAwarenessDucksAndRestoresVolume() {
        val clock = FakeClock()
        val bridge = FakeMediaPlaybackBridge().apply {
            currentVolume = 12
            maxVolume = 15
        }
        val controller = EarDetectionAudioController(bridge, clock)

        // Speaking starts (level = 1): saves 12 and ducks to ~25% (3).
        controller.onConversationLevelChanged(1)
        assertEquals(3, bridge.currentVolume)

        // Repeated speaking packets while already ducked do NOT re-capture ducked volume as pre-duck!
        controller.onConversationLevelChanged(2)
        assertEquals(3, bridge.currentVolume)

        // Speaking stops (level = 9): restores saved volume 12.
        controller.onConversationLevelChanged(9)
        assertEquals(12, bridge.currentVolume)

        // If user manually changes volume while ducked, restoring must NOT clobber user's manual level.
        controller.onConversationLevelChanged(1)
        assertEquals(3, bridge.currentVolume)
        bridge.currentVolume = 7 // Manual volume adjustment by user
        controller.onConversationLevelChanged(9)
        assertEquals(7, bridge.currentVolume)
    }

    @Test
    fun testSleepDetectionPausesActivePlayback() {
        val clock = FakeClock()
        val bridge = FakeMediaPlaybackBridge()
        val controller = EarDetectionAudioController(bridge, clock)

        // No-op when music is already paused.
        bridge.musicActive = false
        controller.onSleepDetected()
        assertEquals(0, bridge.pauseCount)

        // Pauses cleanly when music is active.
        bridge.musicActive = true
        controller.onSleepDetected()
        assertEquals(1, bridge.pauseCount)

        // Sleep pause must NOT trigger auto-resume on subsequent ear placement reconfirmation.
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(0, bridge.playCount)
    }

    @Test
    fun testOpticalSensorBounceWhilePlayerIsPausingPreservesAutoResume() {
        val clock = FakeClock(elapsedMs = 10_000L)
        // Simulate real Android MediaSession async pause lag: sendPause() does NOT flip
        // isMusicActive() to false synchronously until ~50ms later.
        val bridge = object : MediaPlaybackBridge {
            var musicActive = true
            var pauseCount = 0
            var playCount = 0
            override fun isMusicActive(): Boolean = musicActive
            override fun sendPause() {
                pauseCount++
            }
            override fun sendPlay() {
                playCount++
                musicActive = true
            }
            override fun getMusicVolume(): Int = 10
            override fun getMaxMusicVolume(): Int = 15
            override fun setMusicVolume(index: Int) = Unit
            override fun isInVoiceCall(): Boolean = false
            override fun routeCallToEarpiece() = Unit
            override fun routeCallToBluetooth() = Unit
        }
        val controller = EarDetectionAudioController(bridge, clock, resumeWindowMs = 300_000L)

        // Baseline: both buds in ear, YouTube Music playing.
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )

        // t=10_000: Bud pulled out (2 -> 1) -> sendPause() fires, player still settling.
        controller.onEarPlacementChanged(
            EarPlacement.OUT_OF_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(1, bridge.pauseCount)

        // t=10_050: 50ms optical ear-sensor bounce (1 -> 2) while musicActive is still true!
        clock.elapsedMs = 10_050L
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(0, bridge.playCount)

        // t=10_060: Player finishes transitioning to PAUSED.
        bridge.musicActive = false

        // t=10_230: Bud finishes leaving ear (2 -> 1).
        clock.elapsedMs = 10_230L
        controller.onEarPlacementChanged(
            EarPlacement.OUT_OF_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(1, bridge.pauseCount)

        // t=14_000: User puts bud back in ear (1 -> 2) -> MUST auto-resume playback!
        clock.elapsedMs = 14_000L
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(1, bridge.playCount)
        assertEquals(EarPlacement.IN_CASE, EarPlacement.fromWireByte(0x03))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun testQuickRemoveAndReinsertWithinDebounceStillAutoResumesAfterSettle() = runTest {
        val clock = FakeClock(elapsedMs = 10_000L)
        val bridge = FakeMediaPlaybackBridge().apply { musicActive = true }
        val controller = EarDetectionAudioController(
            bridge = bridge,
            clock = clock,
            resumeWindowMs = 300_000L,
            scope = this
        )

        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )

        // Pull Left bud out (2 -> 1) -> pauses immediately.
        controller.onEarPlacementChanged(
            EarPlacement.OUT_OF_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(1, bridge.pauseCount)

        // Put Left bud straight back in 200ms later (< 350ms debounce) and keep it in!
        clock.elapsedMs = 10_200L
        controller.onEarPlacementChanged(
            EarPlacement.IN_EAR,
            EarPlacement.IN_EAR,
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        )
        assertEquals(0, bridge.playCount)

        // After 450ms settle timer, both buds are still in ear -> deferred auto-resume fires!
        clock.elapsedMs = 10_650L
        advanceTimeBy(450L)
        runCurrent()
        assertEquals(1, bridge.playCount)
    }

    @Test
    fun testBothBudsOutLongerThan15SecondsDoesNotAutoResume() {
        // Apple rule: with both buds removed, playback resumes only if one returns within 15s.
        // Mirrors the 06:27 X10 trace: Left out (pause) -> Right out -> case -> back after ~16s.
        val clock = FakeClock(elapsedMs = 1_000L)
        val bridge = FakeMediaPlaybackBridge()
        val controller = EarDetectionAudioController(bridge, clock, resumeWindowMs = 300_000L)
        val policy = EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL

        bridge.musicActive = true
        controller.onEarPlacementChanged(EarPlacement.IN_EAR, EarPlacement.IN_EAR, policy)
        clock.elapsedMs = 2_000L
        controller.onEarPlacementChanged(EarPlacement.OUT_OF_EAR, EarPlacement.IN_EAR, policy)
        assertEquals(1, bridge.pauseCount)

        clock.elapsedMs = 4_000L
        controller.onEarPlacementChanged(EarPlacement.IN_CASE, EarPlacement.OUT_OF_EAR, policy)
        clock.elapsedMs = 5_000L
        controller.onEarPlacementChanged(EarPlacement.IN_CASE, EarPlacement.IN_CASE, policy)

        // First bud back in ear 16s after both left the ears -> window missed.
        clock.elapsedMs = 20_001L
        controller.onEarPlacementChanged(EarPlacement.IN_EAR, EarPlacement.OUT_OF_EAR, policy)
        clock.elapsedMs = 22_000L
        controller.onEarPlacementChanged(EarPlacement.IN_EAR, EarPlacement.IN_EAR, policy)

        assertEquals(0, bridge.playCount)
    }

    @Test
    fun testBothBudsOutButOneBackWithin15SecondsStillAutoResumes() {
        val clock = FakeClock(elapsedMs = 1_000L)
        val bridge = FakeMediaPlaybackBridge()
        val controller = EarDetectionAudioController(bridge, clock, resumeWindowMs = 300_000L)
        val policy = EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL

        bridge.musicActive = true
        controller.onEarPlacementChanged(EarPlacement.IN_EAR, EarPlacement.IN_EAR, policy)
        clock.elapsedMs = 2_000L
        controller.onEarPlacementChanged(EarPlacement.OUT_OF_EAR, EarPlacement.IN_EAR, policy)
        clock.elapsedMs = 4_000L
        controller.onEarPlacementChanged(EarPlacement.OUT_OF_EAR, EarPlacement.OUT_OF_EAR, policy)

        // One bud back 14s after both out (inside the window), the second follows 10s later.
        clock.elapsedMs = 18_000L
        controller.onEarPlacementChanged(EarPlacement.IN_EAR, EarPlacement.OUT_OF_EAR, policy)
        clock.elapsedMs = 28_000L
        controller.onEarPlacementChanged(EarPlacement.IN_EAR, EarPlacement.IN_EAR, policy)

        assertEquals(1, bridge.playCount)
    }
}
