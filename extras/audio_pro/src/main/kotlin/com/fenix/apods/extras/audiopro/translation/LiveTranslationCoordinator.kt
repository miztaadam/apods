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
import androidx.core.content.edit
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.MicStreamAcquireResult
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.CommandResult
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.extras.audiopro.EldAudioDecoder
import com.fenix.apods.extras.audiopro.EldFrameDecoder
import com.fenix.apods.extras.audiopro.Stream64kTo16kResampler
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.aacp.AacpPacketCodec
import com.fenix.apods.protocol.aacp.MicAccessUnit
import com.fenix.apods.protocol.aacp.MicrophoneFrameParser
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.protocol.model.StemPressType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

fun interface GeminiKeyProvider {
    suspend fun getGeminiApiKey(): String?
}

fun interface ForegroundStateProvider {
    fun isForeground(): Boolean
}

interface TranslationPreferencesStore {
    var stemTrigger: TranslationStemTrigger
}

class InMemoryTranslationPreferencesStore(
    override var stemTrigger: TranslationStemTrigger = TranslationStemTrigger.OFF
) : TranslationPreferencesStore

class SharedPreferencesTranslationStore(
    context: Context
) : TranslationPreferencesStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var stemTrigger: TranslationStemTrigger
        get() {
            val raw = prefs.getString(KEY_STEM_TRIGGER, null)
            return TranslationStemTrigger.entries.firstOrNull { it.name == raw }
                ?: TranslationStemTrigger.OFF
        }
        set(value) {
            prefs.edit { putString(KEY_STEM_TRIGGER, value.name) }
        }

    private companion object {
        const val PREFS_NAME = "apods_audio_pro_prefs"
        const val KEY_STEM_TRIGGER = "stem_trigger"
    }
}

interface TranslationTransport {
    val snapshot: StateFlow<ApodsSnapshot>
    val events: SharedFlow<AacpEvent>
    val confirmedControls: StateFlow<Map<ControlId, ByteArray>>
    suspend fun sendPacket(raw: ByteArray): Boolean
    suspend fun setListeningMode(mode: ListeningMode): CommandResult

    suspend fun acquireMicStream(owner: String): MicStreamAcquireResult =
        if (sendPacket(MicrophoneFrameParser.encodeStartStream())) {
            MicStreamAcquireResult.Acquired
        } else {
            MicStreamAcquireResult.TransportFailed
        }

    suspend fun releaseMicStream(owner: String, sendStopPacket: Boolean = true): Boolean =
        if (sendStopPacket) sendPacket(MicrophoneFrameParser.encodeStopStream()) else true

    fun currentMicStreamOwner(): String? = null

    suspend fun updateRawGestureSubscription(
        owner: String,
        single: Boolean = false,
        double: Boolean = false,
        triple: Boolean = false,
        long: Boolean = false
    ): Boolean = sendPacket(
        AacpPacketCodec.encodeRawGesturesConfig(
            single = single,
            double = double,
            triple = triple,
            long = long
        )
    )
}

class EngineTranslationTransport(
    private val engine: ApodsEngine
) : TranslationTransport {
    override val snapshot: StateFlow<ApodsSnapshot> = engine.snapshot
    override val events: SharedFlow<AacpEvent> = engine.events
    override val confirmedControls: StateFlow<Map<ControlId, ByteArray>> = engine.confirmedControls
    override suspend fun sendPacket(raw: ByteArray): Boolean = engine.sendFireAndForget(raw)
    override suspend fun setListeningMode(mode: ListeningMode): CommandResult = engine.setListeningMode(mode)
    override suspend fun acquireMicStream(owner: String): MicStreamAcquireResult =
        engine.acquireMicStream(owner)

    override suspend fun releaseMicStream(owner: String, sendStopPacket: Boolean): Boolean =
        engine.releaseMicStream(owner, sendStopPacket)

    override fun currentMicStreamOwner(): String? = engine.currentMicStreamOwner()

    override suspend fun updateRawGestureSubscription(
        owner: String,
        single: Boolean,
        double: Boolean,
        triple: Boolean,
        long: Boolean
    ): Boolean = engine.updateRawGestureSubscription(
        owner = owner,
        single = single,
        double = double,
        triple = triple,
        long = long
    )
}

interface TranslationAudioRouter {
    fun startPhoneMicCapture(onPcm16kChunk: (ByteArray) -> Unit): Boolean
    fun stopPhoneMicCapture()
    fun beginPlaybackSession() {}
    suspend fun playToAirPods(pcm16Bytes: ByteArray, sampleRateHz: Int)
    suspend fun playToPhoneSpeaker(pcm16Bytes: ByteArray, sampleRateHz: Int)
    suspend fun drainPlayback(channel: TranslationChannel) {}
    fun stopAudioPlayback() {}
    fun duckMediaVolume()
    fun restoreMediaVolume()
    fun release()
}

internal interface RouteTrackHandle {
    val isPlaying: Boolean
    val playbackHeadFrames: Long
    fun play()
    fun writeBlocking(bytes: ByteArray, offset: Int, size: Int): Int
    fun pause()
    fun flush()
    fun stop()
    fun release()
}

private class AndroidAudioTrackHandle(
    private val track: AudioTrack
) : RouteTrackHandle {
    override val isPlaying: Boolean
        get() = track.playState == AudioTrack.PLAYSTATE_PLAYING

    override val playbackHeadFrames: Long
        get() = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL

    override fun play() {
        track.play()
    }

    override fun writeBlocking(bytes: ByteArray, offset: Int, size: Int): Int =
        track.write(bytes, offset, size, AudioTrack.WRITE_BLOCKING)

    override fun pause() {
        track.pause()
    }

    override fun flush() {
        track.flush()
    }

    override fun stop() {
        track.stop()
    }

    override fun release() {
        track.release()
    }
}

/**
 * Coordinates serialized per-route `AudioTrack` reuse, playback-head draining, and non-blocking
 * stop interrupts so `release()` always executes under `route.mutex` on [ioDispatcher] while an
 * explicit playback generation prevents stale chunks from reviving playback after stop.
 */
internal class RoutePlaybackController(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val trackFactory: (sampleRateHz: Int, preferredDevice: AudioDeviceInfo?) -> RouteTrackHandle
) {
    private class RouteAudioStream {
        val mutex = Mutex()
        val trackLock = Any()
        var track: RouteTrackHandle? = null
        var sampleRateHz: Int = 0
        var totalFramesWritten: Long = 0L
        var trackGeneration: Int = 0
    }

    private val airPodsStream = RouteAudioStream()
    private val speakerStream = RouteAudioStream()

    private val sessionLock = Any()
    private val playbackGeneration = AtomicInteger(0)

    @Volatile
    private var playbackStopped = false

    fun beginPlaybackSession() {
        synchronized(sessionLock) {
            playbackGeneration.incrementAndGet()
            playbackStopped = false
        }
    }

    suspend fun stream(
        channel: TranslationChannel,
        pcm16Bytes: ByteArray,
        sampleRateHz: Int,
        preferredDeviceProvider: () -> AudioDeviceInfo? = { null }
    ) = withContext(ioDispatcher) {
        if (pcm16Bytes.isEmpty()) return@withContext
        val route = routeFor(channel)
        val safeRate = sampleRateHz.coerceIn(8_000, 96_000)

        route.mutex.withLock {
            val activeGen = playbackGeneration.get()
            if (playbackStopped) return@withLock

            val existing = synchronized(route.trackLock) { route.track }
            if (existing != null) {
                if (route.trackGeneration != activeGen) {
                    releaseRouteTrackLocked(route)
                } else if (route.sampleRateHz != safeRate) {
                    drainAndResetRouteLocked(route, activeGen)
                }
            }

            if (playbackStopped || playbackGeneration.get() != activeGen) return@withLock

            val track = synchronized(route.trackLock) { route.track } ?: run {
                val created = trackFactory(safeRate, preferredDeviceProvider())
                if (playbackStopped || playbackGeneration.get() != activeGen) {
                    runCatching { created.release() }
                    return@withLock
                }
                synchronized(route.trackLock) {
                    route.track = created
                }
                route.sampleRateHz = safeRate
                route.totalFramesWritten = 0L
                route.trackGeneration = activeGen
                created
            }

            try {
                if (!track.isPlaying) {
                    track.play()
                }
                var offset = 0
                while (!playbackStopped &&
                    playbackGeneration.get() == activeGen &&
                    coroutineContext.isActive &&
                    offset < pcm16Bytes.size
                ) {
                    val chunk = minOf(STREAM_WRITE_CHUNK_BYTES, pcm16Bytes.size - offset)
                    val written = track.writeBlocking(pcm16Bytes, offset, chunk)
                    if (written <= 0) break
                    offset += written
                    route.totalFramesWritten += (written / 2L)
                }
            } catch (t: Throwable) {
                releaseRouteTrackLocked(route)
                throw t
            } finally {
                if (playbackStopped || playbackGeneration.get() != activeGen || !coroutineContext.isActive) {
                    releaseRouteTrackLocked(route)
                }
            }
        }
    }

    suspend fun drain(channel: TranslationChannel) {
        val route = routeFor(channel)
        withContext(ioDispatcher) {
            route.mutex.withLock {
                val activeGen = playbackGeneration.get()
                drainAndResetRouteLocked(route, activeGen)
            }
        }
    }

    fun stopAudioPlayback() {
        val stopGen = synchronized(sessionLock) {
            playbackStopped = true
            playbackGeneration.incrementAndGet()
        }
        interruptRoute(airPodsStream)
        interruptRoute(speakerStream)
        scope.launch(ioDispatcher + NonCancellable) {
            releaseRouteOnStop(airPodsStream, stopGen)
            releaseRouteOnStop(speakerStream, stopGen)
        }
    }

    private fun interruptRoute(route: RouteAudioStream) {
        synchronized(route.trackLock) {
            val track = route.track ?: return
            runCatching { track.pause() }
            runCatching { track.flush() }
        }
    }

    private suspend fun releaseRouteOnStop(route: RouteAudioStream, stopGen: Int) {
        route.mutex.withLock {
            val hasTrack = synchronized(route.trackLock) { route.track != null }
            if (hasTrack && (playbackStopped || route.trackGeneration < stopGen)) {
                releaseRouteTrackLocked(route)
            }
        }
    }

    private suspend fun drainAndResetRouteLocked(route: RouteAudioStream, expectedGen: Int) {
        val track = synchronized(route.trackLock) { route.track } ?: return
        val writtenFrames = route.totalFramesWritten
        val rate = route.sampleRateHz.coerceAtLeast(8_000)

        try {
            if (route.trackGeneration == expectedGen &&
                !playbackStopped &&
                playbackGeneration.get() == expectedGen &&
                writtenFrames > 0L
            ) {
                // In MODE_STREAM, stop() marks end-of-stream so buffered audio drains cleanly.
                runCatching { track.stop() }
                val startHead = runCatching { track.playbackHeadFrames }.getOrDefault(writtenFrames)
                val remainingFrames = (writtenFrames - startHead).coerceAtLeast(0L)
                if (remainingFrames > 0L) {
                    val maxWaitMs = ((remainingFrames * 1_000L) / rate + 350L).coerceIn(150L, 4_000L)
                    var elapsedMs = 0L
                    while (!playbackStopped &&
                        playbackGeneration.get() == expectedGen &&
                        currentCoroutineContext().isActive &&
                        elapsedMs < maxWaitMs
                    ) {
                        val head = runCatching { track.playbackHeadFrames }.getOrDefault(writtenFrames)
                        if (head >= writtenFrames) break
                        delay(DRAIN_POLL_INTERVAL_MS)
                        elapsedMs += DRAIN_POLL_INTERVAL_MS
                    }
                }
            }
        } finally {
            releaseRouteTrackLocked(route)
        }
    }

    private fun releaseRouteTrackLocked(route: RouteAudioStream) {
        val track = synchronized(route.trackLock) {
            val existing = route.track
            route.track = null
            existing
        } ?: return
        route.sampleRateHz = 0
        route.totalFramesWritten = 0L
        route.trackGeneration = 0
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.stop() }
        runCatching { track.release() }
    }

    private fun routeFor(channel: TranslationChannel): RouteAudioStream = when (channel) {
        TranslationChannel.LISTEN_TO_AIRPODS -> airPodsStream
        TranslationChannel.SPEAK_TO_PHONE_SPEAKER -> speakerStream
    }

    private companion object {
        const val STREAM_WRITE_CHUNK_BYTES: Int = 4096
        const val DRAIN_POLL_INTERVAL_MS: Long = 15L
    }
}

/**
 * Android 15–17 audio router handling foreground-only phone `AudioRecord`, persistent streaming
 * `AudioTrack` instances per output route (`AIRPODS` A2DP vs `TYPE_BUILTIN_SPEAKER`) with
 * playback-head drain synchronization, and smooth media ducking/restoration.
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

    private val playbackController = RoutePlaybackController(
        scope = scope,
        ioDispatcher = ioDispatcher,
        trackFactory = { sampleRateHz, preferredDevice ->
            AndroidAudioTrackHandle(createRouteTrack(sampleRateHz, preferredDevice))
        }
    )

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
                val released = AtomicBoolean(false)
                val job = scope.launch(ioDispatcher) {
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
                    }
                }
                job.invokeOnCompletion {
                    if (released.compareAndSet(false, true)) {
                        runCatching { record.release() }
                    }
                }
                micRecordJob = job
                true
            } catch (_: Throwable) {
                runCatching { record.stop() }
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
        // Cancel job and stop() to unblock AudioRecord.read(); release() runs strictly inside
        // job.invokeOnCompletion after read() has exited to prevent native use-after-free.
        job?.cancel()
        if (recorder != null) {
            runCatching { recorder.stop() }
            if (job == null) {
                runCatching { recorder.release() }
            }
        }
    }

    override fun beginPlaybackSession() {
        playbackController.beginPlaybackSession()
    }

    override suspend fun playToAirPods(pcm16Bytes: ByteArray, sampleRateHz: Int) {
        playbackController.stream(
            channel = TranslationChannel.LISTEN_TO_AIRPODS,
            pcm16Bytes = pcm16Bytes,
            sampleRateHz = sampleRateHz,
            preferredDeviceProvider = {
                audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
            }
        )
    }

    override suspend fun playToPhoneSpeaker(pcm16Bytes: ByteArray, sampleRateHz: Int) {
        playbackController.stream(
            channel = TranslationChannel.SPEAK_TO_PHONE_SPEAKER,
            pcm16Bytes = pcm16Bytes,
            sampleRateHz = sampleRateHz,
            preferredDeviceProvider = {
                audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
            }
        )
    }

    override suspend fun drainPlayback(channel: TranslationChannel) {
        playbackController.drain(channel)
    }

    private fun createRouteTrack(
        sampleRateHz: Int,
        preferredDevice: AudioDeviceInfo?
    ): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        // Larger ring buffer keeps multi-chunk streaming smooth without underrun gaps.
        val bufferBytes = maxOf(minBuf * 2, (sampleRateHz * 2) / 4)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also { track ->
                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    runCatching { track.release() }
                    throw IllegalStateException("AudioTrack failed to initialize")
                }
                if (preferredDevice != null) {
                    runCatching { track.preferredDevice = preferredDevice }
                }
            }
    }

    override fun stopAudioPlayback() {
        playbackController.stopAudioPlayback()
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
 * - Non-blocking start: `stateMutex` is never held across ML Kit downloads or TTS init.
 * - Acoustic echo guard: Listen capture stays muted across consecutive queued speaker chunks,
 *   through hardware playback-head drain, and across a [speakerEchoTailHoldMs] acoustic tail.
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
    private val scope: CoroutineScope,
    private val preferencesStore: TranslationPreferencesStore = InMemoryTranslationPreferencesStore(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val speakerEchoTailHoldMs: Long = DEFAULT_SPEAKER_ECHO_TAIL_HOLD_MS
) {
    private val stateMutex = Mutex()
    private val echoGuardLock = Any()
    private val resampler = Stream64kTo16kResampler()
    private val pendingSpeakerChunks = AtomicInteger(0)
    private val pendingListenChunks = AtomicInteger(0)
    private val sessionToken = AtomicInteger(0)

    @Volatile
    private var activeEngine: TranslationEngine? = null
    private var engineCollectorJobs: List<Job> = emptyList()
    private var activeDecoder: EldFrameDecoder? = null
    private var savedListeningMode: ListeningMode? = null
    private var usePhoneMicForListen: Boolean = false
    private var isStarting: Boolean = false
    @Volatile
    private var backgroundedDuringStart: Boolean = false
    private var speakerTailUnmuteJob: Job? = null
    private var lastMicStreamConflictMessage: String? = null

    @Volatile
    private var listenMutedForSpeakerPlayback: Boolean = false

    @Volatile
    private var isSpeakHoldActive: Boolean = false

    @Volatile
    var isUiForeground: Boolean = false
        private set

    private val playbackQueue = Channel<Pair<Int, TranslatedAudioChunk>>(Channel.UNLIMITED)
    private val micFrameQueue = Channel<Pair<Int, List<MicAccessUnit>>>(Channel.UNLIMITED)
    private val phoneMicQueue = Channel<Pair<Int, ByteArray>>(Channel.UNLIMITED)

    private val _uiState = MutableStateFlow(
        LiveTranslationUiState(
            isAirPodsReady = transport.snapshot.value.connectionPhase == ConnectionPhase.READY,
            stemTrigger = preferencesStore.stemTrigger
        )
    )
    val uiState: StateFlow<LiveTranslationUiState> = _uiState.asStateFlow()

    init {
        observeTransport()
        observePlaybackQueue()
        observeMicFrameQueue()
        observePhoneMicQueue()
        if (preferencesStore.stemTrigger != TranslationStemTrigger.OFF &&
            transport.snapshot.value.connectionPhase == ConnectionPhase.READY
        ) {
            scope.launch {
                syncStemTriggerConfig(preferencesStore.stemTrigger)
            }
        }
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
        runCatching { preferencesStore.stemTrigger = trigger }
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
        val shouldStop = stateMutex.withLock { _uiState.value.isActive || isStarting }
        return if (shouldStop) {
            stopTranslation()
            false
        } else {
            startTranslation(isForeground = isForeground)
        }
    }

    suspend fun startTranslation(
        isForeground: Boolean = foregroundStateProvider.isForeground()
    ): Boolean {
        // Phase 1: validate & prepare under stateMutex, then release BEFORE blocking model download / init.
        val startPlan = stateMutex.withLock {
            if (_uiState.value.isActive || isStarting) {
                return@withLock null to _uiState.value.isActive
            }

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
                        return@withLock null to false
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
                return@withLock null to false
            }
            if (!isForeground) {
                val activeOwner = transport.currentMicStreamOwner()
                if (activeOwner != null && activeOwner != LIVE_TRANSLATION_MIC_OWNER) {
                    _uiState.update {
                        it.copy(statusMessage = formatMicBusyMessage(activeOwner))
                    }
                    return@withLock null to false
                }
            }

            isStarting = true
            backgroundedDuringStart = false
            val token = sessionToken.incrementAndGet()
            activeEngine = selectedEngine
            _uiState.update { it.copy(statusMessage = null) }
            startEngineCollectors(selectedEngine, token)

            StartPlan(
                token = token,
                config = config,
                engine = selectedEngine,
                backend = resolvedBackend,
                fallbackNotice = fallbackNotice
            ) to false
        }

        val plan = startPlan.first ?: return startPlan.second

        // Phase 2: await engine startup / ML Kit download WITHOUT holding stateMutex.
        val started = try {
            plan.engine.startSession(plan.config)
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                stateMutex.withLock {
                    if (sessionToken.get() == plan.token) {
                        isStarting = false
                        cancelEngineCollectors()
                        activeEngine = null
                        _uiState.update {
                            it.copy(
                                isActive = false,
                                isDownloadingModel = false
                            )
                        }
                    }
                }
                runCatching { plan.engine.stopSession() }
            }
            throw ce
        } catch (t: Throwable) {
            stateMutex.withLock {
                if (sessionToken.get() == plan.token) {
                    isStarting = false
                    cancelEngineCollectors()
                    activeEngine = null
                    _uiState.update {
                        it.copy(
                            isActive = false,
                            isDownloadingModel = false,
                            statusMessage = "Translation backend error: ${t.message ?: "start failed"}"
                        )
                    }
                }
            }
            runCatching { plan.engine.stopSession() }
            return false
        }

        if (!started) {
            stateMutex.withLock {
                if (sessionToken.get() == plan.token) {
                    isStarting = false
                    cancelEngineCollectors()
                    activeEngine = null
                    _uiState.update {
                        it.copy(
                            isActive = false,
                            isDownloadingModel = false,
                            statusMessage = it.statusMessage ?: "Translation backend failed to initialize"
                        )
                    }
                }
            }
            runCatching { plan.engine.stopSession() }
            return false
        }

        // Phase 3: attach audio inputs under stateMutex; rollback cleanly if cancelled or zero inputs!
        var rollbackNeeded = false
        val result = stateMutex.withLock {
            if (sessionToken.get() != plan.token) {
                isStarting = false
                rollbackNeeded = true
                return@withLock false
            }
            isStarting = false

            val effectiveForeground = isForeground && !backgroundedDuringStart
            val isReady = transport.snapshot.value.connectionPhase == ConnectionPhase.READY

            var phoneMicStarted = false
            var airPodsMicStarted = false
            if (effectiveForeground) {
                phoneMicStarted = runCatching {
                    audioRouter.startPhoneMicCapture { pcm16k ->
                        handlePhoneListenPcm(plan.token, pcm16k)
                    }
                }.getOrDefault(false)
                usePhoneMicForListen = phoneMicStarted
                if (!phoneMicStarted && isReady) {
                    airPodsMicStarted = startAirPodsMicStreamLocked()
                }
            } else {
                // Android 15-17 Background Rule: strictly L2CAP 0x58 stream, NEVER start phone AudioRecord.
                usePhoneMicForListen = false
                if (isReady) {
                    airPodsMicStarted = startAirPodsMicStreamLocked()
                }
            }

            if (!phoneMicStarted && !airPodsMicStarted) {
                rollbackNeeded = true
                cancelEngineCollectors()
                activeEngine = null
                usePhoneMicForListen = false
                val conflictMsg = lastMicStreamConflictMessage
                lastMicStreamConflictMessage = null
                _uiState.update {
                    it.copy(
                        isActive = false,
                        isPhoneMicActive = false,
                        isAirPodsMicStreaming = false,
                        isDownloadingModel = false,
                        statusMessage = conflictMsg ?: if (effectiveForeground) {
                            "No microphone input available — grant Mic permission or connect AirPods Pro 3"
                        } else {
                            "Failed to start AirPods 64 kHz L2CAP microphone stream"
                        }
                    )
                }
                return@withLock false
            }

            if (isReady) {
                val prevMode = transport.snapshot.value.listeningMode
                if (prevMode != ListeningMode.TRANSPARENCY) {
                    savedListeningMode = prevMode
                    runCatching { transport.setListeningMode(ListeningMode.TRANSPARENCY) }
                }
            }
            synchronized(echoGuardLock) {
                speakerTailUnmuteJob?.cancel()
                speakerTailUnmuteJob = null
                listenMutedForSpeakerPlayback = false
                pendingSpeakerChunks.set(0)
            }
            pendingListenChunks.set(0)
            runCatching { audioRouter.duckMediaVolume() }
            runCatching { audioRouter.beginPlaybackSession() }

            _uiState.update {
                it.copy(
                    isActive = true,
                    isPhoneMicActive = phoneMicStarted,
                    isAirPodsMicStreaming = airPodsMicStarted,
                    isSpeakingToPhoneSpeaker = false,
                    isSpeakerPlaybackActive = false,
                    isDownloadingModel = false,
                    activeBackend = plan.backend,
                    statusMessage = plan.fallbackNotice ?: it.statusMessage
                )
            }
            true
        }

        if (rollbackNeeded) {
            runCatching { plan.engine.stopSession() }
        }
        return result
    }

    suspend fun stopTranslation() {
        val engineToStop = stateMutex.withLock {
            stopTranslationLocked(restoreMode = true)
        }
        if (engineToStop != null) {
            runCatching { engineToStop.stopSession() }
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
        val streaming = try {
            if (_uiState.value.isAirPodsMicStreaming) {
                true
            } else {
                startAirPodsMicStreamLocked()
            }
        } catch (ce: CancellationException) {
            isSpeakHoldActive = false
            throw ce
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
        if (!foreground) {
            backgroundedDuringStart = true
        }
        scope.launch {
            var engineToStop: TranslationEngine? = null
            stateMutex.withLock {
                val currentlyForeground = isUiForeground
                if (isStarting && !currentlyForeground) {
                    backgroundedDuringStart = true
                }
                if (!_uiState.value.isActive) return@withLock
                if (!currentlyForeground && _uiState.value.isPhoneMicActive) {
                    // Android 15-17 background transition: immediately drop phone mic capture.
                    runCatching { audioRouter.stopPhoneMicCapture() }
                    usePhoneMicForListen = false
                    val l2capStarted = if (transport.snapshot.value.connectionPhase == ConnectionPhase.READY) {
                        _uiState.value.isAirPodsMicStreaming || startAirPodsMicStreamLocked()
                    } else {
                        false
                    }
                    if (!l2capStarted) {
                        val conflictMsg = lastMicStreamConflictMessage
                        lastMicStreamConflictMessage = null
                        engineToStop = stopTranslationLocked(restoreMode = true)
                        _uiState.update {
                            it.copy(
                                statusMessage = conflictMsg
                                    ?: "Live Translation stopped — phone mic paused in background and AirPods unavailable"
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                isPhoneMicActive = false,
                                isAirPodsMicStreaming = true
                            )
                        }
                    }
                }
            }
            engineToStop?.let { engine ->
                runCatching { engine.stopSession() }
            }
        }
    }

    private fun handlePhoneListenPcm(token: Int, pcm16kBytes: ByteArray) {
        if (!_uiState.value.isActive || sessionToken.get() != token) return
        if (listenMutedForSpeakerPlayback || isSpeakHoldActive) {
            // Acoustic echo guard: drop listen frames while phone speaker plays or Operator speaks.
            return
        }
        phoneMicQueue.trySend(token to pcm16kBytes)
    }

    private fun observePhoneMicQueue() {
        scope.launch(ioDispatcher) {
            for ((token, pcm16kBytes) in phoneMicQueue) {
                if (!_uiState.value.isActive || sessionToken.get() != token) continue
                if (listenMutedForSpeakerPlayback || isSpeakHoldActive) continue
                val engine = activeEngine ?: continue
                try {
                    engine.feedListenPcm(pcm16kBytes)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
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
                    var engineToStop: TranslationEngine? = null
                    stateMutex.withLock {
                        _uiState.update { it.copy(isAirPodsReady = ready) }
                        if (!ready && _uiState.value.isActive && !_uiState.value.isPhoneMicActive) {
                            engineToStop = stopTranslationLocked(restoreMode = false)
                            _uiState.update {
                                it.copy(statusMessage = "AirPods disconnected — Live Translation stopped")
                            }
                        } else if (!ready && _uiState.value.isAirPodsMicStreaming) {
                            stopAirPodsMicStreamLocked()
                        }
                    }
                    engineToStop?.let { engine ->
                        runCatching { engine.stopSession() }
                    }
                    if (ready && _uiState.value.stemTrigger != TranslationStemTrigger.OFF) {
                        syncStemTriggerConfig(_uiState.value.stemTrigger)
                    }
                }
        }

        scope.launch {
            transport.events.collect { event ->
                when (event) {
                    is AacpEvent.MicrophoneFrames -> {
                        if (_uiState.value.isActive && _uiState.value.isAirPodsMicStreaming) {
                            micFrameQueue.trySend(sessionToken.get() to event.frames)
                        }
                    }
                    is AacpEvent.StemPress -> handleStemPress(event.event.type)
                    else -> Unit
                }
            }
        }
    }

    private fun observeMicFrameQueue() {
        scope.launch(ioDispatcher) {
            for ((token, frames) in micFrameQueue) {
                if (token != sessionToken.get() || !_uiState.value.isActive) continue
                handleAirPodsMicFrames(token, frames)
            }
        }
    }

    private suspend fun handleAirPodsMicFrames(token: Int, frames: List<MicAccessUnit>) {
        val pcm16kChunks = ArrayList<ByteArray>(frames.size)
        val speaking = isSpeakHoldActive
        var engine: TranslationEngine? = null

        stateMutex.withLock {
            if (token != sessionToken.get() || !_uiState.value.isActive || !_uiState.value.isAirPodsMicStreaming) {
                return
            }
            if (!speaking && listenMutedForSpeakerPlayback) {
                return
            }
            val decoder = activeDecoder ?: return
            engine = activeEngine
            try {
                for (unit in frames) {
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

        val resolvedEngine = engine ?: return
        for (chunk in pcm16kChunks) {
            if (sessionToken.get() != token || !_uiState.value.isActive) break
            try {
                if (speaking) {
                    resolvedEngine.feedSpeakPcm(chunk)
                } else if (!listenMutedForSpeakerPlayback) {
                    resolvedEngine.feedListenPcm(chunk)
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
                if (sessionToken.get() == token) {
                    upsertTurn(turn)
                }
            }
        }
        val audioJob = scope.launch {
            engine.translatedAudio.collect { chunk ->
                if (sessionToken.get() == token && chunk.pcm16Bytes.isNotEmpty()) {
                    if (chunk.channel == TranslationChannel.SPEAK_TO_PHONE_SPEAKER) {
                        val accepted = synchronized(echoGuardLock) {
                            if (sessionToken.get() != token) {
                                false
                            } else {
                                speakerTailUnmuteJob?.cancel()
                                speakerTailUnmuteJob = null
                                pendingSpeakerChunks.incrementAndGet()
                                listenMutedForSpeakerPlayback = true
                                true
                            }
                        }
                        if (!accepted) return@collect
                        if (sessionToken.get() == token) {
                            _uiState.update { it.copy(isSpeakerPlaybackActive = true) }
                        }
                    } else {
                        pendingListenChunks.incrementAndGet()
                    }
                    val enqueued = playbackQueue.trySend(token to chunk).isSuccess
                    if (!enqueued) {
                        if (chunk.channel == TranslationChannel.SPEAK_TO_PHONE_SPEAKER) {
                            synchronized(echoGuardLock) {
                                if (pendingSpeakerChunks.decrementAndGet() <= 0) {
                                    pendingSpeakerChunks.set(0)
                                    if (sessionToken.get() == token) {
                                        scheduleSpeakerTailUnmuteLocked(token)
                                    }
                                }
                            }
                        } else {
                            if (pendingListenChunks.decrementAndGet() <= 0) {
                                pendingListenChunks.set(0)
                            }
                        }
                    }
                }
            }
        }
        val statusJob = scope.launch {
            engine.statuses.collect { status ->
                if (sessionToken.get() == token) {
                    _uiState.update {
                        it.copy(
                            isDownloadingModel = status.isDownloadingModel,
                            statusMessage = status.message
                        )
                    }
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
        scope.launch(ioDispatcher) {
            for ((token, chunk) in playbackQueue) {
                if (sessionToken.get() != token || !_uiState.value.isActive) {
                    if (chunk.channel == TranslationChannel.SPEAK_TO_PHONE_SPEAKER) {
                        if (pendingSpeakerChunks.decrementAndGet() <= 0) {
                            pendingSpeakerChunks.set(0)
                        }
                    } else {
                        if (pendingListenChunks.decrementAndGet() <= 0) {
                            pendingListenChunks.set(0)
                        }
                    }
                    continue
                }
                when (chunk.channel) {
                    TranslationChannel.LISTEN_TO_AIRPODS -> {
                        try {
                            audioRouter.playToAirPods(chunk.pcm16Bytes, chunk.sampleRateHz)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            surfaceError("AirPods audio playback error", t)
                        } finally {
                            if (pendingListenChunks.decrementAndGet() <= 0) {
                                pendingListenChunks.set(0)
                                runCatching { audioRouter.drainPlayback(TranslationChannel.LISTEN_TO_AIRPODS) }
                            }
                        }
                    }

                    TranslationChannel.SPEAK_TO_PHONE_SPEAKER -> {
                        val validSession = synchronized(echoGuardLock) {
                            if (sessionToken.get() != token) {
                                if (pendingSpeakerChunks.decrementAndGet() <= 0) {
                                    pendingSpeakerChunks.set(0)
                                }
                                false
                            } else {
                                speakerTailUnmuteJob?.cancel()
                                speakerTailUnmuteJob = null
                                listenMutedForSpeakerPlayback = true
                                true
                            }
                        }
                        if (!validSession) continue
                        _uiState.update { it.copy(isSpeakerPlaybackActive = true) }
                        try {
                            audioRouter.playToPhoneSpeaker(chunk.pcm16Bytes, chunk.sampleRateHz)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            surfaceError("Phone speaker playback error", t)
                        } finally {
                            val remaining = pendingSpeakerChunks.decrementAndGet().coerceAtLeast(0)
                            if (remaining == 0) {
                                runCatching {
                                    audioRouter.drainPlayback(TranslationChannel.SPEAK_TO_PHONE_SPEAKER)
                                }
                                synchronized(echoGuardLock) {
                                    if (pendingSpeakerChunks.get() == 0 && sessionToken.get() == token) {
                                        scheduleSpeakerTailUnmuteLocked(token)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun scheduleSpeakerTailUnmuteLocked(token: Int) {
        speakerTailUnmuteJob?.cancel()
        speakerTailUnmuteJob = scope.launch {
            if (speakerEchoTailHoldMs > 0L) {
                delay(speakerEchoTailHoldMs)
            }
            if (!isActive) return@launch
            val unmuted = synchronized(echoGuardLock) {
                if (sessionToken.get() == token && pendingSpeakerChunks.get() == 0) {
                    listenMutedForSpeakerPlayback = false
                    true
                } else {
                    false
                }
            }
            if (unmuted) {
                _uiState.update { it.copy(isSpeakerPlaybackActive = false) }
            }
        }
    }

    private suspend fun startAirPodsMicStreamLocked(): Boolean {
        lastMicStreamConflictMessage = null
        if (transport.snapshot.value.connectionPhase != ConnectionPhase.READY) return false
        if (_uiState.value.isAirPodsMicStreaming && activeDecoder != null) return true

        val currentOwner = transport.currentMicStreamOwner()
        if (currentOwner != null && currentOwner != LIVE_TRANSLATION_MIC_OWNER) {
            val conflictMsg = formatMicBusyMessage(currentOwner)
            lastMicStreamConflictMessage = conflictMsg
            _uiState.update { it.copy(statusMessage = conflictMsg) }
            return false
        }

        val decoder = withContext(ioDispatcher) {
            try {
                eldDecoderFactory()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                surfaceError("AAC-ELD decoder initialization failed", t)
                null
            }
        } ?: return false

        val acquireResult = try {
            transport.acquireMicStream(LIVE_TRANSLATION_MIC_OWNER)
        } catch (ce: CancellationException) {
            withContext(NonCancellable + ioDispatcher) { runCatching { decoder.close() } }
            throw ce
        } catch (t: Throwable) {
            withContext(ioDispatcher) { runCatching { decoder.close() } }
            surfaceError("AirPods mic start failed", t)
            return false
        }

        when (acquireResult) {
            MicStreamAcquireResult.Acquired -> Unit
            is MicStreamAcquireResult.HeldByOther -> {
                withContext(ioDispatcher) { runCatching { decoder.close() } }
                val conflictMsg = formatMicBusyMessage(acquireResult.activeOwner)
                lastMicStreamConflictMessage = conflictMsg
                _uiState.update { it.copy(statusMessage = conflictMsg) }
                return false
            }
            MicStreamAcquireResult.TransportFailed -> {
                withContext(ioDispatcher) { runCatching { decoder.close() } }
                return false
            }
        }

        resampler.reset()
        activeDecoder = decoder
        _uiState.update { it.copy(isAirPodsMicStreaming = true) }
        return true
    }

    private suspend fun stopAirPodsMicStreamLocked() {
        val decoder = activeDecoder
        activeDecoder = null
        isSpeakHoldActive = false
        resampler.reset()
        withContext(NonCancellable + ioDispatcher) {
            runCatching { decoder?.close() }
        }
        val shouldSendStop = transport.snapshot.value.connectionPhase == ConnectionPhase.READY
        runCatching {
            transport.releaseMicStream(
                owner = LIVE_TRANSLATION_MIC_OWNER,
                sendStopPacket = shouldSendStop
            )
        }
        _uiState.update {
            it.copy(
                isAirPodsMicStreaming = false,
                isSpeakingToPhoneSpeaker = false
            )
        }
    }

    private suspend fun stopTranslationLocked(restoreMode: Boolean): TranslationEngine? {
        if (!_uiState.value.isActive && !isStarting && activeEngine == null) return null

        sessionToken.incrementAndGet()
        isStarting = false
        backgroundedDuringStart = false
        isSpeakHoldActive = false
        synchronized(echoGuardLock) {
            speakerTailUnmuteJob?.cancel()
            speakerTailUnmuteJob = null
            listenMutedForSpeakerPlayback = false
            pendingSpeakerChunks.set(0)
        }
        pendingListenChunks.set(0)
        usePhoneMicForListen = false

        while (playbackQueue.tryReceive().isSuccess) {
            // Drain queued chunks from ended session.
        }
        while (micFrameQueue.tryReceive().isSuccess) {
            // Drain queued mic frames from ended session.
        }
        while (phoneMicQueue.tryReceive().isSuccess) {
            // Drain queued phone mic frames from ended session.
        }

        runCatching { audioRouter.stopAudioPlayback() }
        runCatching { audioRouter.stopPhoneMicCapture() }
        if (_uiState.value.isAirPodsMicStreaming || activeDecoder != null) {
            stopAirPodsMicStreamLocked()
        }

        cancelEngineCollectors()
        val engine = activeEngine
        activeEngine = null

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
        return engine
    }

    private suspend fun syncStemTriggerConfig(trigger: TranslationStemTrigger) {
        runCatching {
            transport.updateRawGestureSubscription(
                owner = LIVE_TRANSLATION_GESTURE_OWNER,
                single = false,
                double = false,
                triple = trigger == TranslationStemTrigger.TRIPLE_PRESS,
                long = trigger == TranslationStemTrigger.LONG_PRESS
            )
        }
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

    private fun formatMicBusyMessage(activeOwner: String): String {
        val ownerLabel = when (activeOwner) {
            "wav_recorder" -> "Hi-Res Recorder"
            else -> activeOwner
        }
        return "Stop $ownerLabel before starting Live Translation"
    }

    private data class StartPlan(
        val token: Int,
        val config: TranslationConfig,
        val engine: TranslationEngine,
        val backend: TranslationBackend,
        val fallbackNotice: String?
    )

    companion object {
        const val GEMINI_API_KEY_SECRET_NAME: String = "gemini_api_key"
        const val LIVE_TRANSLATION_GESTURE_OWNER: String = "live_translation"
        const val LIVE_TRANSLATION_MIC_OWNER: String = "live_translation"
        const val DEFAULT_SPEAKER_ECHO_TAIL_HOLD_MS: Long = 150L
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
                    scope = scope,
                    isAppForeground = isAppForeground
                ),
                eldDecoderFactory = { EldAudioDecoder() },
                scope = scope,
                preferencesStore = SharedPreferencesTranslationStore(context)
            )
            created = coordinator
            return coordinator
        }
    }
}
