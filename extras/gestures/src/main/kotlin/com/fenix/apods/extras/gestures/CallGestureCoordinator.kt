package com.fenix.apods.extras.gestures

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.VibratorManager
import android.telecom.TelecomManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

/** Testable phone/call control boundary separating [CallGestureCoordinator] from Android framework APIs. */
interface CallActionBridge {
    fun hasPhonePermissions(): Boolean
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
    private val callbackRegistered = AtomicBoolean(false)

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

    override fun isRinging(): Boolean {
        val readPhoneStateGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!readPhoneStateGranted) return false

        ensureCallStateCallbackRegistered()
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
            try {
                tone.startTone(
                    if (accepted) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK,
                    CONFIRMATION_TONE_MS
                )
            } finally {
                tone.release()
            }
        }
    }

    private fun ensureCallStateCallbackRegistered() {
        if (callbackRegistered.get()) return
        val readGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!readGranted) return

        val telephony = appContext.getSystemService(TelephonyManager::class.java) ?: return
        if (!callbackRegistered.compareAndSet(false, true)) return

        val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                lastObservedCallState = state
            }
        }
        try {
            telephony.registerTelephonyCallback(ContextCompat.getMainExecutor(appContext), callback)
        } catch (_: SecurityException) {
            callbackRegistered.set(false)
        } catch (_: Throwable) {
            callbackRegistered.set(false)
        }
    }

    private companion object {
        const val CONFIRMATION_TONE_VOLUME = 35
        const val CONFIRMATION_TONE_MS = 85
    }
}

/** Routes recognized head gestures to ringing-call accept/decline while isolating Telecom errors. */
class CallGestureCoordinator(
    private val bridge: CallActionBridge
) {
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
