package com.fenix.apods.extras.gestures

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibratorManager
import android.telecom.TelecomManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

/** Testable phone/call control boundary separating [CallGestureCoordinator] from Android framework APIs. */
interface CallActionBridge {
    fun hasPhonePermissions(): Boolean
    fun startMonitoringCallState()
    fun stopMonitoringCallState()
    fun isRinging(): Boolean
    fun acceptRingingCall(): Boolean
    fun endCall(): Boolean
    fun playConfirmationCue(accepted: Boolean)
}

/**
 * Android [TelecomManager] implementation guarded dynamically at call time by
 * `READ_PHONE_STATE` and `ANSWER_PHONE_CALLS` runtime checks and `SecurityException` handlers.
 */
class AndroidCallActionBridge(context: Context) : CallActionBridge {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbackLock = Any()
    private var activeCallStateCallback: TelephonyCallback? = null

    @Volatile
    private var lastObservedCallState: Int = TelephonyManager.CALL_STATE_IDLE

    override fun hasPhonePermissions(): Boolean {
        val readPhoneState = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val answerCalls = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED
        return readPhoneState && answerCalls
    }

    override fun startMonitoringCallState() {
        val readGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!readGranted) return

        val telephony = appContext.getSystemService(TelephonyManager::class.java) ?: return
        synchronized(callbackLock) {
            if (activeCallStateCallback != null) return
            val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    lastObservedCallState = state
                }
            }
            try {
                telephony.registerTelephonyCallback(ContextCompat.getMainExecutor(appContext), callback)
                activeCallStateCallback = callback
            } catch (_: SecurityException) {
                activeCallStateCallback = null
            } catch (_: Throwable) {
                activeCallStateCallback = null
            }
        }
    }

    override fun stopMonitoringCallState() {
        val callback = synchronized(callbackLock) {
            val current = activeCallStateCallback
            activeCallStateCallback = null
            lastObservedCallState = TelephonyManager.CALL_STATE_IDLE
            current
        } ?: return

        val telephony = appContext.getSystemService(TelephonyManager::class.java) ?: return
        runCatching { telephony.unregisterTelephonyCallback(callback) }
    }

    override fun isRinging(): Boolean {
        val readPhoneStateGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!readPhoneStateGranted) {
            stopMonitoringCallState()
            return false
        }

        startMonitoringCallState()
        if (lastObservedCallState == TelephonyManager.CALL_STATE_RINGING) {
            return true
        }
        val audioManager = appContext.getSystemService(AudioManager::class.java)
        return runCatching { audioManager?.mode == AudioManager.MODE_RINGTONE }.getOrDefault(false)
    }

    override fun acceptRingingCall(): Boolean {
        val readGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val answerGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED
        if (!readGranted || !answerGranted) return false

        val telecom = appContext.getSystemService(TelecomManager::class.java) ?: return false
        return try {
            @Suppress("DEPRECATION")
            telecom.acceptRingingCall()
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    override fun endCall(): Boolean {
        val readGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val answerGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED
        if (!readGranted || !answerGranted) return false

        val telecom = appContext.getSystemService(TelecomManager::class.java) ?: return false
        return try {
            @Suppress("DEPRECATION")
            telecom.endCall()
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    override fun playConfirmationCue(accepted: Boolean) {
        runCatching {
            val vibratorManager = appContext.getSystemService(VibratorManager::class.java)
            val vibrator = vibratorManager?.defaultVibrator
            if (vibrator?.hasVibrator() == true) {
                val effectId = if (accepted) {
                    VibrationEffect.EFFECT_CLICK
                } else {
                    VibrationEffect.EFFECT_DOUBLE_CLICK
                }
                vibrator.vibrate(VibrationEffect.createPredefined(effectId))
            }
        }
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, CONFIRMATION_TONE_VOLUME)
            playToneWithDelayedRelease(
                accepted = accepted,
                startTone = { toneType, durationMs -> tone.startTone(toneType, durationMs) },
                releaseTone = { tone.release() },
                scheduleDelayed = { delayMs, releaseAction ->
                    if (!mainHandler.postDelayed(releaseAction, delayMs)) {
                        releaseAction()
                    }
                }
            )
        }
    }

    private companion object {
        const val CONFIRMATION_TONE_VOLUME = 35
    }
}

internal const val CONFIRMATION_TONE_MS: Int = 85
internal const val CONFIRMATION_TONE_RELEASE_DELAY_MS: Long = CONFIRMATION_TONE_MS + 100L

internal fun playToneWithDelayedRelease(
    accepted: Boolean,
    startTone: (toneType: Int, durationMs: Int) -> Boolean,
    releaseTone: () -> Unit,
    scheduleDelayed: (delayMs: Long, releaseAction: () -> Unit) -> Unit
) {
    val toneType = if (accepted) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK
    val started = try {
        startTone(toneType, CONFIRMATION_TONE_MS)
    } catch (t: Throwable) {
        runCatching { releaseTone() }
        throw t
    }
    if (!started) {
        runCatching { releaseTone() }
        return
    }
    try {
        scheduleDelayed(CONFIRMATION_TONE_RELEASE_DELAY_MS) {
            runCatching { releaseTone() }
        }
    } catch (_: Throwable) {
        runCatching { releaseTone() }
    }
}

/** Routes recognized head gestures to ringing-call accept/decline while isolating Telecom errors. */
class CallGestureCoordinator(
    private val bridge: CallActionBridge
) {
    @Volatile
    private var monitoringRequested: Boolean = false

    fun setMonitoringEnabled(enabled: Boolean) {
        if (enabled && bridge.hasPhonePermissions()) {
            if (!monitoringRequested) {
                runCatching { bridge.startMonitoringCallState() }
                    .onSuccess { monitoringRequested = true }
            }
        } else if (monitoringRequested) {
            monitoringRequested = false
            runCatching { bridge.stopMonitoringCallState() }
        }
    }

    fun onHeadGesture(gesture: HeadGesture, enabled: Boolean): Boolean {
        if (!enabled) return false
        if (!bridge.hasPhonePermissions()) return false
        if (!bridge.isRinging()) return false

        val handled = when (gesture) {
            HeadGesture.NOD_YES -> bridge.acceptRingingCall()
            HeadGesture.SHAKE_NO -> bridge.endCall()
        }
        if (handled) {
            runCatching { bridge.playConfirmationCue(accepted = gesture == HeadGesture.NOD_YES) }
        }
        return handled
    }
}
