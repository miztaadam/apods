package com.fenix.apods.extras.handoff

import android.content.ContextWrapper
import com.fenix.apods.engine.audio.ProfileDriverTier
import com.fenix.apods.engine.audio.ProfileResult
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.MonotonicClock
import com.fenix.apods.engine.transport.ConnectionPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    @Test
    fun testStalePendingOutgoingGrabTimesOutCleanlyForMediaAndCallGrabs() = runTest {
        val clock = MonotonicClock { testScheduler.currentTime }
        val wallClock = { 1_700_000_000_000L + testScheduler.currentTime }
        val peerA = PairedPeer("phone-a", "Find X9 Ultra", tailscaleIp = "100.64.0.1")
        val peerB = PairedPeer("phone-b", "Find X10 Pro Max", tailscaleIp = "100.64.0.2")

        val storeB = PeerPairingStore(
            persistence = InMemoryPeerConfigPersistence(
                localDeviceId = peerB.deviceId,
                localDeviceName = peerB.displayName,
                initialPeers = listOf(peerA)
            ),
            secretStore = InMemoryHandoffSecretStore()
        )
        val engineB = FakeHandoffEngineBridge(initialPhase = ConnectionPhase.DISCONNECTED)
        val playbackB = FakeMediaPlaybackStateProvider()
        val bannerB = FakeHandoffNotificationBanner()

        // Transport where broadcast delivers (1) to peerA, but peerA drops reply silently.
        val incomingB = MutableSharedFlow<IncomingPeerMessage>(extraBufferCapacity = 32)
        val sentFromB = mutableListOf<HandoffMessage>()
        val silentDropTransport = object : PeerTransport {
            override val incomingMessages: SharedFlow<IncomingPeerMessage> = incomingB.asSharedFlow()
            override val peerStatuses: StateFlow<Map<String, PeerPresence>> = MutableStateFlow(
                mapOf(
                    peerA.deviceId to PeerPresence(
                        deviceId = peerA.deviceId,
                        displayName = peerA.displayName,
                        isOnline = true,
                        lastSeenEpochMs = 1_700_000_000_000L
                    )
                )
            )
            override suspend fun sendToPeer(peerDeviceId: String, message: HandoffMessage): Boolean {
                sentFromB += message
                return true
            }
            override suspend fun broadcast(message: HandoffMessage): Int {
                sentFromB += message
                return 1
            }
            override fun start() = Unit
            override fun stop() = Unit
        }

        val coordB = HandoffCoordinator(
            engineBridge = engineB,
            pairingStore = storeB,
            playbackProvider = playbackB,
            peerTransport = silentDropTransport,
            notificationBanner = bannerB,
            scope = backgroundScope,
            clock = clock,
            wallClockEpochMs = wallClock
        )
        coordB.start()
        runCurrent()

        // 1. MEDIA grab sent at t=1500ms, peer silently drops reply.
        playbackB.updateAndNotify(
            PlaybackSample(isAudioActive = true, isMusicVolumeZero = false, activeMediaPackages = setOf("com.spotify.music"))
        )
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(1, sentFromB.count { it.type == HandoffMessageType.GRAB_AIRPODS && it.reason == GrabReason.MEDIA })
        assertEquals(0, engineB.connectCalls)

        // Advance past OUTGOING_GRAB_TIMEOUT_MS (1500ms) -> stale MEDIA pendingOutgoingGrab clears without connecting.
        advanceTimeBy(HandoffCoordinator.OUTGOING_GRAB_TIMEOUT_MS)
        runCurrent()
        assertEquals(0, engineB.connectCalls)

        // Now even if peerA sends a GRAB_AIRPODS(MEDIA) with a LATER timestamp, Phone B no longer has
        // a stale pendingOutgoingGrab blocking peerA and replies RELEASED cleanly.
        incomingB.emit(
            IncomingPeerMessage(
                message = HandoffMessage(
                    type = HandoffMessageType.GRAB_AIRPODS,
                    senderDeviceId = peerA.deviceId,
                    senderName = peerA.displayName,
                    airPodsMac = "AA:BB:CC:DD:EE:FF",
                    reason = GrabReason.MEDIA,
                    timestampEpochMs = wallClock() + 500L,
                    nonce = HandoffSigner.generateNonce()
                )
            )
        )
        runCurrent()
        assertEquals(1, sentFromB.count { it.type == HandoffMessageType.RELEASED })

        // 2. INCOMING_CALL grab where peer reply is lost -> times out after 1500ms and falls back to local connect.
        playbackB.updateAndNotify(
            PlaybackSample(isAudioActive = false, isMusicVolumeZero = false, isIncomingCall = true)
        )
        runCurrent()
        assertEquals(0, engineB.connectCalls)
        advanceTimeBy(HandoffCoordinator.OUTGOING_GRAB_TIMEOUT_MS)
        runCurrent()
        assertEquals(1, engineB.connectCalls)
        assertEquals(ConnectionPhase.READY, engineB.snapshot.value.connectionPhase)
    }

    @Test
    fun testRemovePeerRotatesLocalPairingSecretAndRejectsRemovedPeerEnvelope() = runTest {
        val secretStoreA = InMemoryHandoffSecretStore()
        val storeA = PeerPairingStore(
            persistence = InMemoryPeerConfigPersistence(
                localDeviceId = "phone-a",
                localDeviceName = "Find X9 Ultra"
            ),
            secretStore = secretStoreA
        )
        val uri = storeA.buildPairingUri(advertiseIp = "100.64.0.1")
        val initialSecret = storeA.getLocalPairingSecretOrNull()!!

        // Simulate peer B importing A's URI and authenticating once with initialSecret.
        val storeB = PeerPairingStore(
            persistence = InMemoryPeerConfigPersistence(
                localDeviceId = "phone-b",
                localDeviceName = "Find X10 Pro Max"
            ),
            secretStore = InMemoryHandoffSecretStore()
        )
        storeB.importPairingUri(uri).getOrThrow()
        val secretSeenByB = storeB.getPeerSecret("phone-a")!!

        val transportA = PeerNetworkTransport(
            context = ContextWrapper(null),
            pairingStore = storeA,
            localStatusProvider = { LocalHandoffStatus("AA:BB:CC:DD:EE:FF", holdsAudio = false, inVoiceCall = false) },
            scope = backgroundScope,
            wallClockEpochMs = { 1_700_000_000_000L }
        )

        // First 1-scan packet from B authenticates and auto-binds B on A.
        val firstHeartbeat = HandoffSigner.sign(
            HandoffMessage(
                type = HandoffMessageType.HEARTBEAT,
                senderDeviceId = "phone-b",
                senderName = "Find X10 Pro Max",
                airPodsMac = "AA:BB:CC:DD:EE:FF",
                timestampEpochMs = 1_700_000_000_000L,
                nonce = HandoffSigner.generateNonce()
            ),
            secretSeenByB
        )
        transportA.processIncomingEnvelopeForTest(firstHeartbeat, "100.64.0.2")
        assertTrue(storeA.state.value.peers.any { it.deviceId == "phone-b" })
        assertNotNull(storeA.getPeerSecret("phone-b"))

        // Remove peer B -> deletes peer secret AND rotates handoff_local_pairing_secret.
        storeA.removePeer("phone-b")
        assertFalse(storeA.state.value.peers.any { it.deviceId == "phone-b" })
        assertNull(storeA.getPeerSecret("phone-b"))
        val rotatedSecret = storeA.getLocalPairingSecretOrNull()!!
        assertNotEquals(
            initialSecret.toList(),
            rotatedSecret.toList()
        )

        // Removed peer B trying to re-pair or grab with the old secret MUST be rejected.
        val forgedRePair = HandoffSigner.sign(
            HandoffMessage(
                type = HandoffMessageType.HEARTBEAT,
                senderDeviceId = "phone-b",
                senderName = "Find X10 Pro Max",
                airPodsMac = "AA:BB:CC:DD:EE:FF",
                timestampEpochMs = 1_700_000_000_100L,
                nonce = HandoffSigner.generateNonce()
            ),
            secretSeenByB
        )
        transportA.processIncomingEnvelopeForTest(forgedRePair, "100.64.0.2")
        assertTrue(storeA.state.value.peers.none { it.deviceId == "phone-b" })
    }

    @Test
    fun testSendHeartbeatsProbesAllCandidateHostsIncludingTailscaleAfterStaleLanIp() = runBlocking {
        val sharedSecret = HandoffSigner.generateSecretKey()
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val secretStoreB = InMemoryHandoffSecretStore()
        val storeB = PeerPairingStore(
            persistence = InMemoryPeerConfigPersistence(
                localDeviceId = "phone-b",
                localDeviceName = "Find X10 Pro Max",
                initialPeers = listOf(PairedPeer("phone-a", "Find X9 Ultra"))
            ),
            secretStore = secretStoreB
        )
        storeB.savePeerSecret("phone-a", sharedSecret)

        val transportB = PeerNetworkTransport(
            context = ContextWrapper(null),
            pairingStore = storeB,
            localStatusProvider = { LocalHandoffStatus("AA:BB:CC:DD:EE:FF", holdsAudio = false, inVoiceCall = false) },
            scope = ioScope,
            port = 0
        )

        val secretStoreA = InMemoryHandoffSecretStore()
        val storeA = PeerPairingStore(
            persistence = InMemoryPeerConfigPersistence(
                localDeviceId = "phone-a",
                localDeviceName = "Find X9 Ultra"
            ),
            secretStore = secretStoreA
        )
        storeA.savePeerSecret("phone-b", sharedSecret)

        val transportA = PeerNetworkTransport(
            context = ContextWrapper(null),
            pairingStore = storeA,
            localStatusProvider = { LocalHandoffStatus("AA:BB:CC:DD:EE:FF", holdsAudio = true, inVoiceCall = false) },
            scope = ioScope,
            port = 0
        )

        val receivedOnB = mutableListOf<IncomingPeerMessage>()
        val collectJob = ioScope.launch {
            transportB.incomingMessages.collect { msg ->
                synchronized(receivedOnB) {
                    receivedOnB += msg
                }
            }
        }

        try {
            transportB.start()
            transportA.start()

            // Wait for ephemeral UDP sockets to bind cleanly.
            val portB = withTimeout(3_000L) {
                while (transportB.boundUdpPort() <= 0 || transportA.boundUdpPort() <= 0) {
                    delay(10L)
                }
                transportB.boundUdpPort()
            }

            // 1. Stale unreachable Wi-Fi IP first + live Tailscale/loopback IP second:
            // sendHeartbeats must NOT break after the first sendUdpEnvelope(192.0.2.1)!
            storeA.upsertPeer(
                PairedPeer(
                    deviceId = "phone-b",
                    displayName = "Find X10 Pro Max",
                    lanHost = "192.0.2.1",
                    tailscaleIp = "127.0.0.1",
                    port = portB
                )
            )
            transportA.sendHeartbeatsOnceForTest()

            withTimeout(3_000L) {
                while (synchronized(receivedOnB) { receivedOnB.isEmpty() }) {
                    delay(10L)
                }
            }
            assertTrue(transportB.peerStatuses.value["phone-a"]?.isOnline == true)

            // 2. Both candidate hosts reachable ("localhost" + "127.0.0.1") -> BOTH arrive with distinct nonces!
            synchronized(receivedOnB) { receivedOnB.clear() }
            storeA.updatePeerEndpoints(
                deviceId = "phone-b",
                lanHost = "localhost",
                tailscaleIp = "127.0.0.1"
            )
            transportA.sendHeartbeatsOnceForTest()

            withTimeout(3_000L) {
                while (synchronized(receivedOnB) { receivedOnB.size < 2 }) {
                    delay(10L)
                }
            }
            val captured = synchronized(receivedOnB) { receivedOnB.toList() }
            assertEquals(2, captured.size)
            assertNotEquals(captured[0].message.nonce, captured[1].message.nonce)
        } finally {
            collectJob.cancel()
            transportA.stop()
            transportB.stop()
            ioScope.cancel()
        }
    }

    @Test
    fun testUpdatePeerEndpointClearsStaleTailscaleIpWhenSwitchingToLan() = runTest {
        val bundle = createCoordinatorPair(
            scope = this,
            initialPhaseA = ConnectionPhase.READY,
            initialPhaseB = ConnectionPhase.DISCONNECTED
        )
        runCurrent()

        assertEquals("100.64.0.2", bundle.coordA.uiState.value.peers.single().tailscaleIp)
        assertEquals("", bundle.coordA.uiState.value.peers.single().lanHost)

        // Switching from Tailscale IP to LAN IP clears stale tailscaleIp.
        bundle.coordA.updatePeerTailscaleIp("phone-b", "192.168.1.50")
        val updatedLan = bundle.coordA.uiState.value.peers.single()
        assertEquals("", updatedLan.tailscaleIp)
        assertEquals("192.168.1.50", updatedLan.lanHost)

        // Switching back to Tailscale IP clears stale lanHost.
        bundle.coordA.updatePeerTailscaleIp("phone-b", "100.64.0.88")
        val updatedTailscale = bundle.coordA.uiState.value.peers.single()
        assertEquals("100.64.0.88", updatedTailscale.tailscaleIp)
        assertEquals("", updatedTailscale.lanHost)
    }

    @Test
    fun testUndoWaitsForReleasedOrTimeoutFallbackManualReconnectClearsUndoAndCooldownAutoClears() = runTest {
        val clock = MonotonicClock { testScheduler.currentTime }
        val wallClock = { 1_700_000_000_000L + testScheduler.currentTime }
        val peerA = PairedPeer("phone-a", "Find X9 Ultra", tailscaleIp = "100.64.0.1")
        val peerB = PairedPeer("phone-b", "Find X10 Pro Max", tailscaleIp = "100.64.0.2")

        // Part 1: Cooldown auto-clears after HANDOFF_COOLDOWN_MS, and manual reconnect clears canUndo.
        val bundle = createCoordinatorPair(
            scope = this,
            initialPhaseA = ConnectionPhase.READY,
            initialPhaseB = ConnectionPhase.DISCONNECTED
        )
        runCurrent()

        bundle.playbackB.updateAndNotify(
            PlaybackSample(isAudioActive = true, isMusicVolumeZero = false, activeMediaPackages = setOf("com.spotify.music"))
        )
        advanceTimeBy(1_500L)
        runCurrent()

        assertTrue(bundle.coordA.uiState.value.canUndo)
        assertEquals("phone-b", bundle.coordA.uiState.value.movedToPeerId)
        assertTrue(bundle.coordA.uiState.value.isCooldownActive)
        assertTrue(bundle.coordB.uiState.value.isCooldownActive)

        // Advance past HANDOFF_COOLDOWN_MS (4000ms) -> isCooldownActive flips back to false automatically.
        advanceTimeBy(HandoffCoordinator.HANDOFF_COOLDOWN_MS)
        runCurrent()
        assertFalse(bundle.coordA.uiState.value.isCooldownActive)
        assertFalse(bundle.coordB.uiState.value.isCooldownActive)

        // Manual reconnect on Phone A clears canUndo and dismisses the undo notification.
        val dismissBeforeReconnect = bundle.bannerA.dismissCount
        bundle.engineA.connectForHandoff()
        runCurrent()
        assertFalse(bundle.coordA.uiState.value.canUndo)
        assertNull(bundle.coordA.uiState.value.movedToPeerId)
        assertNull(bundle.coordA.uiState.value.movedToPeerName)
        assertTrue(bundle.bannerA.dismissCount > dismissBeforeReconnect)

        // Part 2: undoLastHandoff waits for RELEASED (does NOT connect immediately) and falls back after 1500ms if peer drops reply.
        val storeA = PeerPairingStore(
            persistence = InMemoryPeerConfigPersistence(
                localDeviceId = peerA.deviceId,
                localDeviceName = peerA.displayName,
                initialPeers = listOf(peerB)
            ),
            secretStore = InMemoryHandoffSecretStore()
        )
        val engineA = FakeHandoffEngineBridge(initialPhase = ConnectionPhase.READY)
        val playbackA = FakeMediaPlaybackStateProvider()
        val bannerA = FakeHandoffNotificationBanner()
        val incomingA = MutableSharedFlow<IncomingPeerMessage>(extraBufferCapacity = 16)
        val sentFromA = mutableListOf<HandoffMessage>()
        val controlledTransport = object : PeerTransport {
            override val incomingMessages: SharedFlow<IncomingPeerMessage> = incomingA.asSharedFlow()
            override val peerStatuses: StateFlow<Map<String, PeerPresence>> = MutableStateFlow(
                mapOf(
                    peerB.deviceId to PeerPresence(
                        deviceId = peerB.deviceId,
                        displayName = peerB.displayName,
                        isOnline = true,
                        lastSeenEpochMs = 1_700_000_000_000L,
                        holdsAudio = false
                    )
                )
            )
            override suspend fun sendToPeer(peerDeviceId: String, message: HandoffMessage): Boolean {
                sentFromA += message
                return true
            }
            override suspend fun broadcast(message: HandoffMessage): Int {
                sentFromA += message
                return 1
            }
            override fun start() = Unit
            override fun stop() = Unit
        }
        val coordA = HandoffCoordinator(
            engineBridge = engineA,
            pairingStore = storeA,
            playbackProvider = playbackA,
            peerTransport = controlledTransport,
            notificationBanner = bannerA,
            scope = backgroundScope,
            clock = clock,
            wallClockEpochMs = wallClock
        )
        coordA.start()
        runCurrent()

        // Peer B grabs -> Phone A yields and sets canUndo = true.
        incomingA.emit(
            IncomingPeerMessage(
                message = HandoffMessage(
                    type = HandoffMessageType.GRAB_AIRPODS,
                    senderDeviceId = peerB.deviceId,
                    senderName = peerB.displayName,
                    airPodsMac = "AA:BB:CC:DD:EE:FF",
                    reason = GrabReason.MEDIA,
                    timestampEpochMs = wallClock(),
                    nonce = HandoffSigner.generateNonce()
                )
            )
        )
        runCurrent()
        assertTrue(coordA.uiState.value.canUndo)
        assertEquals(0, engineA.connectCalls)

        // Tap Undo -> sends UNDO_HANDOFF and waits for RELEASED instead of racing connectForHandoff().
        assertTrue(coordA.undoLastHandoff())
        runCurrent()
        assertEquals(1, sentFromA.count { it.type == HandoffMessageType.UNDO_HANDOFF })
        assertEquals(0, engineA.connectCalls)

        // Delayed RELEASED arrives at +200ms -> connects cleanly without waiting for 1500ms fallback.
        advanceTimeBy(200L)
        runCurrent()
        assertEquals(0, engineA.connectCalls)
        incomingA.emit(
            IncomingPeerMessage(
                message = HandoffMessage(
                    type = HandoffMessageType.RELEASED,
                    senderDeviceId = peerB.deviceId,
                    senderName = peerB.displayName,
                    airPodsMac = "AA:BB:CC:DD:EE:FF",
                    reason = GrabReason.MANUAL,
                    timestampEpochMs = wallClock(),
                    nonce = HandoffSigner.generateNonce()
                )
            )
        )
        runCurrent()
        assertEquals(1, engineA.connectCalls)

        // Verify timeout fallback (1500ms) when peer never replies to UNDO_HANDOFF.
        advanceTimeBy(HandoffCoordinator.HANDOFF_COOLDOWN_MS)
        runCurrent()
        incomingA.emit(
            IncomingPeerMessage(
                message = HandoffMessage(
                    type = HandoffMessageType.GRAB_AIRPODS,
                    senderDeviceId = peerB.deviceId,
                    senderName = peerB.displayName,
                    airPodsMac = "AA:BB:CC:DD:EE:FF",
                    reason = GrabReason.MEDIA,
                    timestampEpochMs = wallClock(),
                    nonce = HandoffSigner.generateNonce()
                )
            )
        )
        runCurrent()
        assertTrue(coordA.undoLastHandoff())
        runCurrent()
        assertEquals(1, engineA.connectCalls)

        advanceTimeBy(HandoffCoordinator.OUTGOING_GRAB_TIMEOUT_MS - 1L)
        runCurrent()
        assertEquals(1, engineA.connectCalls)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, engineA.connectCalls)
    }

    @Test
    fun testUndoWithPreferredPeerDeviceIdWorksAfterColdRestartAndNonHoldingUndoSkipsDisconnect() = runTest {
        val clock = MonotonicClock { testScheduler.currentTime }
        val wallClock = { 1_700_000_000_000L + testScheduler.currentTime }
        val peerA = PairedPeer("phone-a", "Find X9 Ultra", tailscaleIp = "100.64.0.1")
        val peerB = PairedPeer("phone-b", "Find X10 Pro Max", tailscaleIp = "100.64.0.2")

        val storeA = PeerPairingStore(
            persistence = InMemoryPeerConfigPersistence(
                localDeviceId = peerA.deviceId,
                localDeviceName = peerA.displayName,
                initialPeers = listOf(peerB)
            ),
            secretStore = InMemoryHandoffSecretStore()
        )
        val engineA = FakeHandoffEngineBridge(initialPhase = ConnectionPhase.DISCONNECTED)
        val playbackA = FakeMediaPlaybackStateProvider()
        val bannerA = FakeHandoffNotificationBanner()
        val incomingA = MutableSharedFlow<IncomingPeerMessage>(extraBufferCapacity = 16)
        val sentFromA = mutableListOf<Pair<String, HandoffMessage>>()
        val coldTransport = object : PeerTransport {
            override val incomingMessages: SharedFlow<IncomingPeerMessage> = incomingA.asSharedFlow()
            override val peerStatuses: StateFlow<Map<String, PeerPresence>> = MutableStateFlow(emptyMap())
            override suspend fun sendToPeer(peerDeviceId: String, message: HandoffMessage): Boolean {
                sentFromA += peerDeviceId to message
                return true
            }
            override suspend fun broadcast(message: HandoffMessage): Int = 0
            override fun start() = Unit
            override fun stop() = Unit
        }

        val coordA = HandoffCoordinator(
            engineBridge = engineA,
            pairingStore = storeA,
            playbackProvider = playbackA,
            peerTransport = coldTransport,
            notificationBanner = bannerA,
            scope = backgroundScope,
            clock = clock,
            wallClockEpochMs = wallClock
        )
        coordA.start()
        runCurrent()

        // Unpaired preferredPeerDeviceId must be ignored.
        assertFalse(coordA.undoLastHandoff(preferredPeerDeviceId = "unknown-peer"))
        assertTrue(sentFromA.isEmpty())

        // Cold-start notification tap passes paired preferredPeerDeviceId even when peerStatuses is empty.
        assertTrue(coordA.undoLastHandoff(preferredPeerDeviceId = peerB.deviceId))
        runCurrent()
        assertEquals(1, sentFromA.size)
        assertEquals(peerB.deviceId, sentFromA.single().first)
        assertEquals(HandoffMessageType.UNDO_HANDOFF, sentFromA.single().second.type)
        assertEquals(0, engineA.connectCalls)

        // Peer replies RELEASED -> connects cleanly.
        incomingA.emit(
            IncomingPeerMessage(
                message = HandoffMessage(
                    type = HandoffMessageType.RELEASED,
                    senderDeviceId = peerB.deviceId,
                    senderName = peerB.displayName,
                    airPodsMac = "AA:BB:CC:DD:EE:FF",
                    reason = GrabReason.MANUAL,
                    timestampEpochMs = wallClock(),
                    nonce = HandoffSigner.generateNonce()
                )
            )
        )
        runCurrent()
        assertEquals(1, engineA.connectCalls)
        assertEquals(ConnectionPhase.READY, engineA.snapshot.value.connectionPhase)

        // Calling undoLastHandoff when already holding audio returns false without sending UNDO_HANDOFF.
        assertFalse(coordA.undoLastHandoff(preferredPeerDeviceId = peerB.deviceId))
        assertEquals(1, sentFromA.count { it.second.type == HandoffMessageType.UNDO_HANDOFF })

        // Receiving UNDO_HANDOFF when NOT holding audio replies RELEASED without pausing or disconnecting.
        engineA.setPhase(ConnectionPhase.DISCONNECTED)
        runCurrent()
        incomingA.emit(
            IncomingPeerMessage(
                message = HandoffMessage(
                    type = HandoffMessageType.UNDO_HANDOFF,
                    senderDeviceId = peerB.deviceId,
                    senderName = peerB.displayName,
                    airPodsMac = "AA:BB:CC:DD:EE:FF",
                    reason = GrabReason.MANUAL,
                    timestampEpochMs = wallClock(),
                    nonce = HandoffSigner.generateNonce()
                )
            )
        )
        runCurrent()
        assertEquals(0, engineA.pauseMediaCalls)
        assertEquals(0, engineA.disconnectCalls)
        assertEquals(1, sentFromA.count { it.second.type == HandoffMessageType.RELEASED })
    }
}
