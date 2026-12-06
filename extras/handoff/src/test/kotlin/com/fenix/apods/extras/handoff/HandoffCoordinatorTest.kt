package com.fenix.apods.extras.handoff

import com.fenix.apods.engine.audio.ProfileDriverTier
import com.fenix.apods.engine.audio.ProfileResult
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.MonotonicClock
import com.fenix.apods.engine.transport.ConnectionPhase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HandoffCoordinatorTest {

    private class InMemoryHandoffSecretStore : HandoffSecretStore {
        val secrets = LinkedHashMap<String, String>()

        override suspend fun putSecret(key: String, value: String) {
            secrets[key] = value
        }

        override suspend fun getSecret(key: String): String? = secrets[key]

        override suspend fun deleteSecret(key: String) {
            secrets.remove(key)
        }
    }

    private class InMemoryPeerConfigPersistence(
        override var localDeviceId: String,
        override var localDeviceName: String,
        override var handoffEnabled: Boolean = true,
        override var customAdvertiseIp: String = "100.64.0.10",
        initialPeers: List<PairedPeer> = emptyList(),
        initialIgnored: Set<String> = emptySet()
    ) : PeerConfigPersistence {
        private var peers: List<PairedPeer> = initialPeers
        private var ignored: Set<String> = initialIgnored

        override fun loadPeers(): List<PairedPeer> = peers

        override fun savePeers(peers: List<PairedPeer>) {
            this.peers = peers.toList()
        }

        override fun loadIgnoredPackages(): Set<String> = ignored

        override fun saveIgnoredPackages(packages: Set<String>) {
            this.ignored = packages.toSet()
        }
    }

    private class FakeHandoffEngineBridge(
        initialPhase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
        var inVoiceCall: Boolean = false,
        mac: String = "AA:BB:CC:DD:EE:FF"
    ) : HandoffEngineBridge {
        private val _snapshot = MutableStateFlow(
            ApodsSnapshot(
                targetMac = mac,
                targetName = "AirPods Pro 3",
                connectionPhase = initialPhase
            )
        )
        override val snapshot: StateFlow<ApodsSnapshot> = _snapshot.asStateFlow()

        var disconnectCalls = 0
        var connectCalls = 0
        var pauseMediaCalls = 0

        fun setPhase(phase: ConnectionPhase) {
            _snapshot.value = _snapshot.value.copy(connectionPhase = phase)
        }

        override suspend fun disconnectForHandoff(): ProfileResult {
            disconnectCalls++
            _snapshot.value = _snapshot.value.copy(
                connectionPhase = ConnectionPhase.DISCONNECTED,
                isHandoffSuppressed = true
            )
            return ProfileResult.Disconnected(ProfileDriverTier.DIRECT_A2DP)
        }

        override suspend fun connectForHandoff(): ProfileResult {
            connectCalls++
            _snapshot.value = _snapshot.value.copy(
                connectionPhase = ConnectionPhase.READY,
                isHandoffSuppressed = false
            )
            return ProfileResult.Connected(ProfileDriverTier.DIRECT_A2DP)
        }

        override fun pauseLocalMedia() {
            pauseMediaCalls++
        }

        override fun isInVoiceCall(): Boolean = inVoiceCall
    }

    private class FakeMediaPlaybackStateProvider(
        initial: PlaybackSample = PlaybackSample(
            isAudioActive = false,
            isMusicVolumeZero = false
        )
    ) : MediaPlaybackStateProvider {
        var sample: PlaybackSample = initial
        private var listener: (() -> Unit)? = null

        override fun currentSample(): PlaybackSample = sample

        override fun registerListener(onChanged: () -> Unit) {
            listener = onChanged
        }

        override fun unregisterListener() {
            listener = null
        }

        fun updateAndNotify(next: PlaybackSample) {
            sample = next
            listener?.invoke()
        }
    }

    private class FakeHandoffNotificationBanner : HandoffNotificationBanner {
        val shownMovedBanners = mutableListOf<Pair<String, String>>()
        var dismissCount = 0

        override fun showMovedToPeer(peerDeviceId: String, peerName: String) {
            shownMovedBanners += peerDeviceId to peerName
        }

        override fun dismissMovedBanner() {
            dismissCount++
        }
    }

    private class InMemoryPeerBus {
        private val transports = LinkedHashMap<String, EndpointTransport>()
        val sentLog = mutableListOf<Pair<String, HandoffMessage>>()

        fun endpointFor(deviceId: String, peers: List<PairedPeer>): PeerTransport {
            return EndpointTransport(deviceId, peers).also {
                transports[deviceId] = it
            }
        }

        inner class EndpointTransport(
            private val ownerId: String,
            initialPeers: List<PairedPeer>
        ) : PeerTransport {
            private val _incoming = MutableSharedFlow<IncomingPeerMessage>(extraBufferCapacity = 64)
            override val incomingMessages: SharedFlow<IncomingPeerMessage> = _incoming.asSharedFlow()

            private val _statuses = MutableStateFlow(
                initialPeers.associate { peer ->
                    peer.deviceId to PeerPresence(
                        deviceId = peer.deviceId,
                        displayName = peer.displayName,
                        isOnline = true,
                        lastSeenEpochMs = 1_700_000_000_000L,
                        activeAddress = peer.tailscaleIp.ifBlank { peer.lanHost }
                    )
                }
            )
            override val peerStatuses: StateFlow<Map<String, PeerPresence>> = _statuses.asStateFlow()

            override suspend fun sendToPeer(peerDeviceId: String, message: HandoffMessage): Boolean {
                sentLog += peerDeviceId to message
                val target = transports[peerDeviceId] ?: return false
                target._incoming.emit(
                    IncomingPeerMessage(
                        message = message,
                        remoteAddress = "100.64.0.99",
                        remotePort = PeerPairingStore.HANDOFF_PORT
                    )
                )
                return true
            }

            override suspend fun broadcast(message: HandoffMessage): Int {
                var delivered = 0
                for ((id, transport) in transports) {
                    if (id != ownerId) {
                        sentLog += id to message
                        transport._incoming.emit(
                            IncomingPeerMessage(
                                message = message,
                                remoteAddress = "100.64.0.99",
                                remotePort = PeerPairingStore.HANDOFF_PORT
                            )
                        )
                        delivered++
                    }
                }
                return delivered
            }

            override fun start() = Unit
            override fun stop() = Unit
        }
    }

    private fun createCoordinatorPair(
        scope: TestScope,
        initialPhaseA: ConnectionPhase = ConnectionPhase.READY,
        initialPhaseB: ConnectionPhase = ConnectionPhase.DISCONNECTED,
        ignoredB: Set<String> = emptySet(),
        baseWallClockMs: Long = 1_700_000_000_000L
    ): PairBundle {
        val clock = MonotonicClock { scope.testScheduler.currentTime }
        val wallClock = { baseWallClockMs + scope.testScheduler.currentTime }

        val peerA = PairedPeer(
            deviceId = "phone-a",
            displayName = "Find X9 Ultra (CPH2841)",
            tailscaleIp = "100.64.0.1"
        )
        val peerB = PairedPeer(
            deviceId = "phone-b",
            displayName = "Find X10 Pro Max (CPH2913)",
            tailscaleIp = "100.64.0.2"
        )

        val storeA = PeerPairingStore(
            persistence = InMemoryPeerConfigPersistence(
                localDeviceId = peerA.deviceId,
                localDeviceName = peerA.displayName,
                customAdvertiseIp = peerA.tailscaleIp,
                initialPeers = listOf(peerB)
            ),
            secretStore = InMemoryHandoffSecretStore()
        )
        val storeB = PeerPairingStore(
            persistence = InMemoryPeerConfigPersistence(
                localDeviceId = peerB.deviceId,
                localDeviceName = peerB.displayName,
                customAdvertiseIp = peerB.tailscaleIp,
                initialPeers = listOf(peerA),
                initialIgnored = ignoredB
            ),
            secretStore = InMemoryHandoffSecretStore()
        )

        val bus = InMemoryPeerBus()
        val transportA = bus.endpointFor(peerA.deviceId, listOf(peerB))
        val transportB = bus.endpointFor(peerB.deviceId, listOf(peerA))

        val engineA = FakeHandoffEngineBridge(initialPhase = initialPhaseA)
        val engineB = FakeHandoffEngineBridge(initialPhase = initialPhaseB)

        val playbackA = FakeMediaPlaybackStateProvider()
        val playbackB = FakeMediaPlaybackStateProvider()

        val bannerA = FakeHandoffNotificationBanner()
        val bannerB = FakeHandoffNotificationBanner()

        val coordA = HandoffCoordinator(
            engineBridge = engineA,
            pairingStore = storeA,
            playbackProvider = playbackA,
            peerTransport = transportA,
            notificationBanner = bannerA,
            scope = scope.backgroundScope,
            clock = clock,
            wallClockEpochMs = wallClock
        )
        val coordB = HandoffCoordinator(
            engineBridge = engineB,
            pairingStore = storeB,
            playbackProvider = playbackB,
            peerTransport = transportB,
            notificationBanner = bannerB,
            scope = scope.backgroundScope,
            clock = clock,
            wallClockEpochMs = wallClock
        )
        coordA.start()
        coordB.start()

        return PairBundle(
            bus = bus,
            engineA = engineA,
            engineB = engineB,
            playbackA = playbackA,
            playbackB = playbackB,
            bannerA = bannerA,
            bannerB = bannerB,
            coordA = coordA,
            coordB = coordB
        )
    }

    private data class PairBundle(
        val bus: InMemoryPeerBus,
        val engineA: FakeHandoffEngineBridge,
        val engineB: FakeHandoffEngineBridge,
        val playbackA: FakeMediaPlaybackStateProvider,
        val playbackB: FakeMediaPlaybackStateProvider,
        val bannerA: FakeHandoffNotificationBanner,
        val bannerB: FakeHandoffNotificationBanner,
        val coordA: HandoffCoordinator,
        val coordB: HandoffCoordinator
    )

    @Test
    fun testHmacRejectsTamperedOrReplayedMessagesAndExpiredTimestamps() {
        val secret = HandoffSigner.generateSecretKey()
        assertEquals(32, secret.size)

        val cache = ReplayNonceCache(maxSize = 512, ttlMs = 60_000L)
        val now = 1_700_000_000_000L
        val original = HandoffMessage(
            type = HandoffMessageType.GRAB_AIRPODS,
            senderDeviceId = "phone-a",
            senderName = "Find X9 Ultra | Test",
            airPodsMac = "AA:BB:CC:DD:EE:FF",
            reason = GrabReason.MEDIA,
            timestampEpochMs = now,
            nonce = HandoffSigner.generateNonce(),
            holdsAudio = false,
            inVoiceCall = false
        )

        val envelope = HandoffSigner.sign(original, secret)
        val verified = HandoffSigner.verify(envelope, secret, now, cache)
        assertEquals(original, verified)

        // Exact replay must be rejected.
        assertNull(HandoffSigner.verify(envelope, secret, now + 100L, cache))

        // Tampering with payload or MAC tag must be rejected.
        val lastPipe = envelope.lastIndexOf('|')
        assertTrue(lastPipe > 0)
        val tamperedPayload = "v1|RELEASED" + envelope.substring(envelope.indexOf('|', 3))
        assertNull(HandoffSigner.verify(tamperedPayload, secret, now, cache))
        val badChar = if (envelope.last() == 'A') 'B' else 'A'
        val tamperedTag = envelope.dropLast(1) + badChar
        assertNull(HandoffSigner.verify(tamperedTag, secret, now, cache))

        // Wrong secret key must be rejected.
        val wrongSecret = HandoffSigner.generateSecretKey()
        val freshEnvelope = HandoffSigner.sign(
            original.copy(nonce = HandoffSigner.generateNonce()),
            secret
        )
        assertNull(HandoffSigner.verify(freshEnvelope, wrongSecret, now, cache))

        // Expired past & future timestamps beyond +-30s must be rejected.
        val expiredPast = HandoffSigner.sign(
            original.copy(timestampEpochMs = now - 30_001L, nonce = HandoffSigner.generateNonce()),
            secret
        )
        assertNull(HandoffSigner.verify(expiredPast, secret, now, cache))

        val expiredFuture = HandoffSigner.sign(
            original.copy(timestampEpochMs = now + 30_001L, nonce = HandoffSigner.generateNonce()),
            secret
        )
        assertNull(HandoffSigner.verify(expiredFuture, secret, now, cache))

        // Exact 30s skew boundary with fresh nonce must succeed.
        val boundaryMsg = original.copy(
            timestampEpochMs = now - 30_000L,
            nonce = HandoffSigner.generateNonce()
        )
        val boundaryVerified = HandoffSigner.verify(
            HandoffSigner.sign(boundaryMsg, secret),
            secret,
            now,
            cache
        )
        assertEquals(boundaryMsg, boundaryVerified)
    }

    @Test
    fun testShortOrMutedClipUnder1500msDoesNotTriggerGrabAndIgnoredPackageIsSkipped() = runTest {
        val bundle = createCoordinatorPair(
            scope = this,
            initialPhaseA = ConnectionPhase.READY,
            initialPhaseB = ConnectionPhase.DISCONNECTED,
            ignoredB = setOf("com.zhiliaoapp.musically")
        )
        runCurrent()

        // 1. Short 1.4s clip stops before 1500ms -> NO grab.
        bundle.playbackB.updateAndNotify(
            PlaybackSample(
                isAudioActive = true,
                isMusicVolumeZero = false,
                activeMediaPackages = setOf("com.spotify.music")
            )
        )
        advanceTimeBy(1_400L)
        runCurrent()
        assertEquals(0, bundle.bus.sentLog.count { it.second.type == HandoffMessageType.GRAB_AIRPODS })

        bundle.playbackB.updateAndNotify(
            PlaybackSample(isAudioActive = false, isMusicVolumeZero = false)
        )
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(0, bundle.bus.sentLog.count { it.second.type == HandoffMessageType.GRAB_AIRPODS })
        assertEquals(0, bundle.engineB.connectCalls)

        // 2. Muted playback >= 1500ms -> NO grab.
        bundle.playbackB.updateAndNotify(
            PlaybackSample(
                isAudioActive = true,
                isMusicVolumeZero = true,
                activeMediaPackages = setOf("com.spotify.music")
            )
        )
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(0, bundle.bus.sentLog.count { it.second.type == HandoffMessageType.GRAB_AIRPODS })
        bundle.playbackB.updateAndNotify(
            PlaybackSample(isAudioActive = false, isMusicVolumeZero = false)
        )
        runCurrent()

        // 3. Ignored short-clip package >= 1500ms -> NO grab.
        bundle.playbackB.updateAndNotify(
            PlaybackSample(
                isAudioActive = true,
                isMusicVolumeZero = false,
                activeMediaPackages = setOf("com.zhiliaoapp.musically")
            )
        )
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(0, bundle.bus.sentLog.count { it.second.type == HandoffMessageType.GRAB_AIRPODS })
        bundle.playbackB.updateAndNotify(
            PlaybackSample(isAudioActive = false, isMusicVolumeZero = false)
        )
        runCurrent()

        // 4. Eligible non-muted playback >= 1500ms -> triggers grab cleanly!
        bundle.playbackB.updateAndNotify(
            PlaybackSample(
                isAudioActive = true,
                isMusicVolumeZero = false,
                activeMediaPackages = setOf("com.spotify.music")
            )
        )
        advanceTimeBy(1_500L)
        runCurrent()

        val grabs = bundle.bus.sentLog.filter { it.second.type == HandoffMessageType.GRAB_AIRPODS }
        assertEquals(1, grabs.size)
        assertEquals(GrabReason.MEDIA, grabs.single().second.reason)
        assertEquals(1, bundle.engineA.pauseMediaCalls)
        assertEquals(1, bundle.engineA.disconnectCalls)
        assertEquals(1, bundle.engineB.connectCalls)
        assertEquals(ConnectionPhase.READY, bundle.engineB.snapshot.value.connectionPhase)
    }

    @Test
    fun testActiveCallOnHolderRejectsMediaGrabFromPeer() = runTest {
        val bundle = createCoordinatorPair(
            scope = this,
            initialPhaseA = ConnectionPhase.READY,
            initialPhaseB = ConnectionPhase.DISCONNECTED
        )
        bundle.engineA.inVoiceCall = true
        runCurrent()

        // Phone B plays sustained media >= 1500ms.
        bundle.playbackB.updateAndNotify(
            PlaybackSample(
                isAudioActive = true,
                isMusicVolumeZero = false,
                activeMediaPackages = setOf("com.google.android.youtube")
            )
        )
        advanceTimeBy(1_500L)
        runCurrent()

        assertEquals(0, bundle.engineA.pauseMediaCalls)
        assertEquals(0, bundle.engineA.disconnectCalls)
        assertEquals(0, bundle.engineB.connectCalls)
        assertEquals(ConnectionPhase.READY, bundle.engineA.snapshot.value.connectionPhase)
        assertEquals(ConnectionPhase.DISCONNECTED, bundle.engineB.snapshot.value.connectionPhase)

        val rejections = bundle.bus.sentLog.filter { it.second.type == HandoffMessageType.REJECTED_IN_CALL }
        assertEquals(1, rejections.size)
        assertTrue(bundle.coordB.uiState.value.statusMessage.orEmpty().contains("call", ignoreCase = true))

        // Advancing further time must not trigger retry storm.
        advanceTimeBy(6_000L)
        runCurrent()
        assertEquals(0, bundle.engineB.connectCalls)
    }

    @Test
    fun testSimultaneousGrabArbitratesDeterministicallyWithoutPingPongLoop() = runTest {
        val bundle = createCoordinatorPair(
            scope = this,
            initialPhaseA = ConnectionPhase.DISCONNECTED,
            initialPhaseB = ConnectionPhase.DISCONNECTED
        )
        runCurrent()

        // Both Phone A ("phone-a") and Phone B ("phone-b") start sustained media at the exact same instant.
        bundle.playbackA.updateAndNotify(
            PlaybackSample(isAudioActive = true, isMusicVolumeZero = false, activeMediaPackages = setOf("com.spotify.music"))
        )
        bundle.playbackB.updateAndNotify(
            PlaybackSample(isAudioActive = true, isMusicVolumeZero = false, activeMediaPackages = setOf("com.spotify.music"))
        )
        advanceTimeBy(1_500L)
        runCurrent()

        // Tie-breaker: equal priority MEDIA, equal timestamp -> lexicographical ID "phone-a" < "phone-b" wins!
        assertEquals(1, bundle.engineA.connectCalls)
        assertEquals(0, bundle.engineB.connectCalls)
        assertEquals(ConnectionPhase.READY, bundle.engineA.snapshot.value.connectionPhase)
        assertEquals(ConnectionPhase.DISCONNECTED, bundle.engineB.snapshot.value.connectionPhase)
        assertEquals(1, bundle.engineB.pauseMediaCalls)
        assertEquals(1, bundle.engineB.disconnectCalls)

        val grabsAfterArbitration = bundle.bus.sentLog.count { it.second.type == HandoffMessageType.GRAB_AIRPODS }
        assertEquals(2, grabsAfterArbitration)

        // Advance time well beyond cooldown; neither phone should ping-pong.
        advanceTimeBy(12_000L)
        runCurrent()
        assertEquals(1, bundle.engineA.connectCalls)
        assertEquals(0, bundle.engineB.connectCalls)
        assertEquals(grabsAfterArbitration, bundle.bus.sentLog.count { it.second.type == HandoffMessageType.GRAB_AIRPODS })

        // Verify priority tie-breaker directly: CALL beats MANUAL beats MEDIA even with higher deviceId & later timestamp.
        assertTrue(
            HandoffCoordinator.compareGrabPriority(
                GrabCandidate(GrabReason.INCOMING_CALL, 2_000L, "phone-z"),
                GrabCandidate(GrabReason.MANUAL, 1_000L, "phone-a")
            ) < 0
        )
        assertTrue(
            HandoffCoordinator.compareGrabPriority(
                GrabCandidate(GrabReason.MANUAL, 2_000L, "phone-z"),
                GrabCandidate(GrabReason.MEDIA, 1_000L, "phone-a")
            ) < 0
        )
        assertTrue(
            HandoffCoordinator.compareGrabPriority(
                GrabCandidate(GrabReason.MEDIA, 900L, "phone-z"),
                GrabCandidate(GrabReason.MEDIA, 1_000L, "phone-a")
            ) < 0
        )
    }

    @Test
    fun testUndoHandoffReversesOwnershipCleanly() = runTest {
        val bundle = createCoordinatorPair(
            scope = this,
            initialPhaseA = ConnectionPhase.READY,
            initialPhaseB = ConnectionPhase.DISCONNECTED
        )
        runCurrent()

        // Phone B grabs AirPods from Phone A.
        bundle.playbackB.updateAndNotify(
            PlaybackSample(isAudioActive = true, isMusicVolumeZero = false, activeMediaPackages = setOf("com.spotify.music"))
        )
        advanceTimeBy(1_500L)
        runCurrent()

        assertEquals(ConnectionPhase.DISCONNECTED, bundle.engineA.snapshot.value.connectionPhase)
        assertEquals(ConnectionPhase.READY, bundle.engineB.snapshot.value.connectionPhase)
        assertTrue(bundle.coordA.uiState.value.canUndo)
        assertEquals(1, bundle.bannerA.shownMovedBanners.size)

        // Within cooldown window (t + 500ms), user taps "Move Back" on Phone A -> must bypass cooldown!
        advanceTimeBy(500L)
        val undone = bundle.coordA.undoLastHandoff()
        runCurrent()

        assertTrue(undone)
        assertEquals(1, bundle.bus.sentLog.count { it.second.type == HandoffMessageType.UNDO_HANDOFF })
        assertEquals(1, bundle.engineB.pauseMediaCalls)
        assertEquals(1, bundle.engineB.disconnectCalls)
        assertEquals(1, bundle.engineA.connectCalls)
        assertEquals(ConnectionPhase.READY, bundle.engineA.snapshot.value.connectionPhase)
        assertEquals(ConnectionPhase.DISCONNECTED, bundle.engineB.snapshot.value.connectionPhase)
        assertFalse(bundle.coordA.uiState.value.canUndo)
        assertEquals(1, bundle.bannerA.dismissCount)
    }

    @Test
    fun testIncomingCallGrabsImmediatelyAndPairingUriUsesEncryptedSecretStore() = runTest {
        val secretStore = InMemoryHandoffSecretStore()
        val persistence = InMemoryPeerConfigPersistence(
            localDeviceId = "phone-a",
            localDeviceName = "Find X9 Ultra (CPH2841)"
        )
        val store = PeerPairingStore(persistence = persistence, secretStore = secretStore)

        val uri = store.buildPairingUri(advertiseIp = "100.64.0.1")
        assertTrue(uri.startsWith("apods-pair://v1?"))
        assertNotNull(secretStore.getSecret("handoff_local_pairing_secret"))

        // Importing own URI must fail.
        assertTrue(store.importPairingUri(uri).isFailure)

        // Importing peer URI saves peer + encrypted secret under handoff_peer_secret_<deviceId>.
        val otherPersistence = InMemoryPeerConfigPersistence(
            localDeviceId = "phone-b",
            localDeviceName = "Find X10 Pro Max (CPH2913)"
        )
        val otherSecretStore = InMemoryHandoffSecretStore()
        val otherStore = PeerPairingStore(persistence = otherPersistence, secretStore = otherSecretStore)
        val imported = otherStore.importPairingUri(uri).getOrThrow()
        assertEquals("phone-a", imported.deviceId)
        assertEquals("100.64.0.1", imported.tailscaleIp)
        assertNotNull(otherSecretStore.getSecret("handoff_peer_secret_phone-a"))

        // Incoming call triggers at 0ms debounce even within cooldown!
        val bundle = createCoordinatorPair(
            scope = this,
            initialPhaseA = ConnectionPhase.READY,
            initialPhaseB = ConnectionPhase.DISCONNECTED
        )
        runCurrent()
        bundle.playbackB.updateAndNotify(
            PlaybackSample(
                isAudioActive = false,
                isMusicVolumeZero = false,
                isIncomingCall = true
            )
        )
        runCurrent()
        assertEquals(1, bundle.engineB.connectCalls)
        assertEquals(ConnectionPhase.READY, bundle.engineB.snapshot.value.connectionPhase)
    }

    @Test
    fun testCooldownSuppressesAutomaticMediaGrabButAllowsManualBypass() = runTest {
        val bundle = createCoordinatorPair(
            scope = this,
            initialPhaseA = ConnectionPhase.READY,
            initialPhaseB = ConnectionPhase.DISCONNECTED
        )
        runCurrent()

        // Phone B grabs AirPods from Phone A via 1.5s sustained media.
        bundle.playbackB.updateAndNotify(
            PlaybackSample(isAudioActive = true, isMusicVolumeZero = false, activeMediaPackages = setOf("com.spotify.music"))
        )
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(ConnectionPhase.READY, bundle.engineB.snapshot.value.connectionPhase)
        assertEquals(ConnectionPhase.DISCONNECTED, bundle.engineA.snapshot.value.connectionPhase)

        // Phone A starts sustained media immediately during 4000ms cooldown -> must be suppressed!
        bundle.playbackA.updateAndNotify(
            PlaybackSample(isAudioActive = true, isMusicVolumeZero = false, activeMediaPackages = setOf("com.spotify.music"))
        )
        advanceTimeBy(1_600L)
        runCurrent()
        assertEquals(0, bundle.engineA.connectCalls)
        assertEquals(ConnectionPhase.READY, bundle.engineB.snapshot.value.connectionPhase)

        // Manual "Move Here" on Phone A bypasses cooldown!
        bundle.coordA.grabManually()
        runCurrent()
        assertEquals(1, bundle.engineA.connectCalls)
        assertEquals(ConnectionPhase.READY, bundle.engineA.snapshot.value.connectionPhase)
        assertEquals(ConnectionPhase.DISCONNECTED, bundle.engineB.snapshot.value.connectionPhase)
    }
}
