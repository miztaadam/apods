package com.fenix.apods.extras.findmy

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.fenix.apods.protocol.model.EarPlacement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

enum class PingTarget {
    LEFT,
    RIGHT,
    BOTH
}

sealed interface PingResult {
    data object Playing : PingResult
    data class BlockedInEar(val inEarTarget: PingTarget) : PingResult
    data class Failed(val reason: String) : PingResult
}

/**
 * Pure stereo 16-bit interleaved PCM synthesizer producing a sweeping `2200 Hz -> 3400 Hz`
 * high-audibility Find My chime frame with smooth attack/release envelope.
 *
 * Channel isolation invariant:
 * - [PingTarget.LEFT] sets every odd/right sample strictly to `0`.
 * - [PingTarget.RIGHT] sets every even/left sample strictly to `0`.
 * - [PingTarget.BOTH] drives both channels equally.
 */
fun synthesizeChimeFrame(
    target: PingTarget,
    sampleRateHz: Int = BudPingPlayer.DEFAULT_SAMPLE_RATE_HZ,
    durationMs: Int = BudPingPlayer.DEFAULT_DURATION_MS,
    rampScale: Float = 1.0f
): ShortArray {
    val safeRate = sampleRateHz.coerceIn(8_000, 96_000)
    val safeDurationMs = durationMs.coerceIn(20, 2_000)
    val frameCount = ((safeRate.toLong() * safeDurationMs.toLong()) / 1_000L)
        .toInt()
        .coerceAtLeast(1)
    val out = ShortArray(frameCount * 2)

    val clampedScale = if (rampScale.isFinite()) rampScale.coerceIn(0f, 1f) else 0f
    if (clampedScale <= 0f) return out

    val durationSec = frameCount.toDouble() / safeRate.toDouble()
    val startFreqHz = 2_200.0
    val endFreqHz = 3_400.0
    val freqDeltaHz = endFreqHz - startFreqHz
    val attackFrames = ((safeRate * 12L) / 1_000L).toInt().coerceIn(1, frameCount / 3)
    val releaseFrames = ((safeRate * 32L) / 1_000L).toInt().coerceIn(1, frameCount / 2)
    val peakAmplitude = Short.MAX_VALUE.toDouble() * 0.72 * clampedScale.toDouble()

    for (frame in 0 until frameCount) {
        val t = frame.toDouble() / safeRate.toDouble()
        val phase = 2.0 * PI * (startFreqHz * t + 0.5 * freqDeltaHz * (t * t) / durationSec)
        val rawTone = (0.82 * sin(phase)) + (0.18 * sin(2.0 * phase))

        val attackGain = if (frame < attackFrames) {
            frame.toDouble() / attackFrames.toDouble()
        } else {
            1.0
        }
        val framesFromEnd = frameCount - 1 - frame
        val releaseGain = if (framesFromEnd < releaseFrames) {
            framesFromEnd.toDouble() / releaseFrames.toDouble()
        } else {
            1.0
        }
        val envelope = minOf(attackGain, releaseGain)
        val sample = (rawTone * peakAmplitude * envelope)
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()

        val baseIndex = frame * 2
        when (target) {
            PingTarget.LEFT -> {
                out[baseIndex] = sample
                out[baseIndex + 1] = 0
            }
            PingTarget.RIGHT -> {
                out[baseIndex] = 0
                out[baseIndex + 1] = sample
            }
            PingTarget.BOTH -> {
                out[baseIndex] = sample
                out[baseIndex + 1] = sample
            }
        }
    }
    return out
}

interface StereoAudioSink {
    suspend fun open(sampleRateHz: Int): Boolean
    suspend fun writeStereoPcm(samples: ShortArray): Int
    suspend fun drainAndClose()
    fun interruptAndCloseAsync()
}

internal interface StereoTrackHandle {
    val isInitialized: Boolean
    val playbackHeadFrames: Long
    fun play()
    fun writeBlocking(samples: ShortArray, offset: Int, size: Int): Int
    fun pause()
    fun flush()
    fun stop()
    fun release()
}

private class AndroidStereoTrackHandle(
    private val track: AudioTrack
) : StereoTrackHandle {
    override val isInitialized: Boolean
        get() = track.state == AudioTrack.STATE_INITIALIZED

    override val playbackHeadFrames: Long
        get() = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL

    override fun play() {
        track.play()
    }

    override fun writeBlocking(samples: ShortArray, offset: Int, size: Int): Int =
        track.write(samples, offset, size, AudioTrack.WRITE_BLOCKING)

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
 * Synchronized `Dispatchers.IO` stereo `AudioTrack` sink using playback-head drain and generation
 * guards so `release()` never races blocking writes, kills newer tracks, or stalls the main thread.
 */
class AndroidStereoAudioSink internal constructor(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val trackFactory: (sampleRateHz: Int) -> StereoTrackHandle?
) : StereoAudioSink {

    constructor(
        context: Context,
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : this(
        scope = scope,
        ioDispatcher = ioDispatcher,
        trackFactory = { sampleRateHz ->
            createPlatformStereoTrack(context.applicationContext, sampleRateHz)?.let(::AndroidStereoTrackHandle)
        }
    )

    private val sinkMutex = Mutex()
    private val trackLock = Any()
    private val generation = AtomicInteger(0)

    @Volatile
    private var activeTrack: StereoTrackHandle? = null

    @Volatile
    private var activeTrackGeneration: Int = 0

    @Volatile
    private var activeSampleRateHz: Int = BudPingPlayer.DEFAULT_SAMPLE_RATE_HZ

    @Volatile
    private var totalStereoFramesWritten: Long = 0L

    @Volatile
    private var interrupted: Boolean = false

    override suspend fun open(sampleRateHz: Int): Boolean = withContext(ioDispatcher) {
        val safeRate = sampleRateHz.coerceIn(8_000, 96_000)
        val myGen = generation.incrementAndGet()
        interrupted = false

        sinkMutex.withLock {
            releaseTrackLocked()
            if (!currentCoroutineContext().isActive || interrupted || generation.get() != myGen) {
                return@withLock false
            }

            val track = runCatching { trackFactory(safeRate) }.getOrNull() ?: return@withLock false
            if (!track.isInitialized) {
                runCatching { track.release() }
                return@withLock false
            }

            if (!currentCoroutineContext().isActive || interrupted || generation.get() != myGen) {
                runCatching { track.release() }
                return@withLock false
            }

            return@withLock try {
                track.play()
                val installed = synchronized(trackLock) {
                    if (interrupted || generation.get() != myGen) {
                        false
                    } else {
                        activeTrack = track
                        activeTrackGeneration = myGen
                        true
                    }
                }
                if (!installed) {
                    runCatching { track.pause() }
                    runCatching { track.flush() }
                    runCatching { track.stop() }
                    runCatching { track.release() }
                    false
                } else {
                    activeSampleRateHz = safeRate
                    totalStereoFramesWritten = 0L
                    true
                }
            } catch (ce: CancellationException) {
                runCatching { track.release() }
                throw ce
            } catch (_: Throwable) {
                runCatching { track.release() }
                false
            }
        }
    }

    override suspend fun writeStereoPcm(samples: ShortArray): Int = withContext(ioDispatcher) {
        if (samples.isEmpty()) return@withContext 0
        sinkMutex.withLock {
            val activeGen = activeTrackGeneration
            if (activeGen <= 0 || interrupted || generation.get() != activeGen) return@withLock 0
            val track = synchronized(trackLock) { activeTrack } ?: return@withLock 0

            var offset = 0
            while (!interrupted &&
                generation.get() == activeGen &&
                currentCoroutineContext().isActive &&
                offset < samples.size
            ) {
                val chunk = minOf(WRITE_CHUNK_SHORTS, samples.size - offset)
                val written = track.writeBlocking(samples, offset, chunk)
                if (written <= 0) {
                    if (offset == 0 && written < 0) {
                        throw IllegalStateException("AudioTrack write failed ($written)")
                    }
                    break
                }
                offset += written
                totalStereoFramesWritten += (written / 2L)
            }
            offset
        }
    }

    override suspend fun drainAndClose() {
        withContext(ioDispatcher + NonCancellable) {
            sinkMutex.withLock {
                val activeGen = activeTrackGeneration
                val track = synchronized(trackLock) { activeTrack } ?: return@withLock
                val writtenFrames = totalStereoFramesWritten
                val rate = activeSampleRateHz.coerceAtLeast(8_000)

                try {
                    if (!interrupted && activeGen > 0 && generation.get() == activeGen && writtenFrames > 0L) {
                        runCatching { track.stop() }
                        val startHead = runCatching {
                            track.playbackHeadFrames
                        }.getOrDefault(writtenFrames)
                        val remaining = (writtenFrames - startHead).coerceAtLeast(0L)
                        if (remaining > 0L) {
                            val maxWaitMs = ((remaining * 1_000L) / rate + 300L).coerceIn(100L, 2_000L)
                            var waitedMs = 0L
                            while (!interrupted && generation.get() == activeGen && waitedMs < maxWaitMs) {
                                val head = runCatching {
                                    track.playbackHeadFrames
                                }.getOrDefault(writtenFrames)
                                if (head >= writtenFrames) break
                                delay(DRAIN_POLL_MS)
                                waitedMs += DRAIN_POLL_MS
                            }
                        }
                    }
                } finally {
                    if (activeTrackGeneration == activeGen) {
                        releaseTrackLocked()
                    }
                }
            }
        }
    }

    override fun interruptAndCloseAsync() {
        interrupted = true
        val stopGen = generation.incrementAndGet()
        synchronized(trackLock) {
            val track = activeTrack ?: return@synchronized
            runCatching { track.pause() }
            runCatching { track.flush() }
        }
        scope.launch(ioDispatcher + NonCancellable) {
            sinkMutex.withLock {
                if (activeTrackGeneration in 1..stopGen) {
                    releaseTrackLocked()
                }
            }
        }
    }

    private fun releaseTrackLocked() {
        val track = synchronized(trackLock) {
            val existing = activeTrack
            activeTrack = null
            activeTrackGeneration = 0
            existing
        } ?: return
        totalStereoFramesWritten = 0L
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.stop() }
        runCatching { track.release() }
    }

    private companion object {
        const val WRITE_CHUNK_SHORTS: Int = 2048
        const val DRAIN_POLL_MS: Long = 15L

        fun createPlatformStereoTrack(appContext: Context, sampleRateHz: Int): AudioTrack? {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val bufferBytes = maxOf(minBuf * 2, sampleRateHz * 4)

            val preferredBtOutput = runCatching {
                audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
            }.getOrNull()

            return AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRateHz)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also { track ->
                    if (preferredBtOutput != null) {
                        runCatching { track.preferredDevice = preferredBtOutput }
                    }
                }
        }
    }
}

/**
 * Plays isolated Left, Right, or Both Find My chimes with progressive volume ramp-up while
 * strictly enforcing the eardrum safety guard whenever any targeted bud is [EarPlacement.IN_EAR].
 */
class BudPingPlayer(
    private val audioSink: StereoAudioSink,
    private val scope: CoroutineScope,
    private val sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    private val durationMs: Int = DEFAULT_DURATION_MS,
    private val pulseGapMs: Long = DEFAULT_PULSE_GAP_MS,
    private val maxPulses: Int = DEFAULT_MAX_PULSES
) {
    private val playMutex = Mutex()
    private val stateLock = Any()
    private val sessionSeq = AtomicInteger(0)

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _activeTarget = MutableStateFlow<PingTarget?>(null)
    val activeTarget: StateFlow<PingTarget?> = _activeTarget.asStateFlow()

    @Volatile
    var isOverrideActive: Boolean = false
        private set

    private var pulseJob: Job? = null

    suspend fun play(
        target: PingTarget,
        leftPlacement: EarPlacement,
        rightPlacement: EarPlacement,
        allowInEarOverride: Boolean = false,
        liveEarPlacements: (() -> Pair<EarPlacement, EarPlacement>)? = null
    ): PingResult {
        if (!allowInEarOverride) {
            val inEarBlocked = detectInEarTarget(target, leftPlacement, rightPlacement)
            if (inEarBlocked != null) {
                return PingResult.BlockedInEar(inEarBlocked)
            }
        }

        return playMutex.withLock {
            stopInternalLocked()
            val mySeq = synchronized(stateLock) {
                sessionSeq.incrementAndGet()
            }

            val opened = try {
                audioSink.open(sampleRateHz)
            } catch (ce: CancellationException) {
                audioSink.interruptAndCloseAsync()
                throw ce
            } catch (t: Throwable) {
                audioSink.interruptAndCloseAsync()
                return@withLock PingResult.Failed(t.message ?: "Unable to initialize ping audio")
            }

            if (!opened) {
                audioSink.interruptAndCloseAsync()
                return@withLock PingResult.Failed("Audio output unavailable")
            }

            if (sessionSeq.get() != mySeq || !currentCoroutineContext().isActive) {
                audioSink.interruptAndCloseAsync()
                return@withLock PingResult.Failed("Ping stopped")
            }

            if (!allowInEarOverride && liveEarPlacements != null) {
                val (liveLeft, liveRight) = liveEarPlacements()
                val midOpenInEar = detectInEarTarget(target, liveLeft, liveRight)
                if (midOpenInEar != null) {
                    audioSink.interruptAndCloseAsync()
                    return@withLock PingResult.BlockedInEar(midOpenInEar)
                }
            }

            val initialFrame = synthesizeChimeFrame(
                target = target,
                sampleRateHz = sampleRateHz,
                durationMs = durationMs,
                rampScale = rampForPulse(0)
            )

            try {
                val written = audioSink.writeStereoPcm(initialFrame)
                if (written <= 0) {
                    audioSink.interruptAndCloseAsync()
                    return@withLock PingResult.Failed("Failed to write ping audio frame")
                }
            } catch (ce: CancellationException) {
                audioSink.interruptAndCloseAsync()
                throw ce
            } catch (t: Throwable) {
                audioSink.interruptAndCloseAsync()
                return@withLock PingResult.Failed(t.message ?: "Audio write failed")
            }

            val stillActiveAfterWrite = currentCoroutineContext().isActive
            var blockedAfterWrite: PingTarget? = null
            val committed = synchronized(stateLock) {
                if (sessionSeq.get() != mySeq || !stillActiveAfterWrite) {
                    false
                } else {
                    if (!allowInEarOverride && liveEarPlacements != null) {
                        val (liveLeft, liveRight) = liveEarPlacements()
                        blockedAfterWrite = detectInEarTarget(target, liveLeft, liveRight)
                    }
                    if (blockedAfterWrite != null) {
                        false
                    } else {
                        isOverrideActive = allowInEarOverride
                        _activeTarget.value = target
                        _isPlaying.value = true
                        pulseJob = launchPulseLoop(
                            target = target,
                            mySeq = mySeq,
                            allowInEarOverride = allowInEarOverride,
                            liveEarPlacements = liveEarPlacements
                        )
                        true
                    }
                }
            }
            blockedAfterWrite?.let { blocked ->
                audioSink.interruptAndCloseAsync()
                return@withLock PingResult.BlockedInEar(blocked)
            }
            if (!committed) {
                audioSink.interruptAndCloseAsync()
                return@withLock PingResult.Failed("Ping stopped")
            }
            PingResult.Playing
        }
    }

    private fun launchPulseLoop(
        target: PingTarget,
        mySeq: Int,
        allowInEarOverride: Boolean,
        liveEarPlacements: (() -> Pair<EarPlacement, EarPlacement>)?
    ): Job {
        val interrupted = AtomicBoolean(false)
        return scope.launch {
            try {
                for (pulse in 1 until maxPulses) {
                    delay(pulseGapMs)
                    if (!isActive || sessionSeq.get() != mySeq) break
                    if (!allowInEarOverride && liveEarPlacements != null) {
                        val (liveLeft, liveRight) = liveEarPlacements()
                        if (detectInEarTarget(target, liveLeft, liveRight) != null) {
                            interrupted.set(true)
                            break
                        }
                    }
                    val frame = synthesizeChimeFrame(
                        target = target,
                        sampleRateHz = sampleRateHz,
                        durationMs = durationMs,
                        rampScale = rampForPulse(pulse)
                    )
                    val written = audioSink.writeStereoPcm(frame)
                    if (written <= 0) {
                        interrupted.set(true)
                        break
                    }
                }
            } catch (ce: CancellationException) {
                interrupted.set(true)
                throw ce
            } catch (_: Throwable) {
                interrupted.set(true)
            } finally {
                withContext(NonCancellable) {
                    // Only the currently active session owns audioSink; superseded sessions were
                    // already interrupted by stopInternalLocked() before a newer track opened.
                    if (sessionSeq.get() == mySeq) {
                        if (interrupted.get()) {
                            audioSink.interruptAndCloseAsync()
                        } else {
                            runCatching { audioSink.drainAndClose() }
                        }
                    }
                    synchronized(stateLock) {
                        if (sessionSeq.get() == mySeq) {
                            isOverrideActive = false
                            pulseJob = null
                            _activeTarget.value = null
                            _isPlaying.value = false
                        }
                    }
                }
            }
        }
    }

    fun stop() {
        stopInternalLocked()
    }

    private fun stopInternalLocked() {
        val jobToCancel = synchronized(stateLock) {
            sessionSeq.incrementAndGet()
            isOverrideActive = false
            val existing = pulseJob
            pulseJob = null
            _activeTarget.value = null
            _isPlaying.value = false
            existing
        }
        jobToCancel?.cancel()
        audioSink.interruptAndCloseAsync()
    }

    private fun detectInEarTarget(
        target: PingTarget,
        leftPlacement: EarPlacement,
        rightPlacement: EarPlacement
    ): PingTarget? = when (target) {
        PingTarget.LEFT -> if (leftPlacement == EarPlacement.IN_EAR) PingTarget.LEFT else null
        PingTarget.RIGHT -> if (rightPlacement == EarPlacement.IN_EAR) PingTarget.RIGHT else null
        PingTarget.BOTH -> {
            val leftIn = leftPlacement == EarPlacement.IN_EAR
            val rightIn = rightPlacement == EarPlacement.IN_EAR
            when {
                leftIn && rightIn -> PingTarget.BOTH
                leftIn -> PingTarget.LEFT
                rightIn -> PingTarget.RIGHT
                else -> null
            }
        }
    }

    private fun rampForPulse(pulseIndex: Int): Float = when (pulseIndex) {
        0 -> 0.35f
        1 -> 0.65f
        2 -> 0.85f
        else -> 1.0f
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ: Int = 44_100
        const val DEFAULT_DURATION_MS: Int = 250
        const val DEFAULT_PULSE_GAP_MS: Long = 350L
        const val DEFAULT_MAX_PULSES: Int = 24
    }
}
