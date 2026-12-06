package com.fenix.apods.extras.audiopro

import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.CommandResult
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.extras.audiopro.EldFrameDecoder
import com.fenix.apods.extras.audiopro.translation.ForegroundStateProvider
import com.fenix.apods.extras.audiopro.translation.GeminiKeyProvider
import com.fenix.apods.extras.audiopro.translation.GeminiLiveTranslationEngine
import com.fenix.apods.extras.audiopro.translation.LiveTranslationCoordinator
import com.fenix.apods.extras.audiopro.translation.OfflineMlKitTranslationEngine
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
import com.fenix.apods.protocol.aacp.MicAccessUnit
import com.fenix.apods.protocol.aacp.MicrophoneFrameParser
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.protocol.model.PodSide
import com.fenix.apods.protocol.model.StemPressEvent
import com.fenix.apods.protocol.model.StemPressType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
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
        )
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
    }

    private class FakeTranslationAudioRouter : TranslationAudioRouter {
        var startPhoneMicCalls = 0
        var stopPhoneMicCalls = 0
        var duckCalls = 0
        var restoreCalls = 0
        var releaseCalls = 0
        var phoneMicEnabled = true

        private var phoneMicCallback: ((ByteArray) -> Unit)? = null
        val airPodsPlayedChunks = mutableListOf<Pair<ByteArray, Int>>()
        val speakerPlayedChunks = mutableListOf<Pair<ByteArray, Int>>()
        var pendingSpeakerGate: CompletableDeferred<Unit>? = null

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
            pendingSpeakerGate?.await()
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
        var lastConfig: TranslationConfig? = null
        val listenPcmChunks = mutableListOf<ByteArray>()
        val speakPcmChunks = mutableListOf<ByteArray>()

        override suspend fun startSession(config: TranslationConfig) {
            startCalls++
            lastConfig = config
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
        // Exact 4:1 sample & byte ratio: 6400 samples @ 64kHz (100ms) -> 1600 samples @ 16kHz (100ms)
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

        // Sine amplitude preservation at 1kHz (4-tap box filter gain ~0.994)
        val peak = outputSamples16k.maxOf { abs(it.toInt()) }
        assertTrue("Expected peak near 19800, was $peak", peak in 19_000..20_100)

        // Constant DC preservation and boundary Int16 clamping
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
        assertEquals(16, buf.getInt(16)) // PCM subchunk1 size
        assertEquals(1.toShort(), buf.getShort(20)) // AudioFormat PCM = 1
        assertEquals(1.toShort(), buf.getShort(22)) // Channels = 1 (mono)
        assertEquals(64_000, buf.getInt(24)) // SampleRate = 64000
        assertEquals(128_000, buf.getInt(28)) // ByteRate = 64000 * 1 * 2 = 128000
        assertEquals(2.toShort(), buf.getShort(32)) // BlockAlign = 2
        assertEquals(16.toShort(), buf.getShort(34)) // BitsPerSample = 16
        assertEquals("data", String(header, 36, 4, Charsets.US_ASCII))
        assertEquals(dataBytes, buf.getInt(40))
    }

    @Test
    fun testBackgroundStemTriggerUsesPureL2capMicWithoutPhoneMic() =
        runTest(StandardTestDispatcher()) {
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
                scope = backgroundScope
            )
            runCurrent()

            // Trigger while backgrounded / screen-locked (isForeground = false)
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

            // Incoming 0x58 AAC-ELD frame decodes, downsamples 64k -> 16k, and feeds engine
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
    fun testSpeakerPlaybackMutesListenCaptureToPreventFeedbackLoop() =
        runTest(StandardTestDispatcher()) {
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
                scope = backgroundScope
            )
            runCurrent()

            assertTrue(coordinator.startTranslation(isForeground = true))
            runCurrent()
            assertEquals(1, audioRouter.startPhoneMicCalls)

            // Normal Listen capture passes through
            audioRouter.emitPhoneMicPcm(byteArrayOf(1, 2, 3, 4))
            runCurrent()
            assertEquals(1, geminiEngine.listenPcmChunks.size)

            // Start Speak playback to built-in speaker and hold it open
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

            assertTrue(
                "Echo guard must mark speaker playback active while speaker AudioTrack plays",
                coordinator.uiState.value.isSpeakerPlaybackActive
            )

            // Listen PCM frames arriving while speaker playback is active MUST be muted/dropped
            audioRouter.emitPhoneMicPcm(byteArrayOf(5, 6, 7, 8))
            audioRouter.emitPhoneMicPcm(byteArrayOf(9, 10, 11, 12))
            runCurrent()
            assertEquals(
                "Listen capture must stay muted during phone speaker playback",
                1,
                geminiEngine.listenPcmChunks.size
            )

            // Complete speaker playback -> Listen capture resumes cleanly
            speakerGate.complete(Unit)
            runCurrent()
            assertFalse(coordinator.uiState.value.isSpeakerPlaybackActive)

            audioRouter.emitPhoneMicPcm(byteArrayOf(13, 14, 15, 16))
            runCurrent()
            assertEquals(2, geminiEngine.listenPcmChunks.size)
            assertArrayEquals(byteArrayOf(13, 14, 15, 16), geminiEngine.listenPcmChunks[1])
        }

    @Test
    fun testFallsBackToOfflineEngineWhenApiKeyMissing() =
        runTest(StandardTestDispatcher()) {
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
                scope = backgroundScope
            )
            runCurrent()

            // Null API key under AUTO -> offline ML Kit cleanly with zero errors
            assertTrue(coordinator.startTranslation(isForeground = true))
            runCurrent()
            assertEquals(1, offlineEngine.startCalls)
            assertEquals(0, geminiEngine.startCalls)
            assertEquals(TranslationBackend.OFFLINE_MLKIT, coordinator.uiState.value.activeBackend)
            assertNotNull(coordinator.uiState.value.statusMessage)
            coordinator.stopTranslation()
            runCurrent()

            // Blank whitespace API key under AUTO -> still offline ML Kit
            storedKey = "   "
            assertTrue(coordinator.startTranslation(isForeground = true))
            runCurrent()
            assertEquals(2, offlineEngine.startCalls)
            assertEquals(0, geminiEngine.startCalls)
            assertEquals(TranslationBackend.OFFLINE_MLKIT, coordinator.uiState.value.activeBackend)
            coordinator.stopTranslation()
            runCurrent()

            // Present API key under AUTO -> Gemini Live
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
    fun testWavRecorderWritesRiffHeaderAndIsolatesDecoderErrors() =
        runTest(StandardTestDispatcher()) {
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
                scope = backgroundScope
            )
            runCurrent()

            assertTrue(recorder.startRecording())
            runCurrent()
            assertTrue(transport.sentPackets.any { it.contentEquals(MicrophoneFrameParser.encodeStartStream()) })

            transport.emitEvent(AacpEvent.MicrophoneFrames(listOf(MicAccessUnit(1u, byteArrayOf(1, 2)))))
            runCurrent()
            assertEquals(64, writtenBytes.size)

            // Inject MediaCodec failure -> must isolate into UI state, stop gracefully, and finalize WAV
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
    fun testAacpTripleStemPressInBackgroundTriggersPureL2capTranslation() =
        runTest(StandardTestDispatcher()) {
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
                scope = backgroundScope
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
