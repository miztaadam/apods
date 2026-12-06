package com.fenix.apods.extras.handoff

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.MonotonicClock

data class PlaybackSample(
    val isAudioActive: Boolean,
    val isMusicVolumeZero: Boolean,
    val activeMediaPackages: Set<String> = emptySet(),
    val isIncomingCall: Boolean = false,
    val isActiveCall: Boolean = false
)

interface MediaPlaybackStateProvider {
    fun currentSample(): PlaybackSample
    fun registerListener(onChanged: () -> Unit)
    fun unregisterListener()
}

/**
 * Android implementation monitoring `AudioPlaybackCallback`, `AudioManager.OnModeChangedListener`,
 * `STREAM_MUSIC` mute/volume changes, and `ApodsEngine.mediaSessionInspector` active packages.
 */
class AndroidMediaPlaybackStateProvider(
    context: Context,
    private val engine: ApodsEngine
) : MediaPlaybackStateProvider {

    private val appContext = context.applicationContext
    private val audioManager: AudioManager? = appContext.getSystemService(AudioManager::class.java)
    private val mediaSessionManager: MediaSessionManager? =
        appContext.getSystemService(MediaSessionManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    @Volatile
    private var changeListener: (() -> Unit)? = null

    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private var modeChangedListener: AudioManager.OnModeChangedListener? = null
    private var activeSessionsListener: MediaSessionManager.OnActiveSessionsChangedListener? = null
    private var volumeReceiver: BroadcastReceiver? = null

    override fun currentSample(): PlaybackSample {
        val am = audioManager
        val mode = runCatching { am?.mode ?: AudioManager.MODE_NORMAL }.getOrDefault(AudioManager.MODE_NORMAL)
        val isIncomingCall = mode == AudioManager.MODE_RINGTONE
        val isActiveCall = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION

        val activePackages = runCatching {
            engine.mediaSessionInspector?.activePlayingPackages().orEmpty()
        }.getOrDefault(emptySet())

        val isMusicActive = runCatching { am?.isMusicActive == true }.getOrDefault(false)
        val isVolumeZero = runCatching {
            am != null && (
                am.getStreamVolume(AudioManager.STREAM_MUSIC) <= 0 ||
                    am.isStreamMute(AudioManager.STREAM_MUSIC)
                )
        }.getOrDefault(false)

        return PlaybackSample(
            isAudioActive = isMusicActive || activePackages.isNotEmpty(),
            isMusicVolumeZero = isVolumeZero,
            activeMediaPackages = activePackages,
            isIncomingCall = isIncomingCall,
            isActiveCall = isActiveCall
        )
    }

    override fun registerListener(onChanged: () -> Unit) {
        synchronized(lock) {
            changeListener = onChanged
            registerCallbacksLocked()
        }
    }

    override fun unregisterListener() {
        synchronized(lock) {
            changeListener = null
            unregisterCallbacksLocked()
        }
    }

    private fun registerCallbacksLocked() {
        val am = audioManager
        if (am != null && playbackCallback == null) {
            val cb = object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                    changeListener?.invoke()
                }
            }
            runCatching {
                am.registerAudioPlaybackCallback(cb, mainHandler)
                playbackCallback = cb
            }
        }

        if (am != null && modeChangedListener == null) {
            val modeListener = AudioManager.OnModeChangedListener {
                changeListener?.invoke()
            }
            runCatching {
                am.addOnModeChangedListener(ContextCompat.getMainExecutor(appContext), modeListener)
                modeChangedListener = modeListener
            }
        }

        if (volumeReceiver == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val stream = intent?.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1) ?: -1
                    if (stream == AudioManager.STREAM_MUSIC || stream == -1) {
                        changeListener?.invoke()
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(ACTION_VOLUME_CHANGED)
                addAction(AudioManager.ACTION_HEADSET_PLUG)
            }
            runCatching {
                ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
                volumeReceiver = receiver
            }
        }

        val msm = mediaSessionManager
        if (msm != null && activeSessionsListener == null) {
            val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener { _: MutableList<MediaController>? ->
                changeListener?.invoke()
            }
            runCatching {
                // Notification listener may not yet be enabled; ignore SecurityException gracefully.
                val component = findNotificationListenerComponent()
                if (component != null) {
                    msm.addOnActiveSessionsChangedListener(sessionListener, component, mainHandler)
                    activeSessionsListener = sessionListener
                }
            }
        }
    }

    private fun unregisterCallbacksLocked() {
        val am = audioManager
        playbackCallback?.let { cb ->
            runCatching { am?.unregisterAudioPlaybackCallback(cb) }
            playbackCallback = null
        }
        modeChangedListener?.let { listener ->
            runCatching { am?.removeOnModeChangedListener(listener) }
            modeChangedListener = null
        }
        volumeReceiver?.let { receiver ->
            runCatching { appContext.unregisterReceiver(receiver) }
            volumeReceiver = null
        }
        activeSessionsListener?.let { listener ->
            runCatching { mediaSessionManager?.removeOnActiveSessionsChangedListener(listener) }
            activeSessionsListener = null
        }
    }

    private fun findNotificationListenerComponent(): ComponentName? {
        return runCatching {
            val pm = appContext.packageManager
            val info = pm.getPackageInfo(
                appContext.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SERVICES.toLong())
            )
            val service = info.services?.firstOrNull {
                it.permission == Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE
            } ?: return null
            ComponentName(service.packageName, service.name)
        }.getOrNull()
    }

    private companion object {
        const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
    }
}

/**
 * Pure sustained-media & instant-call grab policy (Review Focus #5):
 * - Media grabs fire ONLY after continuous non-muted playback of at least one non-ignored package
 *   for >= [SUSTAINED_MEDIA_DEBOUNCE_MS] (1500ms).
 * - Incoming or active voice calls trigger immediately (0ms debounce).
 */
class MediaGrabDetector(
    private val clock: MonotonicClock,
    private val debounceMs: Long = SUSTAINED_MEDIA_DEBOUNCE_MS
) {
    private val lock = Any()
    private var mediaSustainedStartMs: Long? = null
    private var mediaGrabFired: Boolean = false
    private var incomingCallFired: Boolean = false
    private var activeCallFired: Boolean = false

    fun evaluate(
        sample: PlaybackSample,
        ignoredPackages: Set<String> = emptySet()
    ): GrabReason? = synchronized(lock) {
        if (sample.isIncomingCall) {
            mediaSustainedStartMs = null
            mediaGrabFired = false
            if (!incomingCallFired) {
                incomingCallFired = true
                activeCallFired = false
                return GrabReason.INCOMING_CALL
            }
            return null
        }
        incomingCallFired = false

        if (sample.isActiveCall) {
            mediaSustainedStartMs = null
            mediaGrabFired = false
            if (!activeCallFired) {
                activeCallFired = true
                return GrabReason.ACTIVE_CALL
            }
            return null
        }
        activeCallFired = false

        val eligibleMedia = isEligibleMedia(sample, ignoredPackages)
        if (!eligibleMedia) {
            mediaSustainedStartMs = null
            mediaGrabFired = false
            return null
        }

        if (mediaGrabFired) {
            return null
        }

        val now = clock.elapsedRealtimeMs()
        val start = mediaSustainedStartMs
        if (start == null) {
            mediaSustainedStartMs = now
            if (debounceMs <= 0L) {
                mediaGrabFired = true
                return GrabReason.MEDIA
            }
            return null
        }

        return if ((now - start) >= debounceMs) {
            mediaGrabFired = true
            GrabReason.MEDIA
        } else {
            null
        }
    }

    fun remainingDebounceMs(
        sample: PlaybackSample,
        ignoredPackages: Set<String> = emptySet()
    ): Long? = synchronized(lock) {
        if (sample.isIncomingCall || sample.isActiveCall) return@synchronized null
        if (!isEligibleMedia(sample, ignoredPackages) || mediaGrabFired) return@synchronized null
        val start = mediaSustainedStartMs ?: return@synchronized null
        val elapsed = (clock.elapsedRealtimeMs() - start).coerceAtLeast(0L)
        (debounceMs - elapsed).coerceAtLeast(0L)
    }

    fun suppressCurrentMediaSession() {
        synchronized(lock) {
            if (mediaSustainedStartMs != null) {
                mediaGrabFired = true
            }
        }
    }

    fun reset() {
        synchronized(lock) {
            mediaSustainedStartMs = null
            mediaGrabFired = false
            incomingCallFired = false
            activeCallFired = false
        }
    }

    private fun isEligibleMedia(sample: PlaybackSample, ignoredPackages: Set<String>): Boolean {
        if (!sample.isAudioActive || sample.isMusicVolumeZero) return false
        return sample.activeMediaPackages.isEmpty() ||
            sample.activeMediaPackages.any { pkg -> pkg !in ignoredPackages }
    }

    companion object {
        const val SUSTAINED_MEDIA_DEBOUNCE_MS: Long = 1_500L
    }
}
