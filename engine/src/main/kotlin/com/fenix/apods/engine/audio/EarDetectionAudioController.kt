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
    private val resumeWindowMs: Long = DEFAULT_RESUME_WINDOW_MS
) {
    private val lock = Any()

    private var previousLeft: EarPlacement? = null
    private var previousRight: EarPlacement? = null

    private var pausedByApods: Boolean = false
    private var pausedAtElapsedMs: Long = 0L
    private var resumeTargetInEarCount: Int = 2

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
                pausedByApods = false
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
            previousLeft = null
            previousRight = null
            pausedByApods = false
            pausedAtElapsedMs = 0L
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
        val removed = newInEarCount < prevInEarCount
        val shouldPause = when (policy) {
            EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL -> removed
            EarDetectionPolicy.PAUSE_ON_BOTH_REMOVED -> removed && newInEarCount == 0
            EarDetectionPolicy.DISABLED -> false
        }

        if (shouldPause) {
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

        if (pausedByApods && newInEarCount >= resumeTargetInEarCount && newInEarCount > prevInEarCount) {
            val elapsedSincePause = (clock.elapsedRealtimeMs() - pausedAtElapsedMs).coerceAtLeast(0L)
            if (elapsedSincePause < MIN_RESUME_DEBOUNCE_MS) {
                // Ignore sub-350ms optical ear-sensor bounce as a bud leaves the ear canal so
                // pausedByApods is never cleared before the player finishes pausing.
                logEar("Bounce ignored (${elapsedSincePause}ms < ${MIN_RESUME_DEBOUNCE_MS}ms): $prevInEarCount->$newInEarCount")
                return
            }
            if (elapsedSincePause > resumeWindowMs) {
                pausedByApods = false
                return
            }
            if (bridge.isMusicActive()) {
                // Keep pausedByApods armed if the player is still settling asynchronously from
                // our recent sendPause(); clear it once past settle window (user resumed manually).
                if (elapsedSincePause >= PAUSE_SETTLE_WINDOW_MS) {
                    pausedByApods = false
                }
                logEar("Resume skipped (musicActive=true, elapsed=${elapsedSincePause}ms, armed=$pausedByApods)")
                return
            }
            pausedByApods = false
            logEar("Auto-resuming playback ($prevInEarCount->$newInEarCount, elapsed=${elapsedSincePause}ms)")
            bridge.sendPlay()
        }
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
        private const val PAUSE_SETTLE_WINDOW_MS: Long = 1_500L
        private const val DUCK_RATIO: Float = 0.25f
        private val SPEAKING_START_LEVELS = 1..2
        private val SPEAKING_STOP_LEVELS = 3..9
    }
}
