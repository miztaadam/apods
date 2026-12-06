package com.fenix.apods.extras.audiopro

import android.os.Bundle
import android.speech.tts.TextToSpeech
import com.fenix.apods.engine.MicStreamAcquireResult
import com.fenix.apods.engine.MicStreamLeaseCoordinator
import com.fenix.apods.engine.RawGestureConfigCoordinator
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.CommandResult
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.extras.audiopro.translation.ForegroundStateProvider
import com.fenix.apods.extras.audiopro.translation.GeminiKeyProvider
import com.fenix.apods.extras.audiopro.translation.GeminiLiveTranslationEngine
import com.fenix.apods.extras.audiopro.translation.InMemoryTranslationPreferencesStore
import com.fenix.apods.extras.audiopro.translation.LiveTranslationCoordinator
import com.fenix.apods.extras.audiopro.translation.OfflineMlKitTranslationEngine
import com.fenix.apods.extras.audiopro.translation.RoutePlaybackController
import com.fenix.apods.extras.audiopro.translation.RouteTrackHandle
import com.fenix.apods.extras.audiopro.translation.TranscriptTurn
import com.fenix.apods.extras.audiopro.translation.TranslatedAudioChunk
import com.fenix.apods.extras.audiopro.translation.TranslationAudioRouter
import com.fenix.apods.extras.audiopro.translation.TranslationBackend
import com.fenix.apods.extras.audiopro.translation.TranslationChannel
import com.fenix.apods.extras.audiopro.translation.TranslationConfig
import com.fenix.apods.extras.audiopro.translation.TranslationEngine
import com.fenix.apods.extras.audiopro.translation.TranslationEngineStatus
import com.fenix.apods.extras.audiopro.translation.TranslationStemTrigger
import com.fenix.apods.extras.audiopro.translation.TranslationTransport
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.aacp.AacpPacketCodec
import com.fenix.apods.protocol.aacp.MicAccessUnit
import com.fenix.apods.protocol.aacp.MicrophoneFrameParser
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.protocol.model.PodSide
import com.fenix.apods.protocol.model.StemPressEvent
import com.fenix.apods.protocol.model.StemPressType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalCoroutinesApi::class)
class AudioProAndTranslationTest {

    private class FakeTranslationTransport(
        initialSnapshot: ApodsSnapshot = ApodsSnapshot(
            connectionPhase = ConnectionPhase.READY,
            listeningMode = ListeningMode.ANC
        ),
        private val rawGestureCoordinator: RawGestureConfigCoordinator? = null,
        private val micStreamCoordinator: MicStreamLeaseCoordinator? = null
    ) : TranslationTransport {
        private val _snapshot = MutableStateFlow(initialSnapshot)
        override val snapshot: StateFlow<ApodsSnapshot> = _snapshot.asStateFlow()

        private val _events = MutableSharedFlow<AacpEvent>(extraBufferCapacity = 64)
        override val events: SharedFlow<AacpEvent> = _events.asSharedFlow()

        private val _confirmedControls = MutableStateFlow<Map<ControlId, ByteArray>>(emptyMap())
        override val confirmedControls: StateFlow<Map<ControlId, ByteArray>> = _confirmedControls.asStateFlow()

        val sentPackets = mutableListOf<ByteArray>()
        val requestedListeningModes = mutableListOf<ListeningMode>()

        fun updateSnapshot(transform: (ApodsSnapshot) -> ApodsSnapshot) {
            _snapshot.value = transform(_snapshot.value)
        }

        suspend fun emitEvent(event: AacpEvent) {
            _events.emit(event)
        }

        override suspend fun sendPacket(raw: ByteArray): Boolean {
            sentPackets += raw.copyOf()
            return true
        }

        override suspend fun setListeningMode(mode: ListeningMode): CommandResult {
            requestedListeningModes += mode
            _snapshot.value = _snapshot.value.copy(listeningMode = mode)
            return CommandResult.Confirmed(byteArrayOf(mode.wireByte))
        }

        override suspend fun acquireMicStream(owner: String): MicStreamAcquireResult {
            return micStreamCoordinator?.acquire(owner) ?: super.acquireMicStream(owner)
        }

        override suspend fun releaseMicStream(owner: String, sendStopPacket: Boolean): Boolean {
            return micStreamCoordinator?.release(owner, sendStopPacket)
                ?: super.releaseMicStream(owner, sendStopPacket)
        }

        override fun currentMicStreamOwner(): String? = micStreamCoordinator?.currentOwner()

        override suspend fun updateRawGestureSubscription(
            owner: String,
            single: Boolean,
            double: Boolean,
            triple: Boolean,
            long: Boolean
        ): Boolean {
            return if (rawGestureCoordinator != null) {
                rawGestureCoordinator.updateSubscription(
                    owner = owner,
                    single = single,
                    double = double,
                    triple = triple,
                    long = long
                )
            } else {
                super.updateRawGestureSubscription(owner, single, double, triple, long)
            }
        }
    }

    private class FakeTranslationAudioRouter : TranslationAudioRouter {
        var startPhoneMicCalls = 0
        var stopPhoneMicCalls = 0
        var beginPlaybackSessionCalls = 0
        var duckCalls = 0
        var restoreCalls = 0
        var releaseCalls = 0
        var drainSpeakerCalls = 0
        var phoneMicEnabled = true

        private var phoneMicCallback: ((ByteArray) -> Unit)? = null
        val airPodsPlayedChunks = mutableListOf<Pair<ByteArray, Int>>()
        val speakerPlayedChunks = mutableListOf<Pair<ByteArray, Int>>()
        val speakerGates = ArrayDeque<CompletableDeferred<Unit>>()
        var pendingSpeakerGate: CompletableDeferred<Unit>? = null

        override fun beginPlaybackSession() {
            beginPlaybackSessionCalls++
        }

        override fun startPhoneMicCapture(onPcm16kChunk: (ByteArray) -> Unit): Boolean {
            startPhoneMicCalls++
            if (!phoneMicEnabled) return false
            phoneMicCallback = onPcm16kChunk
            return true
        }

        override fun stopPhoneMicCapture() {
            stopPhoneMicCalls++
            phoneMicCallback = null
        }

        fun emitPhoneMicPcm(pcm16k: ByteArray) {
            phoneMicCallback?.invoke(pcm16k)
        }

        override suspend fun playToAirPods(pcm16Bytes: ByteArray, sampleRateHz: Int) {
            airPodsPlayedChunks += pcm16Bytes.copyOf() to sampleRateHz
        }

        override suspend fun playToPhoneSpeaker(pcm16Bytes: ByteArray, sampleRateHz: Int) {
            speakerPlayedChunks += pcm16Bytes.copyOf() to sampleRateHz
            val gate = if (speakerGates.isNotEmpty()) speakerGates.removeFirst() else pendingSpeakerGate
            gate?.await()
        }

        override suspend fun drainPlayback(channel: TranslationChannel) {
            if (channel == TranslationChannel.SPEAK_TO_PHONE_SPEAKER) {
                drainSpeakerCalls++
            }
        }

        override fun duckMediaVolume() {
            duckCalls++
        }

        override fun restoreMediaVolume() {
            restoreCalls++
        }

        override fun release() {
            releaseCalls++
        }
    }

    private class FakeTranslationEngine : TranslationEngine {
        private val _transcripts = MutableSharedFlow<TranscriptTurn>(extraBufferCapacity = 64)
        override val transcripts: Flow<TranscriptTurn> = _transcripts.asSharedFlow()

        private val _translatedAudio = MutableSharedFlow<TranslatedAudioChunk>(extraBufferCapacity = 64)
        override val translatedAudio: Flow<TranslatedAudioChunk> = _translatedAudio.asSharedFlow()

        private val _statuses = MutableSharedFlow<TranslationEngineStatus>(extraBufferCapacity = 64)
        override val statuses: Flow<TranslationEngineStatus> = _statuses.asSharedFlow()

        var startCalls = 0
        var stopCalls = 0
        var startResult = true
        var startThrowable: Throwable? = null
        var emitDownloadingBeforeStart = false
        var startGate: CompletableDeferred<Boolean>? = null
        var lastConfig: TranslationConfig? = null
        val listenPcmChunks = mutableListOf<ByteArray>()
        val speakPcmChunks = mutableListOf<ByteArray>()

        override suspend fun startSession(config: TranslationConfig): Boolean {
            startCalls++
            lastConfig = config
            if (emitDownloadingBeforeStart) {
                _statuses.emit(
                    TranslationEngineStatus(
                        isDownloadingModel = true,
                        message = "Downloading translation model..."
                    )
                )
            }
            startThrowable?.let { throw it }
            val gate = startGate
            return gate?.await() ?: startResult
        }

        override suspend fun feedListenPcm(pcm16kBytes: ByteArray) {
            listenPcmChunks += pcm16kBytes.copyOf()
        }

        override suspend fun feedSpeakPcm(pcm16kBytes: ByteArray) {
            speakPcmChunks += pcm16kBytes.copyOf()
        }

        override suspend fun finishTurn(channel: TranslationChannel) = Unit

        override suspend fun stopSession() {
            stopCalls++
        }

        suspend fun emitAudio(chunk: TranslatedAudioChunk) {
            _translatedAudio.emit(chunk)
        }
    }

    private class FakeEldFrameDecoder(
        private val outputPerUnitBytes: ByteArray = ByteArray(16) { 0x10 }
    ) : EldFrameDecoder {
        val decodedInputs = mutableListOf<ByteArray>()
        var closed = false

        override fun decodeToPcm64k(aacEldBytes: ByteArray): ByteArray {
            decodedInputs += aacEldBytes.copyOf()
            return outputPerUnitBytes.copyOf()
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun testPcm64kTo16kDownsamplerPreservesDurationAndValidInt16Range() {
        val inputSamples64k = ShortArray(6400)
        for (i in inputSamples64k.indices) {
            val angle = 2.0 * PI * 1000.0 * i / 64_000.0
            inputSamples64k[i] = (sin(angle) * 20_000.0).roundToInt().toShort()
        }
        val inputBytes64k = shortsToLeBytes(inputSamples64k)

        val outputBytes16k = PcmResampler.downsample64kTo16k(inputBytes64k)
        assertEquals("Exact 4:1 byte ratio required", inputBytes64k.size / 4, outputBytes16k.size)

        val outputSamples16k = leBytesToShorts(outputBytes16k)
        assertEquals("Exact 4:1 sample ratio required (100ms)", 1600, outputSamples16k.size)

        val peak = outputSamples16k.maxOf { abs(it.toInt()) }
        assertTrue("Expected peak near 19800, was $peak", peak in 19_000..20_100)

        val maxPosBytes = shortsToLeBytes(ShortArray(16) { Short.MAX_VALUE })
        val maxPosOut = leBytesToShorts(PcmResampler.downsample64kTo16k(maxPosBytes))
        assertEquals(4, maxPosOut.size)
        maxPosOut.forEach { assertEquals(Short.MAX_VALUE, it) }

        val minNegBytes = shortsToLeBytes(ShortArray(16) { Short.MIN_VALUE })
        val minNegOut = leBytesToShorts(PcmResampler.downsample64kTo16k(minNegBytes))
        assertEquals(4, minNegOut.size)
        minNegOut.forEach { assertEquals(Short.MIN_VALUE, it) }

        assertEquals(Short.MAX_VALUE, PcmResampler.clampToInt16(100_000))
        assertEquals(Short.MIN_VALUE, PcmResampler.clampToInt16(-100_000))
    }

    @Test
    fun testWavHeaderWritesExactRiffSizesFor64kMono16Bit() {
        val dataBytes = 256_000
        val header = WavRecorder.buildWavHeader(
            dataBytes = dataBytes,
            sampleRate = 64_000,
            channels = 1,
            bitsPerSample = 16
        )
        assertEquals(44, header.size)

        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + dataBytes, buf.getInt(4))
        assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(header, 12, 4, Charsets.US_ASCII))
        assertEquals(16, buf.getInt(16))
        assertEquals(1.toShort(), buf.getShort(20))
        assertEquals(1.toShort(), buf.getShort(22))
        assertEquals(64_000, buf.getInt(24))
        assertEquals(128_000, buf.getInt(28))
        assertEquals(2.toShort(), buf.getShort(32))
        assertEquals(16.toShort(), buf.getShort(34))
        assertEquals("data", String(header, 36, 4, Charsets.US_ASCII))
        assertEquals(dataBytes, buf.getInt(40))
    }

    @Test
    fun testBackgroundStemTriggerUsesPureL2capMicWithoutPhoneMic() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTranslationTransport()
        val audioRouter = FakeTranslationAudioRouter()
        val geminiEngine = FakeTranslationEngine()
        val offlineEngine = FakeTranslationEngine()
        val decoder = FakeEldFrameDecoder(outputPerUnitBytes = ByteArray(16) { 0x22 })

        val coordinator = LiveTranslationCoordinator(
            transport = transport,
            audioRouter = audioRouter,
            geminiKeyProvider = GeminiKeyProvider { "test-gemini-key" },
            foregroundStateProvider = ForegroundStateProvider { false },
            geminiEngine = geminiEngine,
            offlineEngine = offlineEngine,
            eldDecoderFactory = { decoder },
            scope = backgroundScope,
            ioDispatcher = dispatcher
        )
        runCurrent()

        assertTrue(coordinator.onStemTrigger(isForeground = false))
        runCurrent()

        assertEquals(
            "Android 15-17 background mic rule violated: phone mic must NEVER start from background",
            0,
            audioRouter.startPhoneMicCalls
        )
        assertTrue(
            "Background stem trigger must start AirPods 64kHz AAC-ELD L2CAP stream (0x58)",
            transport.sentPackets.any { it.contentEquals(MicrophoneFrameParser.encodeStartStream()) }
        )
        assertTrue(transport.requestedListeningModes.contains(ListeningMode.TRANSPARENCY))
        assertEquals(1, audioRouter.duckCalls)
        assertTrue(coordinator.uiState.value.isActive)
        assertTrue(coordinator.uiState.value.isAirPodsMicStreaming)

        transport.emitEvent(
            AacpEvent.MicrophoneFrames(listOf(MicAccessUnit(42u, byteArrayOf(0x01, 0x02, 0x03))))
        )
        runCurrent()
        assertEquals(1, decoder.decodedInputs.size)
        assertEquals(1, geminiEngine.listenPcmChunks.size)
        assertEquals(4, geminiEngine.listenPcmChunks.single().size)

        coordinator.stopTranslation()
        runCurrent()
        assertTrue(
            "Stop must send MicrophoneFrameParser.encodeStopStream()",
            transport.sentPackets.any { it.contentEquals(MicrophoneFrameParser.encodeStopStream()) }
        )
        assertEquals(ListeningMode.ANC, transport.requestedListeningModes.last())
        assertEquals(1, audioRouter.restoreCalls)
        assertTrue(decoder.closed)
    }

    @Test
    fun testSpeakerPlaybackMutesListenCaptureToPreventFeedbackLoop() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTranslationTransport()
        val audioRouter = FakeTranslationAudioRouter()
        val geminiEngine = FakeTranslationEngine()
        val offlineEngine = FakeTranslationEngine()

        val coordinator = LiveTranslationCoordinator(
            transport = transport,
            audioRouter = audioRouter,
            geminiKeyProvider = GeminiKeyProvider { "test-gemini-key" },
            foregroundStateProvider = ForegroundStateProvider { true },
            geminiEngine = geminiEngine,
            offlineEngine = offlineEngine,
            eldDecoderFactory = { FakeEldFrameDecoder() },
            scope = backgroundScope,
            ioDispatcher = dispatcher
        )
        runCurrent()

        assertTrue(coordinator.startTranslation(isForeground = true))
        runCurrent()
        assertEquals(1, audioRouter.startPhoneMicCalls)

        audioRouter.emitPhoneMicPcm(byteArrayOf(1, 2, 3, 4))
        runCurrent()
        assertEquals(1, geminiEngine.listenPcmChunks.size)

        val speakerGate = CompletableDeferred<Unit>()
        audioRouter.pendingSpeakerGate = speakerGate
        geminiEngine.emitAudio(
            TranslatedAudioChunk(
                channel = TranslationChannel.SPEAK_TO_PHONE_SPEAKER,
                pcm16Bytes = byteArrayOf(10, 20, 30, 40),
                sampleRateHz = 24_000
            )
        )
        runCurrent()

        assertTrue(coordinator.uiState.value.isSpeakerPlaybackActive)

        audioRouter.emitPhoneMicPcm(byteArrayOf(5, 6, 7, 8))
        audioRouter.emitPhoneMicPcm(byteArrayOf(9, 10, 11, 12))
        runCurrent()
        assertEquals(1, geminiEngine.listenPcmChunks.size)

        speakerGate.complete(Unit)
        runCurrent()
        // Remains muted during the 150ms acoustic echo tail hold
        assertTrue(coordinator.uiState.value.isSpeakerPlaybackActive)
        advanceTimeBy(150L)
        runCurrent()
        assertFalse(coordinator.uiState.value.isSpeakerPlaybackActive)

        audioRouter.emitPhoneMicPcm(byteArrayOf(13, 14, 15, 16))
        runCurrent()
        assertEquals(2, geminiEngine.listenPcmChunks.size)
        assertArrayEquals(byteArrayOf(13, 14, 15, 16), geminiEngine.listenPcmChunks[1])
    }

    @Test
    fun testSpeakerEchoGuardStaysMutedAcrossThreeQueuedChunksAndTailHold() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTranslationTransport()
        val audioRouter = FakeTranslationAudioRouter()
        val geminiEngine = FakeTranslationEngine()
        val offlineEngine = FakeTranslationEngine()

        val coordinator = LiveTranslationCoordinator(
            transport = transport,
            audioRouter = audioRouter,
            geminiKeyProvider = GeminiKeyProvider { "test-gemini-key" },
            foregroundStateProvider = ForegroundStateProvider { true },
            geminiEngine = geminiEngine,
            offlineEngine = offlineEngine,
            eldDecoderFactory = { FakeEldFrameDecoder() },
            scope = backgroundScope,
            ioDispatcher = dispatcher,
            speakerEchoTailHoldMs = 150L
        )
        runCurrent()

        assertTrue(coordinator.startTranslation(isForeground = true))
        runCurrent()

        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        val gate3 = CompletableDeferred<Unit>()
        audioRouter.speakerGates.addLast(gate1)
        audioRouter.speakerGates.addLast(gate2)
        audioRouter.speakerGates.addLast(gate3)

        // Enqueue 3 speaker chunks simultaneously
        repeat(3) { idx ->
            geminiEngine.emitAudio(
                TranslatedAudioChunk(
                    channel = TranslationChannel.SPEAK_TO_PHONE_SPEAKER,
                    pcm16Bytes = byteArrayOf(idx.toByte(), 2, 3, 4),
                    sampleRateHz = 24_000
                )
            )
        }
        runCurrent()
        assertTrue(coordinator.uiState.value.isSpeakerPlaybackActive)

        // Complete chunk 1 -> must NOT unmute while chunks 2 & 3 are still queued
        gate1.complete(Unit)
        runCurrent()
        assertTrue("Echo guard must stay muted between chunk 1 and chunk 2", coordinator.uiState.value.isSpeakerPlaybackActive)
        audioRouter.emitPhoneMicPcm(byteArrayOf(21, 22, 23, 24))
        runCurrent()
        assertEquals(0, geminiEngine.listenPcmChunks.size)

        // Complete chunk 2 -> must NOT unmute while chunk 3 is pending
        gate2.complete(Unit)
        runCurrent()
        assertTrue("Echo guard must stay muted between chunk 2 and chunk 3", coordinator.uiState.value.isSpeakerPlaybackActive)
        audioRouter.emitPhoneMicPcm(byteArrayOf(25, 26, 27, 28))
        runCurrent()
        assertEquals(0, geminiEngine.listenPcmChunks.size)

        // Complete chunk 3 -> drains playback and holds mute across 150ms acoustic tail
        gate3.complete(Unit)
        runCurrent()
        assertEquals(1, audioRouter.drainSpeakerCalls)
        assertTrue("Must remain muted before 150ms tail elapses", coordinator.uiState.value.isSpeakerPlaybackActive)
        advanceTimeBy(100L)
        runCurrent()
        assertTrue("Must still be muted at 100ms < 150ms", coordinator.uiState.value.isSpeakerPlaybackActive)
        audioRouter.emitPhoneMicPcm(byteArrayOf(29, 30, 31, 32))
        runCurrent()
        assertEquals(0, geminiEngine.listenPcmChunks.size)

        // Advance past 150ms -> unmutes cleanly and resumes Listen capture
        advanceTimeBy(50L)
        runCurrent()
        assertFalse(coordinator.uiState.value.isSpeakerPlaybackActive)
        audioRouter.emitPhoneMicPcm(byteArrayOf(33, 34, 35, 36))
        runCurrent()
        assertEquals(1, geminiEngine.listenPcmChunks.size)
        assertArrayEquals(byteArrayOf(33, 34, 35, 36), geminiEngine.listenPcmChunks.single())
    }

    @Test
    fun testFailedEngineStartAndZeroAudioInputRollBackCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTranslationTransport(
            initialSnapshot = ApodsSnapshot(connectionPhase = ConnectionPhase.DISCONNECTED)
        )
        val audioRouter = FakeTranslationAudioRouter()
        val geminiEngine = FakeTranslationEngine()
        val offlineEngine = FakeTranslationEngine()

        val coordinator = LiveTranslationCoordinator(
            transport = transport,
            audioRouter = audioRouter,
            geminiKeyProvider = GeminiKeyProvider { null },
            foregroundStateProvider = ForegroundStateProvider { true },
            geminiEngine = geminiEngine,
            offlineEngine = offlineEngine,
            eldDecoderFactory = { FakeEldFrameDecoder() },
            scope = backgroundScope,
            ioDispatcher = dispatcher
        )
        runCurrent()

        // 1) Engine startSession returns false (e.g. ML Kit unsupported language / model download error)
        offlineEngine.startResult = false
        assertFalse(coordinator.startTranslation(isForeground = true))
        runCurrent()
        assertFalse(coordinator.uiState.value.isActive)
        assertEquals(0, audioRouter.startPhoneMicCalls)
        assertEquals(0, audioRouter.duckCalls)
        assertTrue(transport.requestedListeningModes.isEmpty())
        assertEquals(1, offlineEngine.stopCalls)
        assertNotNull(coordinator.uiState.value.statusMessage)

        // 2) Zero-input start: phone mic unavailable AND AirPods disconnected -> must rollback cleanly
        offlineEngine.startResult = true
        audioRouter.phoneMicEnabled = false
        assertFalse(coordinator.startTranslation(isForeground = true))
        runCurrent()
        assertFalse(coordinator.uiState.value.isActive)
        assertEquals(0, audioRouter.duckCalls)
        assertEquals(2, offlineEngine.stopCalls)
        assertEquals(1, audioRouter.startPhoneMicCalls)
        assertNotNull(coordinator.uiState.value.statusMessage)

        // 3) Non-blocking start: stopTranslation() cancels in-flight download without deadlocking behind stateMutex
        audioRouter.startPhoneMicCalls = 0
        audioRouter.phoneMicEnabled = true
        val downloadGate = CompletableDeferred<Boolean>()
        offlineEngine.startGate = downloadGate
        var startReturn: Boolean? = null
        val startJob = launch {
            startReturn = coordinator.startTranslation(isForeground = true)
        }
        runCurrent()
        // Calling stopTranslation while startSession is awaiting MUST return immediately (no deadlock)
        coordinator.stopTranslation()
        runCurrent()
        downloadGate.complete(true)
        runCurrent()
        startJob.join()
        assertEquals(false, startReturn)
        assertFalse(coordinator.uiState.value.isActive)
        assertEquals(0, audioRouter.startPhoneMicCalls)

        // 4) Background transition with zero L2CAP fallback stops active phone-mic session cleanly
        audioRouter.stopPhoneMicCalls = 0
        offlineEngine.startGate = null
        assertTrue(coordinator.startTranslation(isForeground = true))
        runCurrent()
        assertTrue(coordinator.uiState.value.isActive)
        assertTrue(coordinator.uiState.value.isPhoneMicActive)

        coordinator.setUiForeground(false)
        runCurrent()
        assertFalse(
            "Session with zero active inputs after backgrounding must stop cleanly",
            coordinator.uiState.value.isActive
        )
        assertFalse(coordinator.uiState.value.isPhoneMicActive)
        assertTrue(audioRouter.stopPhoneMicCalls >= 1)
    }

    @Test
    fun testSharedRawGestureConfigMergesCameraRemoteAndLiveTranslationWithoutClobbering() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sentPackets = mutableListOf<ByteArray>()
        val rawGestureCoordinator = RawGestureConfigCoordinator { packet ->
            sentPackets += packet.copyOf()
            true
        }
        val transport = FakeTranslationTransport(rawGestureCoordinator = rawGestureCoordinator)
        val prefs = InMemoryTranslationPreferencesStore()

        val coordinator = LiveTranslationCoordinator(
            transport = transport,
            audioRouter = FakeTranslationAudioRouter(),
            geminiKeyProvider = GeminiKeyProvider { null },
            foregroundStateProvider = ForegroundStateProvider { false },
            geminiEngine = FakeTranslationEngine(),
            offlineEngine = FakeTranslationEngine(),
            eldDecoderFactory = { FakeEldFrameDecoder() },
            scope = backgroundScope,
            preferencesStore = prefs,
            ioDispatcher = dispatcher
        )
        runCurrent()

        // Camera Remote registers SINGLE stem press
        assertTrue(rawGestureCoordinator.updateSubscription(owner = "camera_remote", single = true))
        assertArrayEquals(
            AacpPacketCodec.encodeRawGesturesConfig(single = true, double = false, triple = false, long = false),
            sentPackets.last()
        )

        // Live Translation sets TRIPLE_PRESS -> preserves Camera Remote's SINGLE bit and persists preference
        coordinator.setStemTrigger(TranslationStemTrigger.TRIPLE_PRESS)
        runCurrent()
        assertEquals(TranslationStemTrigger.TRIPLE_PRESS, prefs.stemTrigger)
        assertArrayEquals(
            AacpPacketCodec.encodeRawGesturesConfig(single = true, double = false, triple = true, long = false),
            sentPackets.last()
        )

        // Camera Remote switches to DOUBLE -> preserves Live Translation's TRIPLE bit
        assertTrue(rawGestureCoordinator.updateSubscription(owner = "camera_remote", double = true))
        assertArrayEquals(
            AacpPacketCodec.encodeRawGesturesConfig(single = false, double = true, triple = true, long = false),
            sentPackets.last()
        )

        // Live Translation disables trigger -> preserves Camera Remote's DOUBLE bit
        coordinator.setStemTrigger(TranslationStemTrigger.OFF)
        runCurrent()
        assertEquals(TranslationStemTrigger.OFF, prefs.stemTrigger)
        assertArrayEquals(
            AacpPacketCodec.encodeRawGesturesConfig(single = false, double = true, triple = false, long = false),
            sentPackets.last()
        )
    }

    @Test
    fun testFallsBackToOfflineEngineWhenApiKeyMissing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var storedKey: String? = null
        val transport = FakeTranslationTransport()
        val audioRouter = FakeTranslationAudioRouter()
        val geminiEngine = FakeTranslationEngine()
        val offlineEngine = FakeTranslationEngine()

        val coordinator = LiveTranslationCoordinator(
            transport = transport,
            audioRouter = audioRouter,
            geminiKeyProvider = GeminiKeyProvider { storedKey },
            foregroundStateProvider = ForegroundStateProvider { true },
            geminiEngine = geminiEngine,
            offlineEngine = offlineEngine,
            eldDecoderFactory = { FakeEldFrameDecoder() },
            scope = backgroundScope,
            ioDispatcher = dispatcher
        )
        runCurrent()

        assertTrue(coordinator.startTranslation(isForeground = true))
        runCurrent()
        assertEquals(1, offlineEngine.startCalls)
        assertEquals(0, geminiEngine.startCalls)
        assertEquals(TranslationBackend.OFFLINE_MLKIT, coordinator.uiState.value.activeBackend)
        assertNotNull(coordinator.uiState.value.statusMessage)
        coordinator.stopTranslation()
        runCurrent()

        storedKey = "   "
        assertTrue(coordinator.startTranslation(isForeground = true))
        runCurrent()
        assertEquals(2, offlineEngine.startCalls)
        assertEquals(0, geminiEngine.startCalls)
        assertEquals(TranslationBackend.OFFLINE_MLKIT, coordinator.uiState.value.activeBackend)
        coordinator.stopTranslation()
        runCurrent()

        storedKey = "AIzaSyTestLiveKey1234"
        assertTrue(coordinator.startTranslation(isForeground = true))
        runCurrent()
        assertEquals(1, geminiEngine.startCalls)
        assertEquals(2, offlineEngine.startCalls)
        assertEquals(TranslationBackend.GEMINI_LIVE, coordinator.uiState.value.activeBackend)
    }

    @Test
    fun testGeminiLiveSetupJsonRealtimeInputAndServerContentParsing() {
        val setupJson = JSONObject(
            GeminiLiveTranslationEngine.buildSetupPayloadJson(
                modelName = GeminiLiveTranslationEngine.DEFAULT_MODEL,
                sourceLang = "en",
                targetLang = "es",
                channel = TranslationChannel.LISTEN_TO_AIRPODS
            )
        )
        val setup = setupJson.getJSONObject("setup")
        assertEquals("models/${GeminiLiveTranslationEngine.DEFAULT_MODEL}", setup.getString("model"))
        val modalities = setup.getJSONObject("generationConfig").getJSONArray("responseModalities")
        assertEquals("AUDIO", modalities.getString(0))

        val pcmSample = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val chunkJson = JSONObject(GeminiLiveTranslationEngine.buildRealtimeAudioPayloadJson(pcmSample))
        val audioObj = chunkJson.getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audioObj.getString("mimeType"))
        assertArrayEquals(pcmSample, Base64.getDecoder().decode(audioObj.getString("data")))

        val outPcm = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val b64Out = Base64.getEncoder().encodeToString(outPcm)
        val serverMsg = """
            {
              "serverContent": {
                "modelTurn": {
                  "parts": [
                    {
                      "inlineData": {
                        "mimeType": "audio/pcm;rate=24000",
                        "data": "$b64Out"
                      }
                    }
                  ]
                },
                "inputTranscription": { "text": "Hola" },
                "outputTranscription": { "text": "Hello" },
                "turnComplete": true
              }
            }
        """.trimIndent()
        val parsed = GeminiLiveTranslationEngine.parseServerEvent(serverMsg)
        assertEquals(1, parsed.audioChunks.size)
        assertArrayEquals(outPcm, parsed.audioChunks[0].first)
        assertEquals(24_000, parsed.audioChunks[0].second)
        assertEquals("Hola", parsed.inputTranscript)
        assertEquals("Hello", parsed.outputTranscript)
        assertTrue(parsed.turnComplete)
    }

    @Test
    fun testExtractPcmFromSynthesizedWavSkipsHeaderAndReadsSampleRate() {
        val pcm = byteArrayOf(0x10, 0x20, 0x30, 0x40, 0x50, 0x60)
        val header = WavRecorder.buildWavHeader(
            dataBytes = pcm.size,
            sampleRate = 22_050,
            channels = 1,
            bitsPerSample = 16
        )
        val extracted = OfflineMlKitTranslationEngine.extractPcmFromWavBytes(header + pcm)
        assertNotNull(extracted)
        assertEquals(22_050, extracted!!.second)
        assertArrayEquals(pcm, extracted.first)
    }

    @Test
    fun testWavRecorderWritesRiffHeaderAndIsolatesDecoderErrors() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTranslationTransport()
        val writtenBytes = mutableListOf<Byte>()
        val savedList = mutableListOf<SavedRecording>()
        var headerDataSizePatched: Int? = null
        var decoderThrow: Throwable? = null

        val fakeStorage = object : RecordingStorage {
            override fun openSession(fileName: String, createdAtEpochMs: Long): RecordingSessionWriter {
                writtenBytes.clear()
                return object : RecordingSessionWriter {
                    var pcmCount = 0
                    override fun appendPcm(pcmBytes: ByteArray) {
                        pcmCount += pcmBytes.size
                        writtenBytes.addAll(pcmBytes.toList())
                    }

                    override fun finish(): SavedRecording? {
                        headerDataSizePatched = pcmCount
                        if (pcmCount <= 0) return null
                        val rec = SavedRecording(
                            id = fileName,
                            fileName = fileName,
                            filePath = "/tmp/$fileName",
                            sizeBytes = (WavRecorder.WAV_HEADER_SIZE + pcmCount).toLong(),
                            durationMs = WavRecorder.computeDurationMs(pcmCount.toLong()),
                            createdAtEpochMs = createdAtEpochMs
                        )
                        savedList.add(0, rec)
                        return rec
                    }

                    override fun abort() = Unit
                }
            }

            override fun listRecordings(): List<SavedRecording> = savedList.toList()
            override fun deleteRecording(recording: SavedRecording): Boolean = savedList.remove(recording)
        }

        val fakePlayer = object : WavAudioPlayer {
            override suspend fun playWavFile(filePath: String) = Unit
            override fun stop() = Unit
        }

        val recorder = WavRecorder(
            transport = object : RecorderTransport {
                override val snapshot = transport.snapshot
                override val events = transport.events
                override suspend fun sendPacket(raw: ByteArray): Boolean = transport.sendPacket(raw)
            },
            storage = fakeStorage,
            player = fakePlayer,
            decoderFactory = {
                object : EldFrameDecoder {
                    override fun decodeToPcm64k(aacEldBytes: ByteArray): ByteArray {
                        decoderThrow?.let { throw it }
                        return ByteArray(64) { 0x33 }
                    }

                    override fun close() = Unit
                }
            },
            scope = backgroundScope,
            ioDispatcher = dispatcher
        )
        runCurrent()

        assertTrue(recorder.startRecording())
        runCurrent()
        assertTrue(transport.sentPackets.any { it.contentEquals(MicrophoneFrameParser.encodeStartStream()) })

        transport.emitEvent(AacpEvent.MicrophoneFrames(listOf(MicAccessUnit(1u, byteArrayOf(1, 2)))))
        runCurrent()
        assertEquals(64, writtenBytes.size)

        decoderThrow = IllegalStateException("MediaCodec reset")
        transport.emitEvent(AacpEvent.MicrophoneFrames(listOf(MicAccessUnit(2u, byteArrayOf(3, 4)))))
        runCurrent()

        assertFalse(recorder.uiState.value.isRecording)
        assertEquals(64, headerDataSizePatched)
        assertEquals(1, recorder.uiState.value.recordings.size)
        assertNotNull(recorder.uiState.value.statusMessage)
        assertTrue(transport.sentPackets.any { it.contentEquals(MicrophoneFrameParser.encodeStopStream()) })
    }

    @Test
    fun testAacpTripleStemPressInBackgroundTriggersPureL2capTranslation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTranslationTransport()
        val audioRouter = FakeTranslationAudioRouter()
        val geminiEngine = FakeTranslationEngine()
        val offlineEngine = FakeTranslationEngine()

        val coordinator = LiveTranslationCoordinator(
            transport = transport,
            audioRouter = audioRouter,
            geminiKeyProvider = GeminiKeyProvider { null },
            foregroundStateProvider = ForegroundStateProvider { false },
            geminiEngine = geminiEngine,
            offlineEngine = offlineEngine,
            eldDecoderFactory = { FakeEldFrameDecoder() },
            scope = backgroundScope,
            ioDispatcher = dispatcher
        )
        runCurrent()

        coordinator.setStemTrigger(TranslationStemTrigger.TRIPLE_PRESS)
        runCurrent()

        transport.emitEvent(AacpEvent.StemPress(StemPressEvent(StemPressType.TRIPLE, PodSide.LEFT)))
        runCurrent()

        assertTrue(coordinator.uiState.value.isActive)
        assertTrue(coordinator.uiState.value.isAirPodsMicStreaming)
        assertEquals(0, audioRouter.startPhoneMicCalls)
        assertEquals(TranslationBackend.OFFLINE_MLKIT, coordinator.uiState.value.activeBackend)
    }

    @Test
    fun testRoutePlaybackControllerDoesNotReleaseOnCallerDuringBlockedWriteAndSuppressesStaleChunksAfterStop() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "audiopro-io-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)

        try {
            val writeEntered = CountDownLatch(1)
            val allowWriteReturn = CountDownLatch(1)
            val tracksCreated = AtomicInteger(0)

            class FakeRouteTrackHandle(
                private val blockFirstWrite: Boolean
            ) : RouteTrackHandle {
                override var isPlaying: Boolean = false
                override var playbackHeadFrames: Long = 0L
                val pauseCalls = AtomicInteger(0)
                val flushCalls = AtomicInteger(0)
                val stopCalls = AtomicInteger(0)
                val releaseCalls = AtomicInteger(0)
                val releasedLatch = CountDownLatch(1)
                @Volatile
                var releaseThreadName: String? = null
                @Volatile
                var writtenWhileBlocked = false
                var totalBytesWritten = 0

                override fun play() {
                    isPlaying = true
                }

                override fun writeBlocking(bytes: ByteArray, offset: Int, size: Int): Int {
                    if (blockFirstWrite && !writtenWhileBlocked) {
                        writtenWhileBlocked = true
                        writeEntered.countDown()
                        allowWriteReturn.await(3, TimeUnit.SECONDS)
                        return 0
                    }
                    totalBytesWritten += size
                    playbackHeadFrames = totalBytesWritten / 2L
                    return size
                }

                override fun pause() {
                    pauseCalls.incrementAndGet()
                    isPlaying = false
                }

                override fun flush() {
                    flushCalls.incrementAndGet()
                }

                override fun stop() {
                    stopCalls.incrementAndGet()
                    isPlaying = false
                }

                override fun release() {
                    releaseCalls.incrementAndGet()
                    releaseThreadName = Thread.currentThread().name
                    releasedLatch.countDown()
                }
            }

            val createdTracks = mutableListOf<Pair<Int, FakeRouteTrackHandle>>()

            val controller = RoutePlaybackController(
                scope = ioScope,
                ioDispatcher = ioDispatcher,
                trackFactory = { _, _ ->
                    val idx = tracksCreated.incrementAndGet()
                    val handle = FakeRouteTrackHandle(blockFirstWrite = (idx == 1))
                    createdTracks += idx to handle
                    handle
                }
            )

            val callerThreadName = Thread.currentThread().name
            // 1) Start blocked WRITE_BLOCKING stream on ioDispatcher.
            val streamJob = ioScope.launch {
                controller.stream(
                    channel = TranslationChannel.SPEAK_TO_PHONE_SPEAKER,
                    pcm16Bytes = ByteArray(128) { 0x11 },
                    sampleRateHz = 24_000
                )
            }
            assertTrue("Timed out waiting to enter writeBlocking", writeEntered.await(3, TimeUnit.SECONDS))
            val track1 = createdTracks.single().second

            // 2) Call stopAudioPlayback() on non-IO caller thread while writeBlocking is blocked:
            //    must immediately pause()+flush() WITHOUT calling release() synchronously!
            controller.stopAudioPlayback()
            assertEquals(1, track1.pauseCalls.get())
            assertEquals(1, track1.flushCalls.get())
            assertEquals(
                "track.release() must NEVER run synchronously outside route.mutex / on caller thread while writeBlocking runs",
                0,
                track1.releaseCalls.get()
            )

            // 3) Unblock writeBlocking -> release() executes strictly on ioDispatcher after write returns.
            allowWriteReturn.countDown()
            streamJob.join()
            assertTrue(track1.releasedLatch.await(3, TimeUnit.SECONDS))
            assertEquals(1, track1.releaseCalls.get())
            assertTrue(track1.releaseThreadName.orEmpty().startsWith("audiopro-io-test"))
            assertFalse(track1.releaseThreadName == callerThreadName)

            // 4) Stale chunk popped right before stop must NOT reset playbackStopped or allocate a new track!
            controller.stream(
                channel = TranslationChannel.SPEAK_TO_PHONE_SPEAKER,
                pcm16Bytes = ByteArray(128) { 0x22 },
                sampleRateHz = 24_000
            )
            assertEquals(1, tracksCreated.get())

            // 5) Starting the next session explicitly unlocks playback and drains on ioDispatcher.
            controller.beginPlaybackSession()
            controller.stream(
                channel = TranslationChannel.SPEAK_TO_PHONE_SPEAKER,
                pcm16Bytes = ByteArray(128) { 0x33 },
                sampleRateHz = 24_000
            )
            controller.drain(TranslationChannel.SPEAK_TO_PHONE_SPEAKER)
            assertEquals(2, tracksCreated.get())
            val track2 = createdTracks.last().second
            assertEquals(128, track2.totalBytesWritten)
            assertTrue(track2.releasedLatch.await(3, TimeUnit.SECONDS))
            assertTrue(track2.releaseThreadName.orEmpty().startsWith("audiopro-io-test"))
        } finally {
            ioScope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun testStartExceptionResetsDownloadingFlagAndCallsBeginPlaybackSession() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTranslationTransport()
        val audioRouter = FakeTranslationAudioRouter()
        val geminiEngine = FakeTranslationEngine()
        val offlineEngine = FakeTranslationEngine().apply {
            emitDownloadingBeforeStart = true
            startThrowable = IllegalStateException("download interrupted")
        }

        val coordinator = LiveTranslationCoordinator(
            transport = transport,
            audioRouter = audioRouter,
            geminiKeyProvider = GeminiKeyProvider { null },
            foregroundStateProvider = ForegroundStateProvider { true },
            geminiEngine = geminiEngine,
            offlineEngine = offlineEngine,
            eldDecoderFactory = { FakeEldFrameDecoder() },
            scope = backgroundScope,
            ioDispatcher = dispatcher
        )
        runCurrent()

        assertFalse(coordinator.startTranslation(isForeground = true))
        runCurrent()
        assertFalse(coordinator.uiState.value.isActive)
        assertFalse(coordinator.uiState.value.isDownloadingModel)
        assertEquals(1, offlineEngine.stopCalls)
        assertTrue(coordinator.uiState.value.statusMessage.orEmpty().contains("download interrupted"))
        assertEquals(0, audioRouter.beginPlaybackSessionCalls)

        offlineEngine.emitDownloadingBeforeStart = false
        offlineEngine.startThrowable = null
        assertTrue(coordinator.startTranslation(isForeground = true))
        runCurrent()
        assertTrue(coordinator.uiState.value.isActive)
        assertEquals(1, audioRouter.beginPlaybackSessionCalls)
    }

    @Test
    fun testMicStreamLeaseMutualExclusionBetweenWavRecorderAndLiveTranslation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        lateinit var transport: FakeTranslationTransport
        val micStreamCoordinator = MicStreamLeaseCoordinator { packet ->
            transport.sendPacket(packet)
        }
        transport = FakeTranslationTransport(micStreamCoordinator = micStreamCoordinator)
        val audioRouter = FakeTranslationAudioRouter()
        val geminiEngine = FakeTranslationEngine()
        val offlineEngine = FakeTranslationEngine()

        val fakeStorage = object : RecordingStorage {
            override fun openSession(fileName: String, createdAtEpochMs: Long): RecordingSessionWriter =
                object : RecordingSessionWriter {
                    override fun appendPcm(pcmBytes: ByteArray) = Unit
                    override fun finish(): SavedRecording? = null
                    override fun abort() = Unit
                }

            override fun listRecordings(): List<SavedRecording> = emptyList()
            override fun deleteRecording(recording: SavedRecording): Boolean = true
        }
        val recorder = WavRecorder(
            transport = object : RecorderTransport {
                override val snapshot = transport.snapshot
                override val events = transport.events
                override suspend fun sendPacket(raw: ByteArray): Boolean = transport.sendPacket(raw)
                override suspend fun acquireMicStream(owner: String) = transport.acquireMicStream(owner)
                override suspend fun releaseMicStream(owner: String, sendStopPacket: Boolean) =
                    transport.releaseMicStream(owner, sendStopPacket)
                override fun currentMicStreamOwner(): String? = transport.currentMicStreamOwner()
            },
            storage = fakeStorage,
            player = object : WavAudioPlayer {
                override suspend fun playWavFile(filePath: String) = Unit
                override fun stop() = Unit
            },
            decoderFactory = { FakeEldFrameDecoder() },
            scope = backgroundScope,
            ioDispatcher = dispatcher
        )
        val coordinator = LiveTranslationCoordinator(
            transport = transport,
            audioRouter = audioRouter,
            geminiKeyProvider = GeminiKeyProvider { null },
            foregroundStateProvider = ForegroundStateProvider { false },
            geminiEngine = geminiEngine,
            offlineEngine = offlineEngine,
            eldDecoderFactory = { FakeEldFrameDecoder() },
            scope = backgroundScope,
            ioDispatcher = dispatcher
        )
        runCurrent()

        val startPacket = MicrophoneFrameParser.encodeStartStream()
        val stopPacket = MicrophoneFrameParser.encodeStopStream()

        // 1. WavRecorder acquires 0x58 lease first.
        assertTrue(recorder.startRecording())
        runCurrent()
        assertEquals(WavRecorder.MIC_STREAM_OWNER, micStreamCoordinator.currentOwner())
        assertEquals(1, transport.sentPackets.count { it.contentEquals(startPacket) })
        assertEquals(0, transport.sentPackets.count { it.contentEquals(stopPacket) })

        // 2. Live Translation (background L2CAP mode) is denied cleanly without sending start or stop.
        assertFalse(coordinator.startTranslation(isForeground = false))
        runCurrent()
        assertFalse(coordinator.uiState.value.isActive)
        assertTrue(
            coordinator.uiState.value.statusMessage.orEmpty().contains("Hi-Res Recorder", ignoreCase = true)
        )
        assertEquals(1, transport.sentPackets.count { it.contentEquals(startPacket) })
        assertEquals(0, transport.sentPackets.count { it.contentEquals(stopPacket) })

        // 3. Non-owner release MUST NOT clear active owner or send encodeStopStream().
        assertFalse(micStreamCoordinator.release(LiveTranslationCoordinator.LIVE_TRANSLATION_MIC_OWNER, sendStopPacket = true))
        assertEquals(WavRecorder.MIC_STREAM_OWNER, micStreamCoordinator.currentOwner())
        assertEquals(0, transport.sentPackets.count { it.contentEquals(stopPacket) })

        // 4. Stopping WavRecorder releases lease and sends encodeStopStream() once.
        recorder.stopRecording()
        runCurrent()
        assertNull(micStreamCoordinator.currentOwner())
        assertEquals(1, transport.sentPackets.count { it.contentEquals(stopPacket) })

        // 5. Now Live Translation acquires 0x58 lease; WavRecorder is denied cleanly without touching stream.
        assertTrue(coordinator.startTranslation(isForeground = false))
        runCurrent()
        assertEquals(LiveTranslationCoordinator.LIVE_TRANSLATION_MIC_OWNER, micStreamCoordinator.currentOwner())
        assertEquals(2, transport.sentPackets.count { it.contentEquals(startPacket) })

        assertFalse(recorder.startRecording())
        runCurrent()
        assertFalse(recorder.uiState.value.isRecording)
        assertTrue(
            recorder.uiState.value.statusMessage.orEmpty().contains("Live Translation", ignoreCase = true)
        )
        assertEquals(2, transport.sentPackets.count { it.contentEquals(startPacket) })
        assertEquals(1, transport.sentPackets.count { it.contentEquals(stopPacket) })

        // Non-owner release by wav_recorder does NOT stop Live Translation's stream.
        assertFalse(micStreamCoordinator.release(WavRecorder.MIC_STREAM_OWNER, sendStopPacket = true))
        assertEquals(LiveTranslationCoordinator.LIVE_TRANSLATION_MIC_OWNER, micStreamCoordinator.currentOwner())
        assertEquals(1, transport.sentPackets.count { it.contentEquals(stopPacket) })

        // Stopping Live Translation releases lease cleanly and lets WavRecorder record again.
        coordinator.stopTranslation()
        runCurrent()
        assertNull(micStreamCoordinator.currentOwner())
        assertEquals(2, transport.sentPackets.count { it.contentEquals(stopPacket) })
        assertTrue(recorder.startRecording())
        runCurrent()
        assertTrue(recorder.uiState.value.isRecording)
        recorder.stopRecording()
        runCurrent()
    }

    @Test
    fun testGeminiTranscriptDeltaPreservesBpeSubwordsAndCjkAndOfflineTtsRejectsUnsupportedLocale() = runTest {
        // 1. BPE subwords and CJK tokens append directly without synthetic space injection.
        val bpeBuilder = StringBuilder()
        GeminiLiveTranslationEngine.appendTranscriptDelta(bpeBuilder, "  hel")
        GeminiLiveTranslationEngine.appendTranscriptDelta(bpeBuilder, "lo")
        GeminiLiveTranslationEngine.appendTranscriptDelta(bpeBuilder, " world")
        assertEquals("hello world", bpeBuilder.toString())

        val cjkBuilder = StringBuilder()
        GeminiLiveTranslationEngine.appendTranscriptDelta(cjkBuilder, "こん")
        GeminiLiveTranslationEngine.appendTranscriptDelta(cjkBuilder, "にちは")
        assertEquals("こんにちは", cjkBuilder.toString())

        // 2. OfflineTtsSynthesizer checks setLanguage() status and surfaces error on missing/unsupported data.
        assertTrue(OfflineMlKitTranslationEngine.isTtsLanguageSupported(TextToSpeech.LANG_AVAILABLE))
        assertFalse(OfflineMlKitTranslationEngine.isTtsLanguageSupported(TextToSpeech.LANG_MISSING_DATA))
        assertFalse(OfflineMlKitTranslationEngine.isTtsLanguageSupported(TextToSpeech.LANG_NOT_SUPPORTED))

        val dispatcher = StandardTestDispatcher(testScheduler)
        val unsupportedCallbacks = mutableListOf<Pair<Locale, Int>>()
        var synthesizeCalls = 0
        val tempDir = File(System.getProperty("java.io.tmpdir"), "apods_tts_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        try {
            val synthesizer = OfflineMlKitTranslationEngine.OfflineTtsSynthesizer(
                context = null,
                ioDispatcher = dispatcher,
                mainDispatcher = dispatcher,
                onLanguageUnsupported = { locale, status -> unsupportedCallbacks += locale to status },
                cacheDirProvider = { tempDir },
                engineFactory = { onInit, _ ->
                    onInit(TextToSpeech.SUCCESS)
                    object : OfflineMlKitTranslationEngine.TtsEngineAdapter {
                        override fun setLanguage(locale: Locale): Int =
                            if (locale.language == "ja") TextToSpeech.LANG_MISSING_DATA else TextToSpeech.LANG_NOT_SUPPORTED

                        override fun synthesizeToFile(
                            text: String,
                            params: Bundle,
                            file: File,
                            utteranceId: String
                        ): Int {
                            synthesizeCalls++
                            return TextToSpeech.SUCCESS
                        }

                        override fun stop() = Unit
                        override fun shutdown() = Unit
                    }
                }
            )

            assertNull(synthesizer.synthesizeToPcm("こんにちは", Locale.JAPAN))
            assertNull(synthesizer.synthesizeToPcm("Hola", Locale.forLanguageTag("es-ES")))
            assertEquals(0, synthesizeCalls)
            assertEquals(
                listOf(
                    Locale.JAPAN to TextToSpeech.LANG_MISSING_DATA,
                    Locale.forLanguageTag("es-ES") to TextToSpeech.LANG_NOT_SUPPORTED
                ),
                unsupportedCallbacks
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testGeminiParseServerEventHandlesJsonNullAndPreservesWhitespaceDeltas() {
        val nullFieldsJson = """
            {
              "error": { "message": null },
              "serverContent": {
                "inputTranscription": { "text": null },
                "outputTranscription": { "text": null },
                "modelTurn": {
                  "parts": [
                    { "text": null },
                    { "inlineData": { "mimeType": null, "data": null } }
                  ]
                }
              }
            }
        """.trimIndent()
        val parsedNull = GeminiLiveTranslationEngine.parseServerEvent(nullFieldsJson)
        assertNull(parsedNull.errorMessage)
        assertNull(parsedNull.inputTranscript)
        assertNull(parsedNull.outputTranscript)
        assertTrue(parsedNull.audioChunks.isEmpty())

        val spaceDeltaJson = """
            {
              "serverContent": {
                "inputTranscription": { "text": " " },
                "outputTranscription": { "text": " " }
              }
            }
        """.trimIndent()
        val parsedSpace = GeminiLiveTranslationEngine.parseServerEvent(spaceDeltaJson)
        assertEquals(" ", parsedSpace.inputTranscript)
        assertEquals(" ", parsedSpace.outputTranscript)

        val builder = StringBuilder()
        GeminiLiveTranslationEngine.appendTranscriptDelta(builder, " ")
        assertEquals("", builder.toString())
        GeminiLiveTranslationEngine.appendTranscriptDelta(builder, "Hello")
        GeminiLiveTranslationEngine.appendTranscriptDelta(builder, parsedSpace.outputTranscript!!)
        GeminiLiveTranslationEngine.appendTranscriptDelta(builder, "world")
        assertEquals("Hello world", builder.toString())
    }

    @Test
    fun testAirPodsDisconnectWhileSpeakingClearsSpeakHoldAndUnmutesPhoneListenMic() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTranslationTransport()
        val audioRouter = FakeTranslationAudioRouter()
        val geminiEngine = FakeTranslationEngine()
        val offlineEngine = FakeTranslationEngine()

        val coordinator = LiveTranslationCoordinator(
            transport = transport,
            audioRouter = audioRouter,
            geminiKeyProvider = GeminiKeyProvider { "test-gemini-key" },
            foregroundStateProvider = ForegroundStateProvider { true },
            geminiEngine = geminiEngine,
            offlineEngine = offlineEngine,
            eldDecoderFactory = { FakeEldFrameDecoder() },
            scope = backgroundScope,
            ioDispatcher = dispatcher
        )
        runCurrent()

        assertTrue(coordinator.startTranslation(isForeground = true))
        runCurrent()
        assertTrue(coordinator.uiState.value.isPhoneMicActive)

        assertTrue(coordinator.startSpeaking())
        runCurrent()
        assertTrue(coordinator.uiState.value.isSpeakingToPhoneSpeaker)
        assertTrue(coordinator.uiState.value.isAirPodsMicStreaming)

        // While speaking, phone listen mic is muted.
        audioRouter.emitPhoneMicPcm(byteArrayOf(1, 2, 3, 4))
        runCurrent()
        assertEquals(0, geminiEngine.listenPcmChunks.size)

        // AirPods disconnect mid-speak -> speak hold must clear so phone listen mic unmutes!
        transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.DISCONNECTED) }
        runCurrent()
        assertTrue(coordinator.uiState.value.isActive)
        assertFalse(coordinator.uiState.value.isAirPodsMicStreaming)
        assertFalse(coordinator.uiState.value.isSpeakingToPhoneSpeaker)

        audioRouter.emitPhoneMicPcm(byteArrayOf(5, 6, 7, 8))
        runCurrent()
        assertEquals(1, geminiEngine.listenPcmChunks.size)
        assertArrayEquals(byteArrayOf(5, 6, 7, 8), geminiEngine.listenPcmChunks.single())
    }

    @Test
    fun testWavRecorderPlaybackTokenAndHeaderOverflowClampAndOfflineWavOverflowSafety() = runTest {
        // 1. WAV header clamps dataBytes to MAX_WAV_DATA_BYTES so chunkSize never overflows negative.
        val maxHeader = WavRecorder.buildWavHeader(dataBytes = Int.MAX_VALUE)
        val headerBuf = ByteBuffer.wrap(maxHeader).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(Int.MAX_VALUE, headerBuf.getInt(4))
        assertEquals(WavRecorder.MAX_WAV_DATA_BYTES, headerBuf.getInt(40))

        // 2. extractPcmFromWavBytes rejects overflow chunkSize safely without throwing.
        val malformedWav = ByteArray(20)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(malformedWav, 0)
        "WAVE".toByteArray(Charsets.US_ASCII).copyInto(malformedWav, 8)
        "data".toByteArray(Charsets.US_ASCII).copyInto(malformedWav, 12)
        ByteBuffer.wrap(malformedWav, 16, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(Int.MAX_VALUE)
        assertNull(OfflineMlKitTranslationEngine.extractPcmFromWavBytes(malformedWav))

        // 3. OfflineTtsSynthesizer.shutdown() immediately unblocks pending ensureInitialized().
        val dispatcher = StandardTestDispatcher(testScheduler)
        val synth = OfflineMlKitTranslationEngine.OfflineTtsSynthesizer(
            context = null,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            engineFactory = { _, _ ->
                // Never invokes onInit callback.
                object : OfflineMlKitTranslationEngine.TtsEngineAdapter {
                    override fun setLanguage(locale: Locale): Int = TextToSpeech.LANG_AVAILABLE
                    override fun synthesizeToFile(text: String, params: Bundle, file: File, utteranceId: String): Int =
                        TextToSpeech.SUCCESS
                    override fun stop() = Unit
                    override fun shutdown() = Unit
                }
            }
        )
        var initResult: Boolean? = null
        val initJob = launch {
            initResult = synth.ensureInitialized()
        }
        runCurrent()
        synth.shutdown()
        runCurrent()
        initJob.join()
        assertEquals(false, initResult)

        // 4. WavRecorder playbackToken prevents an earlier stopped playback's finally from clearing a restarted playback.
        val transport = FakeTranslationTransport()
        val rec = SavedRecording(
            id = "rec-1",
            fileName = "apods_64khz_test.wav",
            filePath = "/tmp/apods_64khz_test.wav",
            sizeBytes = 1024L,
            durationMs = 500L,
            createdAtEpochMs = 1_700_000_000_000L
        )
        val firstPlayGate = CompletableDeferred<Unit>()
        val secondPlayGate = CompletableDeferred<Unit>()
        var playAttempt = 0
        val player = object : WavAudioPlayer {
            override suspend fun playWavFile(filePath: String) {
                playAttempt++
                if (playAttempt == 1) {
                    firstPlayGate.await()
                } else {
                    secondPlayGate.await()
                }
            }

            override fun stop() = Unit
        }
        val recorder = WavRecorder(
            transport = object : RecorderTransport {
                override val snapshot = transport.snapshot
                override val events = transport.events
                override suspend fun sendPacket(raw: ByteArray): Boolean = transport.sendPacket(raw)
            },
            storage = object : RecordingStorage {
                override fun openSession(fileName: String, createdAtEpochMs: Long): RecordingSessionWriter =
                    object : RecordingSessionWriter {
                        override fun appendPcm(pcmBytes: ByteArray) = Unit
                        override fun finish(): SavedRecording? = null
                        override fun abort() = Unit
                    }

                override fun listRecordings(): List<SavedRecording> = listOf(rec)
                override fun deleteRecording(recording: SavedRecording): Boolean = true
            },
            player = player,
            decoderFactory = { FakeEldFrameDecoder() },
            scope = backgroundScope,
            ioDispatcher = dispatcher
        )
        runCurrent()

        recorder.togglePlayback(rec) // start #1
        runCurrent()
        assertEquals(rec.id, recorder.uiState.value.playingFileId)

        recorder.togglePlayback(rec) // stop #1
        recorder.togglePlayback(rec) // start #2 on same recording ID
        runCurrent()
        firstPlayGate.complete(Unit)
        runCurrent()
        assertEquals(rec.id, recorder.uiState.value.playingFileId)

        secondPlayGate.complete(Unit)
        runCurrent()
        assertNull(recorder.uiState.value.playingFileId)
    }

    private fun shortsToLeBytes(samples: ShortArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun leBytesToShorts(bytes: ByteArray): ShortArray {
        val count = bytes.size / 2
        return ShortArray(count) { i ->
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            ((hi shl 8) or lo).toShort()
        }
    }
}
