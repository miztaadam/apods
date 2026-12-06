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

    val clampedScale = rampScale.coerceIn(0f, 1f)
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

/**
 * Synchronized `Dispatchers.IO` stereo `AudioTrack` sink using playback-head drain and generation
 * guards so `release()` never races blocking writes or stalls the main thread.
 */
class AndroidStereoAudioSink(
    context: Context,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : StereoAudioSink {

    private val appContext = context.applicationContext
    private val audioManager: AudioManager? =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val sinkMutex = Mutex()
    private val trackLock = Any()
    private val generation = AtomicInteger(0)

    @Volatile
    private var activeTrack: AudioTrack? = null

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
            if (interrupted || generation.get() != myGen) return@withLock false

            val track = runCatching { createStereoTrack(safeRate) }.getOrNull() ?: return@withLock false
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { track.release() }
                return@withLock false
            }

            if (interrupted || generation.get() != myGen) {
                runCatching { track.release() }
                return@withLock false
            }

            return@withLock try {
                track.play()
                synchronized(trackLock) {
                    activeTrack = track
                }
                activeSampleRateHz = safeRate
                totalStereoFramesWritten = 0L
                true
            } catch (_: Throwable) {
                runCatching { track.release() }
                false
            }
        }
    }

    override suspend fun writeStereoPcm(samples: ShortArray): Int = withContext(ioDispatcher) {
        if (samples.isEmpty()) return@withContext 0
        val myGen = generation.get()
        sinkMutex.withLock {
            if (interrupted || generation.get() != myGen) return@withLock 0
            val track = synchronized(trackLock) { activeTrack } ?: return@withLock 0

            var offset = 0
            while (!interrupted &&
                generation.get() == myGen &&
                currentCoroutineContext().isActive &&
                offset < samples.size
            ) {
                val chunk = minOf(WRITE_CHUNK_SHORTS, samples.size - offset)
                val written = track.write(samples, offset, chunk, AudioTrack.WRITE_BLOCKING)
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
        val myGen = generation.get()
        withContext(ioDispatcher + NonCancellable) {
            sinkMutex.withLock {
                val track = synchronized(trackLock) { activeTrack } ?: return@withLock
                val writtenFrames = totalStereoFramesWritten
                val rate = activeSampleRateHz.coerceAtLeast(8_000)

                try {
                    if (!interrupted && generation.get() == myGen && writtenFrames > 0L) {
                        runCatching { track.stop() }
                        val startHead = runCatching {
                            track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
                        }.getOrDefault(writtenFrames)
                        val remaining = (writtenFrames - startHead).coerceAtLeast(0L)
                        if (remaining > 0L) {
                            val maxWaitMs = ((remaining * 1_000L) / rate + 300L).coerceIn(100L, 2_000L)
                            var waitedMs = 0L
                            while (!interrupted && generation.get() == myGen && waitedMs < maxWaitMs) {
                                val head = runCatching {
                                    track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
                                }.getOrDefault(writtenFrames)
                                if (head >= writtenFrames) break
                                delay(DRAIN_POLL_MS)
                                waitedMs += DRAIN_POLL_MS
                            }
                        }
                    }
                } finally {
                    releaseTrackLocked()
                }
            }
        }
    }

    override fun interruptAndCloseAsync() {
        interrupted = true
        generation.incrementAndGet()
        synchronized(trackLock) {
            val track = activeTrack ?: return@synchronized
            runCatching { track.pause() }
            runCatching { track.flush() }
        }
        scope.launch(ioDispatcher + NonCancellable) {
            sinkMutex.withLock {
                releaseTrackLocked()
            }
        }
    }

    private fun releaseTrackLocked() {
        val track = synchronized(trackLock) {
            val existing = activeTrack
            activeTrack = null
            existing
        } ?: return
        totalStereoFramesWritten = 0L
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.stop() }
        runCatching { track.release() }
    }

    private fun createStereoTrack(sampleRateHz: Int): AudioTrack {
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

    private companion object {
        const val WRITE_CHUNK_SHORTS: Int = 2048
        const val DRAIN_POLL_MS: Long = 15L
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
        allowInEarOverride: Boolean = false
    ): PingResult {
        if (!allowInEarOverride) {
            val inEarBlocked = detectInEarTarget(target, leftPlacement, rightPlacement)
            if (inEarBlocked != null) {
                return PingResult.BlockedInEar(inEarBlocked)
            }
        }

        return playMutex.withLock {
            stopInternalLocked()
            val mySeq = sessionSeq.incrementAndGet()

            val opened = try {
                audioSink.open(sampleRateHz)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                audioSink.interruptAndCloseAsync()
                return@withLock PingResult.Failed(t.message ?: "Unable to initialize ping audio")
            }

            if (!opened) {
                audioSink.interruptAndCloseAsync()
                return@withLock PingResult.Failed("Audio output unavailable")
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

            isOverrideActive = allowInEarOverride
            _activeTarget.value = target
            _isPlaying.value = true

            val interrupted = AtomicBoolean(false)
            pulseJob = scope.launch {
                try {
                    for (pulse in 1 until maxPulses) {
                        delay(pulseGapMs)
                        if (!isActive || sessionSeq.get() != mySeq) break
                        val frame = synthesizeChimeFrame(
                            target = target,
                            sampleRateHz = sampleRateHz,
                            durationMs = durationMs,
                            rampScale = rampForPulse(pulse)
                        )
                        audioSink.writeStereoPcm(frame)
                    }
                } catch (ce: CancellationException) {
                    interrupted.set(true)
                    throw ce
                } catch (_: Throwable) {
                    interrupted.set(true)
                } finally {
                    withContext(NonCancellable) {
                        if (interrupted.get() || sessionSeq.get() != mySeq) {
                            audioSink.interruptAndCloseAsync()
                        } else {
                            runCatching { audioSink.drainAndClose() }
                        }
                        if (sessionSeq.get() == mySeq) {
                            isOverrideActive = false
                            _activeTarget.value = null
                            _isPlaying.value = false
                        }
                    }
                }
            }
            PingResult.Playing
        }
    }

    fun stop() {
        stopInternalLocked()
    }

    private fun stopInternalLocked() {
        sessionSeq.incrementAndGet()
        isOverrideActive = false
        val job = pulseJob
        pulseJob = null
        job?.cancel()
        audioSink.interruptAndCloseAsync()
        _activeTarget.value = null
        _isPlaying.value = false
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
