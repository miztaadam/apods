package com.fenix.apods.extras.audiopro.translation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.CommandResult
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.extras.audiopro.EldAudioDecoder
import com.fenix.apods.extras.audiopro.EldFrameDecoder
import com.fenix.apods.extras.audiopro.Stream64kTo16kResampler
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.aacp.AacpPacketCodec
import com.fenix.apods.protocol.aacp.MicrophoneFrameParser
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.protocol.model.StemPressType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

fun interface GeminiKeyProvider {
    suspend fun getGeminiApiKey(): String?
}

fun interface ForegroundStateProvider {
    fun isForeground(): Boolean
}

interface TranslationTransport {
    val snapshot: StateFlow<ApodsSnapshot>
    val events: SharedFlow<AacpEvent>
    val confirmedControls: StateFlow<Map<ControlId, ByteArray>>
    suspend fun sendPacket(raw: ByteArray): Boolean
    suspend fun setListeningMode(mode: ListeningMode): CommandResult
}

class EngineTranslationTransport(
    private val engine: ApodsEngine
) : TranslationTransport {
    override val snapshot: StateFlow<ApodsSnapshot> = engine.snapshot
    override val events: SharedFlow<AacpEvent> = engine.events
    override val confirmedControls: StateFlow<Map<ControlId, ByteArray>> = engine.confirmedControls
    override suspend fun sendPacket(raw: ByteArray): Boolean = engine.sendFireAndForget(raw)
    override suspend fun setListeningMode(mode: ListeningMode): CommandResult = engine.setListeningMode(mode)
}

interface TranslationAudioRouter {
    fun startPhoneMicCapture(onPcm16kChunk: (ByteArray) -> Unit): Boolean
    fun stopPhoneMicCapture()
    suspend fun playToAirPods(pcm16Bytes: ByteArray, sampleRateHz: Int)
    suspend fun playToPhoneSpeaker(pcm16Bytes: ByteArray, sampleRateHz: Int)
    fun stopAudioPlayback() {}
    fun duckMediaVolume()
    fun restoreMediaVolume()
    fun release()
}

/**
 * Android 15–17 audio router handling foreground-only phone `AudioRecord`, A2DP output for
 * incoming translated speech, `AudioDeviceInfo.TYPE_BUILTIN_SPEAKER` output for Operator replies,
 * and smooth media ducking/restoration.
 */
class AndroidTranslationAudioRouter(
    context: Context,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : TranslationAudioRouter {

    private val appContext = context.applicationContext
    private val audioManager: AudioManager? =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val micLock = Any()
    private var micRecordJob: Job? = null
    private var activeRecorder: AudioRecord? = null

    private val trackLock = Any()
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var playbackStopped = false

    private val duckLock = Any()
    private var savedMusicVolume: Int? = null
    private var duckedTargetVolume: Int? = null
    private var activeFocusRequest: AudioFocusRequest? = null

    @SuppressLint("MissingPermission")
    override fun startPhoneMicCapture(onPcm16kChunk: (ByteArray) -> Unit): Boolean {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }

        synchronized(micLock) {
            stopPhoneMicCaptureLocked()
            val minBuf = AudioRecord.getMinBufferSize(
                PHONE_MIC_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)

            val record = try {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(PHONE_MIC_SAMPLE_RATE_HZ)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .build()
            } catch (_: Throwable) {
                return false
            }

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { record.release() }
                return false
            }

            return try {
                record.startRecording()
                activeRecorder = record
                micRecordJob = scope.launch(ioDispatcher) {
                    val buffer = ByteArray(PHONE_MIC_CHUNK_BYTES)
                    try {
                        while (isActive) {
                            val read = record.read(buffer, 0, buffer.size)
                            if (read > 0) {
                                onPcm16kChunk(buffer.copyOfRange(0, read))
                            } else if (read < 0) {
                                break
                            }
                        }
                    } finally {
                        runCatching { record.stop() }
                        runCatching { record.release() }
                    }
                }
                true
            } catch (_: Throwable) {
                runCatching { record.release() }
                activeRecorder = null
                false
            }
        }
    }

    override fun stopPhoneMicCapture() {
        synchronized(micLock) {
            stopPhoneMicCaptureLocked()
        }
    }

    private fun stopPhoneMicCaptureLocked() {
        val job = micRecordJob
        val recorder = activeRecorder
        micRecordJob = null
        activeRecorder = null
        job?.cancel()
        if (recorder != null) {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
    }

    override suspend fun playToAirPods(pcm16Bytes: ByteArray, sampleRateHz: Int) {
        val preferredBt = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        playPcmBlocking(
            pcm16Bytes = pcm16Bytes,
            sampleRateHz = sampleRateHz,
            preferredDevice = preferredBt
        )
    }

    override suspend fun playToPhoneSpeaker(pcm16Bytes: ByteArray, sampleRateHz: Int) {
        val speaker = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
        playPcmBlocking(
            pcm16Bytes = pcm16Bytes,
            sampleRateHz = sampleRateHz,
            preferredDevice = speaker
        )
    }

    private suspend fun playPcmBlocking(
        pcm16Bytes: ByteArray,
        sampleRateHz: Int,
        preferredDevice: AudioDeviceInfo?
    ) = withContext(ioDispatcher) {
        if (pcm16Bytes.isEmpty()) return@withContext
        playbackStopped = false
        val safeRate = sampleRateHz.coerceIn(8_000, 96_000)
        val minBuf = AudioTrack.getMinBufferSize(
            safeRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(safeRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (preferredDevice != null) {
            runCatching { track.preferredDevice = preferredDevice }
        }

        synchronized(trackLock) {
            activeTrack = track
        }

        try {
            track.play()
            var offset = 0
            while (!playbackStopped && coroutineContext.isActive && offset < pcm16Bytes.size) {
                val chunk = minOf(minBuf, pcm16Bytes.size - offset)
                val written = track.write(pcm16Bytes, offset, chunk, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
            }
        } finally {
            synchronized(trackLock) {
                if (activeTrack === track) activeTrack = null
            }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    override fun stopAudioPlayback() {
        playbackStopped = true
        synchronized(trackLock) {
            activeTrack?.let { track ->
                runCatching { track.pause() }
                runCatching { track.flush() }
            }
        }
    }

    override fun duckMediaVolume() {
        val manager = audioManager ?: return
        synchronized(duckLock) {
            if (savedMusicVolume == null) {
                val current = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
                val target = if (current <= 0) 0 else (current * DUCK_RATIO).roundToInt().coerceIn(1, current)
                savedMusicVolume = current
                duckedTargetVolume = target
                runCatching {
                    manager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                }
            }
            if (activeFocusRequest == null) {
                val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .build()
                activeFocusRequest = focusReq
                runCatching { manager.requestAudioFocus(focusReq) }
            }
        }
    }

    override fun restoreMediaVolume() {
        val manager = audioManager ?: return
        synchronized(duckLock) {
            val saved = savedMusicVolume
            val expected = duckedTargetVolume
            savedMusicVolume = null
            duckedTargetVolume = null
            if (saved != null && (expected == null || manager.getStreamVolume(AudioManager.STREAM_MUSIC) == expected)) {
                runCatching {
                    manager.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0)
                }
            }
            activeFocusRequest?.let { req ->
                runCatching { manager.abandonAudioFocusRequest(req) }
            }
            activeFocusRequest = null
        }
    }

    override fun release() {
        stopPhoneMicCapture()
        stopAudioPlayback()
        restoreMediaVolume()
    }

    private companion object {
        const val PHONE_MIC_SAMPLE_RATE_HZ: Int = 16_000
        const val PHONE_MIC_CHUNK_BYTES: Int = 1280 // 40ms @ 16kHz 16-bit mono
        const val DUCK_RATIO: Float = 0.25f
    }
}

enum class TranslationStemTrigger(val label: String) {
    OFF("Off"),
    TRIPLE_PRESS("Triple Press"),
    LONG_PRESS("Long Press")
}

@Immutable
data class LiveTranslationUiState(
    val isAirPodsReady: Boolean = false,
    val isActive: Boolean = false,
    val isPhoneMicActive: Boolean = false,
    val isAirPodsMicStreaming: Boolean = false,
    val isSpeakingToPhoneSpeaker: Boolean = false,
    val isSpeakerPlaybackActive: Boolean = false,
    val isDownloadingModel: Boolean = false,
    val config: TranslationConfig = TranslationConfig(),
    val activeBackend: TranslationBackend? = null,
    val stemTrigger: TranslationStemTrigger = TranslationStemTrigger.OFF,
    val turns: List<TranscriptTurn> = emptyList(),
    val statusMessage: String? = null
)

/**
 * Coordinates two-way Live Translation across phone mic (foreground-only), AirPods 64kHz AAC-ELD
 * L2CAP mic (`0x58`), [GeminiLiveTranslationEngine], and [OfflineMlKitTranslationEngine].
 *
 * Enforces:
 * - Android 15–17 background mic safety: `startPhoneMicCapture` is NEVER called when `!isForeground`.
 * - Acoustic echo guard: Listen capture frames arriving while built-in speaker playback is active
 *   are muted/dropped until playback finishes.
 * - `AUTO` backend falls back seamlessly to offline ML Kit when Gemini API key is missing/blank.
 */
class LiveTranslationCoordinator(
    private val transport: TranslationTransport,
    private val audioRouter: TranslationAudioRouter,
    private val geminiKeyProvider: GeminiKeyProvider,
    private val foregroundStateProvider: ForegroundStateProvider,
    private val geminiEngine: TranslationEngine,
    private val offlineEngine: TranslationEngine,
    private val eldDecoderFactory: () -> EldFrameDecoder,
    private val scope: CoroutineScope
) {
    private val stateMutex = Mutex()
    private val resampler = Stream64kTo16kResampler()
    private val activeSpeakerPlaybackCount = AtomicInteger(0)

    private var activeEngine: TranslationEngine? = null
    private var engineCollectorJobs: List<Job> = emptyList()
    private var activeDecoder: EldFrameDecoder? = null
    private var savedListeningMode: ListeningMode? = null
    private var usePhoneMicForListen: Boolean = false

    @Volatile
    private var listenMutedForSpeakerPlayback: Boolean = false

    @Volatile
    private var isSpeakHoldActive: Boolean = false

    @Volatile
    var isUiForeground: Boolean = false
        private set

    private val sessionToken = AtomicInteger(0)
    private val playbackQueue = Channel<Pair<Int, TranslatedAudioChunk>>(Channel.UNLIMITED)

    private val _uiState = MutableStateFlow(
        LiveTranslationUiState(
            isAirPodsReady = transport.snapshot.value.connectionPhase == ConnectionPhase.READY
        )
    )
    val uiState: StateFlow<LiveTranslationUiState> = _uiState.asStateFlow()

    init {
        observeTransport()
        observePlaybackQueue()
    }

    fun updateConfig(transform: (TranslationConfig) -> TranslationConfig) {
        _uiState.update { current ->
            current.copy(config = transform(current.config))
        }
    }

    fun swapLanguages() {
        _uiState.update { current ->
            val cfg = current.config
            current.copy(
                config = cfg.copy(
                    sourceLang = cfg.targetLang,
                    targetLang = cfg.sourceLang
                )
            )
        }
    }

    fun setStemTrigger(trigger: TranslationStemTrigger) {
        _uiState.update { it.copy(stemTrigger = trigger) }
        if (transport.snapshot.value.connectionPhase == ConnectionPhase.READY) {
            scope.launch {
                syncStemTriggerConfig(trigger)
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    suspend fun onStemTrigger(
        isForeground: Boolean = foregroundStateProvider.isForeground()
    ): Boolean {
        val currentlyActive = stateMutex.withLock { _uiState.value.isActive }
        return if (currentlyActive) {
            stopTranslation()
            false
        } else {
            startTranslation(isForeground = isForeground)
        }
    }

    suspend fun startTranslation(
        isForeground: Boolean = foregroundStateProvider.isForeground()
    ): Boolean = stateMutex.withLock {
        if (_uiState.value.isActive) return true

        val config = _uiState.value.config
        val apiKey = try {
            geminiKeyProvider.getGeminiApiKey()?.trim().orEmpty()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ""
        }

        val (selectedEngine, resolvedBackend, fallbackNotice) = when (config.backend) {
            TranslationBackend.GEMINI_LIVE -> {
                if (apiKey.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            statusMessage = "Add a Gemini API key in Settings or choose Auto / Offline ML Kit"
                        )
                    }
                    return false
                }
                Triple(geminiEngine, TranslationBackend.GEMINI_LIVE, null)
            }

            TranslationBackend.OFFLINE_MLKIT -> {
                Triple(offlineEngine, TranslationBackend.OFFLINE_MLKIT, null)
            }

            TranslationBackend.AUTO -> {
                if (apiKey.isEmpty()) {
                    Triple(
                        offlineEngine,
                        TranslationBackend.OFFLINE_MLKIT,
                        "Gemini API key not set — using offline ML Kit translation"
                    )
                } else {
                    Triple(geminiEngine, TranslationBackend.GEMINI_LIVE, null)
                }
            }
        }

        val isReady = transport.snapshot.value.connectionPhase == ConnectionPhase.READY
        if (!isForeground && !isReady) {
            _uiState.update {
                it.copy(
                    isAirPodsReady = false,
                    statusMessage = "AirPods must be connected for background L2CAP translation"
                )
            }
            return false
        }

        val currentToken = sessionToken.incrementAndGet()
        activeEngine = selectedEngine
        startEngineCollectors(selectedEngine, currentToken)

        try {
            selectedEngine.startSession(config)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            cancelEngineCollectors()
            activeEngine = null
            _uiState.update {
                it.copy(
                    statusMessage = "Translation backend error: ${t.message ?: "start failed"}"
                )
            }
            return false
        }

        if (isReady) {
            val prevMode = transport.snapshot.value.listeningMode
            if (prevMode != ListeningMode.TRANSPARENCY) {
                savedListeningMode = prevMode
                runCatching { transport.setListeningMode(ListeningMode.TRANSPARENCY) }
            }
        }
        runCatching { audioRouter.duckMediaVolume() }

        var phoneMicStarted = false
        var airPodsMicStarted = false
        if (isForeground) {
            phoneMicStarted = runCatching {
                audioRouter.startPhoneMicCapture { pcm16k ->
                    handlePhoneListenPcm(pcm16k)
                }
            }.getOrDefault(false)
            usePhoneMicForListen = phoneMicStarted
            if (!phoneMicStarted && isReady) {
                airPodsMicStarted = startAirPodsMicStreamLocked()
            }
        } else {
            // Android 15-17 Background Rule: strictly L2CAP 0x58 stream, NEVER start phone AudioRecord.
            usePhoneMicForListen = false
            airPodsMicStarted = startAirPodsMicStreamLocked()
            if (!airPodsMicStarted) {
                stopTranslationLocked(restoreMode = true)
                _uiState.update {
                    it.copy(statusMessage = "Failed to start AirPods 64 kHz L2CAP microphone stream")
                }
                return false
            }
        }

        _uiState.update {
            it.copy(
                isActive = true,
                isPhoneMicActive = phoneMicStarted,
                isAirPodsMicStreaming = airPodsMicStarted,
                isSpeakingToPhoneSpeaker = false,
                activeBackend = resolvedBackend,
                statusMessage = fallbackNotice ?: it.statusMessage
            )
        }
        true
    }

    suspend fun stopTranslation() {
        stateMutex.withLock {
            stopTranslationLocked(restoreMode = true)
        }
    }

    suspend fun startSpeaking(): Boolean = stateMutex.withLock {
        if (!_uiState.value.isActive || !_uiState.value.config.twoWayEnabled) return@withLock false
        if (transport.snapshot.value.connectionPhase != ConnectionPhase.READY) {
            _uiState.update {
                it.copy(statusMessage = "Connect AirPods Pro 3 to speak through AirPods mic")
            }
            return@withLock false
        }
        isSpeakHoldActive = true
        val streaming = if (_uiState.value.isAirPodsMicStreaming) {
            true
        } else {
            startAirPodsMicStreamLocked()
        }
        if (!streaming) {
            isSpeakHoldActive = false
            return@withLock false
        }
        _uiState.update {
            it.copy(
                isSpeakingToPhoneSpeaker = true,
                isAirPodsMicStreaming = true
            )
        }
        true
    }

    suspend fun stopSpeaking() {
        stateMutex.withLock {
            if (!isSpeakHoldActive) return@withLock
            isSpeakHoldActive = false
            _uiState.update { it.copy(isSpeakingToPhoneSpeaker = false) }

            val engine = activeEngine
            if (engine != null) {
                runCatching { engine.finishTurn(TranslationChannel.SPEAK_TO_PHONE_SPEAKER) }
            }
            if (usePhoneMicForListen && _uiState.value.isAirPodsMicStreaming) {
                stopAirPodsMicStreamLocked()
            }
        }
    }

    fun setUiForeground(foreground: Boolean) {
        isUiForeground = foreground
        scope.launch {
            stateMutex.withLock {
                if (!_uiState.value.isActive) return@withLock
                if (!foreground && _uiState.value.isPhoneMicActive) {
                    // Android 15-17 background transition: immediately drop phone mic capture.
                    runCatching { audioRouter.stopPhoneMicCapture() }
                    usePhoneMicForListen = false
                    val l2capStarted = if (transport.snapshot.value.connectionPhase == ConnectionPhase.READY &&
                        !_uiState.value.isAirPodsMicStreaming
                    ) {
                        startAirPodsMicStreamLocked()
                    } else {
                        _uiState.value.isAirPodsMicStreaming
                    }
                    _uiState.update {
                        it.copy(
                            isPhoneMicActive = false,
                            isAirPodsMicStreaming = l2capStarted
                        )
                    }
                }
            }
        }
    }

    private fun handlePhoneListenPcm(pcm16kBytes: ByteArray) {
        if (!_uiState.value.isActive) return
        if (listenMutedForSpeakerPlayback || isSpeakHoldActive) {
            // Acoustic echo guard: drop listen frames while phone speaker plays or Operator speaks.
            return
        }
        val engine = activeEngine ?: return
        scope.launch {
            runCatching { engine.feedListenPcm(pcm16kBytes) }
                .onFailure { t ->
                    if (t !is CancellationException) {
                        surfaceError("Listen stream error", t)
                    }
                }
        }
    }

    private fun observeTransport() {
        scope.launch {
            transport.snapshot
                .map { it.connectionPhase }
                .distinctUntilChanged()
                .collect { phase ->
                    val ready = phase == ConnectionPhase.READY
                    stateMutex.withLock {
                        _uiState.update { it.copy(isAirPodsReady = ready) }
                        if (!ready && _uiState.value.isActive && !_uiState.value.isPhoneMicActive) {
                            stopTranslationLocked(restoreMode = false)
                            _uiState.update {
                                it.copy(statusMessage = "AirPods disconnected — Live Translation stopped")
                            }
                        } else if (!ready && _uiState.value.isAirPodsMicStreaming) {
                            stopAirPodsMicStreamLocked()
                        }
                    }
                    if (ready && _uiState.value.stemTrigger != TranslationStemTrigger.OFF) {
                        syncStemTriggerConfig(_uiState.value.stemTrigger)
                    }
                }
        }

        scope.launch {
            transport.events.collect { event ->
                when (event) {
                    is AacpEvent.MicrophoneFrames -> handleAirPodsMicFrames(event)
                    is AacpEvent.StemPress -> handleStemPress(event.event.type)
                    else -> Unit
                }
            }
        }
    }

    private suspend fun handleAirPodsMicFrames(event: AacpEvent.MicrophoneFrames) {
        val pcm16kChunks = ArrayList<ByteArray>(event.frames.size)
        val speaking = isSpeakHoldActive

        stateMutex.withLock {
            if (!_uiState.value.isActive || !_uiState.value.isAirPodsMicStreaming) return
            if (!speaking && listenMutedForSpeakerPlayback) {
                return
            }
            val decoder = activeDecoder ?: return
            try {
                for (unit in event.frames) {
                    val pcm64k = decoder.decodeToPcm64k(unit.aacEldBytes)
                    if (pcm64k.isNotEmpty()) {
                        val pcm16k = resampler.process(pcm64k)
                        if (pcm16k.isNotEmpty()) {
                            pcm16kChunks.add(pcm16k)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                surfaceError("AAC-ELD decode error", t)
                stopAirPodsMicStreamLocked()
                return
            }
        }

        val engine = activeEngine ?: return
        for (chunk in pcm16kChunks) {
            try {
                if (speaking) {
                    engine.feedSpeakPcm(chunk)
                } else if (!listenMutedForSpeakerPlayback) {
                    engine.feedListenPcm(chunk)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                surfaceError("Translation stream error", t)
            }
        }
    }

    private suspend fun handleStemPress(pressType: StemPressType) {
        val trigger = _uiState.value.stemTrigger
        val matches = when (trigger) {
            TranslationStemTrigger.OFF -> false
            TranslationStemTrigger.TRIPLE_PRESS -> pressType == StemPressType.TRIPLE
            TranslationStemTrigger.LONG_PRESS -> pressType == StemPressType.LONG
        }
        if (matches) {
            onStemTrigger(foregroundStateProvider.isForeground())
        }
    }

    private fun startEngineCollectors(engine: TranslationEngine, token: Int) {
        cancelEngineCollectors()
        val transcriptJob = scope.launch {
            engine.transcripts.collect { turn ->
                upsertTurn(turn)
            }
        }
        val audioJob = scope.launch {
            engine.translatedAudio.collect { chunk ->
                if (_uiState.value.isActive && sessionToken.get() == token && chunk.pcm16Bytes.isNotEmpty()) {
                    if (chunk.channel == TranslationChannel.SPEAK_TO_PHONE_SPEAKER) {
                        listenMutedForSpeakerPlayback = true
                        _uiState.update { it.copy(isSpeakerPlaybackActive = true) }
                    }
                    playbackQueue.trySend(token to chunk)
                }
            }
        }
        val statusJob = scope.launch {
            engine.statuses.collect { status ->
                _uiState.update {
                    it.copy(
                        isDownloadingModel = status.isDownloadingModel,
                        statusMessage = status.message
                    )
                }
            }
        }
        engineCollectorJobs = listOf(transcriptJob, audioJob, statusJob)
    }

    private fun cancelEngineCollectors() {
        engineCollectorJobs.forEach { it.cancel() }
        engineCollectorJobs = emptyList()
    }

    private fun observePlaybackQueue() {
        scope.launch {
            for ((token, chunk) in playbackQueue) {
                if (!_uiState.value.isActive || sessionToken.get() != token) continue
                when (chunk.channel) {
                    TranslationChannel.LISTEN_TO_AIRPODS -> {
                        try {
                            audioRouter.playToAirPods(chunk.pcm16Bytes, chunk.sampleRateHz)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            surfaceError("AirPods audio playback error", t)
                        }
                    }

                    TranslationChannel.SPEAK_TO_PHONE_SPEAKER -> {
                        activeSpeakerPlaybackCount.incrementAndGet()
                        listenMutedForSpeakerPlayback = true
                        _uiState.update { it.copy(isSpeakerPlaybackActive = true) }
                        try {
                            audioRouter.playToPhoneSpeaker(chunk.pcm16Bytes, chunk.sampleRateHz)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            surfaceError("Phone speaker playback error", t)
                        } finally {
                            if (activeSpeakerPlaybackCount.decrementAndGet() <= 0) {
                                activeSpeakerPlaybackCount.set(0)
                                listenMutedForSpeakerPlayback = false
                                _uiState.update { it.copy(isSpeakerPlaybackActive = false) }
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun startAirPodsMicStreamLocked(): Boolean {
        if (transport.snapshot.value.connectionPhase != ConnectionPhase.READY) return false
        if (_uiState.value.isAirPodsMicStreaming && activeDecoder != null) return true

        val decoder = try {
            eldDecoderFactory()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            surfaceError("AAC-ELD decoder initialization failed", t)
            return false
        }

        val sent = try {
            transport.sendPacket(MicrophoneFrameParser.encodeStartStream())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            runCatching { decoder.close() }
            surfaceError("AirPods mic start failed", t)
            return false
        }

        if (!sent) {
            runCatching { decoder.close() }
            return false
        }

        resampler.reset()
        activeDecoder = decoder
        _uiState.update { it.copy(isAirPodsMicStreaming = true) }
        return true
    }

    private suspend fun stopAirPodsMicStreamLocked() {
        val decoder = activeDecoder
        activeDecoder = null
        resampler.reset()
        runCatching { decoder?.close() }
        if (transport.snapshot.value.connectionPhase == ConnectionPhase.READY) {
            runCatching { transport.sendPacket(MicrophoneFrameParser.encodeStopStream()) }
        }
        _uiState.update { it.copy(isAirPodsMicStreaming = false) }
    }

    private suspend fun stopTranslationLocked(restoreMode: Boolean) {
        if (!_uiState.value.isActive && activeEngine == null) return

        sessionToken.incrementAndGet()
        isSpeakHoldActive = false
        listenMutedForSpeakerPlayback = false
        activeSpeakerPlaybackCount.set(0)
        usePhoneMicForListen = false

        while (playbackQueue.tryReceive().isSuccess) {
            // Drain queued chunks from ended session.
        }
        runCatching { audioRouter.stopAudioPlayback() }
        runCatching { audioRouter.stopPhoneMicCapture() }
        if (_uiState.value.isAirPodsMicStreaming || activeDecoder != null) {
            stopAirPodsMicStreamLocked()
        }

        cancelEngineCollectors()
        val engine = activeEngine
        activeEngine = null
        if (engine != null) {
            runCatching { engine.stopSession() }
        }

        runCatching { audioRouter.restoreMediaVolume() }

        val prevMode = savedListeningMode
        savedListeningMode = null
        if (restoreMode &&
            prevMode != null &&
            transport.snapshot.value.connectionPhase == ConnectionPhase.READY &&
            transport.snapshot.value.listeningMode != prevMode
        ) {
            runCatching { transport.setListeningMode(prevMode) }
        }

        _uiState.update {
            it.copy(
                isActive = false,
                isPhoneMicActive = false,
                isAirPodsMicStreaming = false,
                isSpeakingToPhoneSpeaker = false,
                isSpeakerPlaybackActive = false,
                isDownloadingModel = false
            )
        }
    }

    private suspend fun syncStemTriggerConfig(trigger: TranslationStemTrigger) {
        val existingMask = transport.confirmedControls.value[ControlId.RAW_GESTURES_CONFIG]
            ?.firstOrNull()
            ?.toInt()
            ?: 0
        val single = (existingMask and 0x01) != 0
        val double = (existingMask and 0x02) != 0
        val packet = AacpPacketCodec.encodeRawGesturesConfig(
            single = single,
            double = double,
            triple = trigger == TranslationStemTrigger.TRIPLE_PRESS,
            long = trigger == TranslationStemTrigger.LONG_PRESS
        )
        runCatching { transport.sendPacket(packet) }
    }

    private fun upsertTurn(turn: TranscriptTurn) {
        _uiState.update { current ->
            val updated = current.turns.toMutableList()
            val idx = updated.indexOfFirst { it.id == turn.id }
            if (idx >= 0) {
                updated[idx] = turn
            } else {
                updated.add(turn)
            }
            if (updated.size > MAX_TRANSCRIPT_TURNS) {
                updated.subList(0, updated.size - MAX_TRANSCRIPT_TURNS).clear()
            }
            current.copy(turns = updated)
        }
    }

    private fun surfaceError(prefix: String, t: Throwable) {
        _uiState.update {
            it.copy(statusMessage = "$prefix: ${t.message ?: "unexpected error"}")
        }
    }

    companion object {
        private const val MAX_TRANSCRIPT_TURNS: Int = 80

        fun createAndroid(
            context: Context,
            engine: ApodsEngine,
            isAppForeground: () -> Boolean,
            scope: CoroutineScope
        ): LiveTranslationCoordinator {
            val keyProvider = GeminiKeyProvider {
                engine.keyStore.getSecret(GEMINI_API_KEY_SECRET_NAME)
            }
            var created: LiveTranslationCoordinator? = null
            val coordinator = LiveTranslationCoordinator(
                transport = EngineTranslationTransport(engine),
                audioRouter = AndroidTranslationAudioRouter(context, scope),
                geminiKeyProvider = keyProvider,
                foregroundStateProvider = ForegroundStateProvider {
                    isAppForeground() && (created?.isUiForeground == true)
                },
                geminiEngine = GeminiLiveTranslationEngine(
                    apiKeyProvider = { keyProvider.getGeminiApiKey() },
                    scope = scope
                ),
                offlineEngine = OfflineMlKitTranslationEngine(
                    context = context,
                    scope = scope
                ),
                eldDecoderFactory = { EldAudioDecoder() },
                scope = scope
            )
            created = coordinator
            return coordinator
        }

        const val GEMINI_API_KEY_SECRET_NAME: String = "gemini_api_key"
    }
}
