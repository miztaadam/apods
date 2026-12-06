package com.fenix.apods.engine.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import com.fenix.apods.engine.store.EarDetectionPolicy
import com.fenix.apods.engine.store.MonotonicClock
import com.fenix.apods.protocol.model.EarPlacement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

interface MediaPlaybackBridge {
    fun isMusicActive(): Boolean
    fun sendPause()
    fun sendPlay()
    fun getMusicVolume(): Int
    fun getMaxMusicVolume(): Int
    fun setMusicVolume(index: Int)
    fun isInVoiceCall(): Boolean
    fun routeCallToEarpiece()
    fun routeCallToBluetooth()
}

class AndroidMediaPlaybackBridge(context: Context) : MediaPlaybackBridge {

    private val audioManager: AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    override fun isMusicActive(): Boolean = audioManager?.isMusicActive == true

    override fun sendPause() {
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
    }

    override fun sendPlay() {
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
    }

    override fun getMusicVolume(): Int =
        audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0

    override fun getMaxMusicVolume(): Int =
        audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: DEFAULT_MAX_VOLUME

    override fun setMusicVolume(index: Int) {
        val manager = audioManager ?: return
        runCatching {
            val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            manager.setStreamVolume(AudioManager.STREAM_MUSIC, index.coerceIn(0, max), 0)
        }
    }

    override fun isInVoiceCall(): Boolean {
        val mode = audioManager?.mode ?: return false
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
    }

    override fun routeCallToEarpiece() {
        val manager = audioManager ?: return
        runCatching {
            val earpiece = manager.availableCommunicationDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            }
            if (earpiece != null) {
                manager.setCommunicationDevice(earpiece)
            }
        }
    }

    override fun routeCallToBluetooth() {
        val manager = audioManager ?: return
        runCatching {
            val btDevice = manager.availableCommunicationDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
            if (btDevice != null) {
                manager.setCommunicationDevice(btDevice)
            } else {
                manager.clearCommunicationDevice()
            }
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val manager = audioManager ?: return
        runCatching {
            val now = SystemClock.uptimeMillis()
            manager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            manager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        }
    }

    private companion object {
        const val DEFAULT_MAX_VOLUME = 15
    }
}

/**
 * Pure audio control logic for ear-detection media pause/resume, voice-call audio routing,
 * Conversational Awareness smooth volume ducking/restoration, and sleep-detection pause.
 */
class EarDetectionAudioController(
    private val bridge: MediaPlaybackBridge,
    private val clock: MonotonicClock,
    private val resumeWindowMs: Long = DEFAULT_RESUME_WINDOW_MS,
    private val scope: CoroutineScope? = null
) {
    private val lock = Any()

    private var previousLeft: EarPlacement? = null
    private var previousRight: EarPlacement? = null

    private var pausedByApods: Boolean = false
    private var pausedAtElapsedMs: Long = 0L
    private var resumeTargetInEarCount: Int = 2
    private var allBudsOutAtElapsedMs: Long? = null
    private var deferredResumeJob: Job? = null

    private var routedCallToEarpieceByApods: Boolean = false

    private var savedPreDuckVolume: Int? = null
    private var duckedTargetVolume: Int? = null

    fun onEarPlacementChanged(
        left: EarPlacement,
        right: EarPlacement,
        policy: EarDetectionPolicy
    ) {
        synchronized(lock) {
            val prevLeft = previousLeft
            val prevRight = previousRight
            previousLeft = left
            previousRight = right

            if (policy == EarDetectionPolicy.DISABLED) {
                deferredResumeJob?.cancel()
                deferredResumeJob = null
                pausedByApods = false
                allBudsOutAtElapsedMs = null
                routedCallToEarpieceByApods = false
                return
            }

            val prevInEarCount = countInEar(prevLeft, prevRight)
            val newInEarCount = countInEar(left, right)

            if (prevLeft != null && prevRight != null) {
                handleCallRoutingLocked(prevInEarCount, newInEarCount)
                handleMediaPauseResumeLocked(prevInEarCount, newInEarCount, policy)
            }
        }
    }

    fun onConversationLevelChanged(level: Int) {
        synchronized(lock) {
            when (level) {
                in SPEAKING_START_LEVELS -> {
                    if (savedPreDuckVolume == null) {
                        val current = bridge.getMusicVolume()
                        val target = computeDuckedVolume(current)
                        savedPreDuckVolume = current
                        duckedTargetVolume = target
                        applySmoothVolumeRamp(from = current, to = target)
                    }
                }

                in SPEAKING_STOP_LEVELS -> {
                    val saved = savedPreDuckVolume ?: return
                    val expectedDucked = duckedTargetVolume
                    savedPreDuckVolume = null
                    duckedTargetVolume = null
                    if (expectedDucked == null || bridge.getMusicVolume() == expectedDucked) {
                        applySmoothVolumeRamp(from = bridge.getMusicVolume(), to = saved)
                    }
                }
            }
        }
    }

    fun onSleepDetected() {
        synchronized(lock) {
            if (bridge.isMusicActive()) {
                bridge.sendPause()
                pausedByApods = false
            }
        }
    }

    fun reset() {
        synchronized(lock) {
            deferredResumeJob?.cancel()
            deferredResumeJob = null
            previousLeft = null
            previousRight = null
            pausedByApods = false
            pausedAtElapsedMs = 0L
            allBudsOutAtElapsedMs = null
            routedCallToEarpieceByApods = false
            val saved = savedPreDuckVolume
            val expected = duckedTargetVolume
            savedPreDuckVolume = null
            duckedTargetVolume = null
            if (saved != null && (expected == null || bridge.getMusicVolume() == expected)) {
                bridge.setMusicVolume(saved)
            }
        }
    }

    private fun handleCallRoutingLocked(prevInEarCount: Int, newInEarCount: Int) {
        if (!bridge.isInVoiceCall()) {
            routedCallToEarpieceByApods = false
            return
        }
        if (prevInEarCount > 0 && newInEarCount == 0) {
            bridge.routeCallToEarpiece()
            routedCallToEarpieceByApods = true
        } else if (routedCallToEarpieceByApods && newInEarCount > 0) {
            bridge.routeCallToBluetooth()
            routedCallToEarpieceByApods = false
        }
    }

    private fun handleMediaPauseResumeLocked(
        prevInEarCount: Int,
        newInEarCount: Int,
        policy: EarDetectionPolicy
    ) {
        trackAllBudsOutWindowLocked(prevInEarCount, newInEarCount)

        val removed = newInEarCount < prevInEarCount
        val shouldPause = when (policy) {
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL -> removed
            EarDetectionPolicy.PAUSE_ON_BOTH_REMOVED -> removed && newInEarCount == 0
            EarDetectionPolicy.DISABLED -> false
        }

        if (shouldPause) {
            deferredResumeJob?.cancel()
            deferredResumeJob = null
            if (bridge.isMusicActive()) {
                bridge.sendPause()
                pausedByApods = true
                pausedAtElapsedMs = clock.elapsedRealtimeMs()
                resumeTargetInEarCount = when (policy) {
                    EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL -> prevInEarCount.coerceAtLeast(1)
                    EarDetectionPolicy.PAUSE_ON_BOTH_REMOVED -> 1
                    EarDetectionPolicy.DISABLED -> 2
                }
                logEar("Auto-paused ($prevInEarCount->$newInEarCount, target=$resumeTargetInEarCount)")
            } else if (pausedByApods && (clock.elapsedRealtimeMs() - pausedAtElapsedMs) > resumeWindowMs) {
                pausedByApods = false
            }
            return
        }

        if (newInEarCount < resumeTargetInEarCount) {
            deferredResumeJob?.cancel()
            deferredResumeJob = null
        }

        if (pausedByApods && newInEarCount >= resumeTargetInEarCount && newInEarCount > prevInEarCount) {
            val elapsedSincePause = (clock.elapsedRealtimeMs() - pausedAtElapsedMs).coerceAtLeast(0L)
            if (elapsedSincePause < MIN_RESUME_DEBOUNCE_MS) {
                // Quick reinsert OR optical removal bounce: schedule a settle check instead of
                // dropping auto-resume. A real bounce (2->1->2->1) cancels this job on exit,
                // while a genuine quick reinsert (2->1->2) resumes cleanly once pause settles.
                logEar("Quick reinsert/bounce (${elapsedSincePause}ms) -> scheduling settle resume")
                scheduleDeferredResumeLocked(DEFERRED_RESUME_DELAY_MS)
                return
            }
            if (elapsedSincePause > resumeWindowMs) {
                pausedByApods = false
                return
            }
            if (bridge.isMusicActive()) {
                // Player may still be settling asynchronously from our recent sendPause().
                if (elapsedSincePause < PAUSE_SETTLE_WINDOW_MS) {
                    logEar("Player still settling (${elapsedSincePause}ms) -> scheduling settle resume")
                    scheduleDeferredResumeLocked(DEFERRED_RESUME_DELAY_MS)
                } else {
                    pausedByApods = false
                    logEar("Resume skipped (user manually resumed, elapsed=${elapsedSincePause}ms)")
                }
                return
            }
            deferredResumeJob?.cancel()
            deferredResumeJob = null
            pausedByApods = false
            logEar("Auto-resuming playback ($prevInEarCount->$newInEarCount, elapsed=${elapsedSincePause}ms)")
            bridge.sendPlay()
        }
    }

    /**
     * Apple rule: once no bud is in an ear, playback auto-resumes only if one returns within
     * [BOTH_REMOVED_RESUME_WINDOW_MS]; after that the Apods pause is forgotten.
     */
    private fun trackAllBudsOutWindowLocked(prevInEarCount: Int, newInEarCount: Int) {
        val now = clock.elapsedRealtimeMs()
        if (prevInEarCount > 0 && newInEarCount == 0) {
            allBudsOutAtElapsedMs = now
        } else if (prevInEarCount == 0 && newInEarCount > 0) {
            val outSince = allBudsOutAtElapsedMs
            allBudsOutAtElapsedMs = null
            if (outSince != null && now - outSince > BOTH_REMOVED_RESUME_WINDOW_MS && pausedByApods) {
                pausedByApods = false
                deferredResumeJob?.cancel()
                deferredResumeJob = null
                logEar("Both buds out ${now - outSince}ms (> ${BOTH_REMOVED_RESUME_WINDOW_MS}ms) -> auto-resume cancelled")
            }
        }
    }

    private fun scheduleDeferredResumeLocked(delayMs: Long, allowRetry: Boolean = true) {
        val coroutineScope = scope ?: return
        deferredResumeJob?.cancel()
        lateinit var thisJob: Job
        thisJob = coroutineScope.launch(start = CoroutineStart.LAZY) {
            delay(delayMs)
            val shouldPlay = synchronized(lock) {
                if (deferredResumeJob !== thisJob) {
                    return@synchronized false
                }
                val currentInEar = countInEar(previousLeft, previousRight)
                if (!pausedByApods || currentInEar < resumeTargetInEarCount) {
                    deferredResumeJob = null
                    return@synchronized false
                }
                val elapsed = (clock.elapsedRealtimeMs() - pausedAtElapsedMs).coerceAtLeast(0L)
                if (elapsed > resumeWindowMs) {
                    pausedByApods = false
                    deferredResumeJob = null
                    return@synchronized false
                }
                if (bridge.isMusicActive()) {
                    if (allowRetry && elapsed < PAUSE_SETTLE_WINDOW_MS) {
                        scheduleDeferredResumeLocked(DEFERRED_RESUME_DELAY_MS, allowRetry = false)
                    } else {
                        if (elapsed >= PAUSE_SETTLE_WINDOW_MS) {
                            pausedByApods = false
                        }
                        deferredResumeJob = null
                    }
                    return@synchronized false
                }
                pausedByApods = false
                deferredResumeJob = null
                true
            }
            if (shouldPlay) {
                logEar("Deferred auto-resume firing after settle")
                bridge.sendPlay()
            }
        }
        deferredResumeJob = thisJob
        thisJob.start()
    }

    private fun logEar(message: String) {
        runCatching { Log.d(EAR_LOG_TAG, message) }
    }

    private fun computeDuckedVolume(current: Int): Int {
        if (current <= 0) return 0
        return (current * DUCK_RATIO).roundToInt().coerceIn(0, current)
    }

    private fun applySmoothVolumeRamp(from: Int, to: Int) {
        if (from == to) return
        val delta = kotlin.math.abs(to - from)
        if (delta >= 3) {
            bridge.setMusicVolume((from + to) / 2)
        }
        bridge.setMusicVolume(to)
    }

    private fun countInEar(left: EarPlacement?, right: EarPlacement?): Int {
        var count = 0
        if (left == EarPlacement.IN_EAR) count++
        if (right == EarPlacement.IN_EAR) count++
        return count
    }

    companion object {
        const val DEFAULT_RESUME_WINDOW_MS: Long = 5 * 60_000L
        private const val EAR_LOG_TAG: String = "ApodsEar"
        private const val MIN_RESUME_DEBOUNCE_MS: Long = 350L
        private const val BOTH_REMOVED_RESUME_WINDOW_MS: Long = 15_000L
        private const val DEFERRED_RESUME_DELAY_MS: Long = 450L
        private const val PAUSE_SETTLE_WINDOW_MS: Long = 1_500L
        private const val DUCK_RATIO: Float = 0.25f
        private val SPEAKING_START_LEVELS = 1..2
        private val SPEAKING_STOP_LEVELS = 3..9
    }
}
