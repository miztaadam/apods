package com.fenix.apods.engine.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import android.util.Log
import com.fenix.apods.protocol.model.CustomEq
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * 3-band EQ applied on the phone, before audio reaches the AirPods.
 *
 * It replaces the on-chip `CUSTOM_EQ` (`0x63`) command, which made AirPods Pro 3 stop responding
 * and drop the Bluetooth link. Music players announce each playback session with
 * [AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION]; an [Equalizer] is attached to every
 * announced session and released when the player closes it. Players that never announce their
 * session are not equalized: the global output-mix session (0) is deprecated and would double the
 * gain on players that do announce.
 */
class PhoneEqualizer(private val context: Context) {

    data class State(
        val settings: CustomEq,
        /** Playback sessions currently equalized. */
        val attachedSessions: Int
    )

    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val lock = Any()
    private val effects = HashMap<Int, Equalizer>()
    private var started = false

    private val _state = MutableStateFlow(State(loadSettings(), attachedSessions = 0))
    val state: StateFlow<State> = _state.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val session = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR_BAD_VALUE)
            if (session <= 0) return
            when (intent.action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> attach(
                    session,
                    intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)
                )
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> release(session)
            }
        }
    }

    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
        }
        val filter = IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }
        // Music players in other apps send these broadcasts, so the receiver must be exported.
        context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
    }

    fun update(settings: CustomEq) {
        val next = settings.copy(
            low = settings.low.coerceIn(0, 100),
            mid = settings.mid.coerceIn(0, 100),
            high = settings.high.coerceIn(0, 100)
        )
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putInt(KEY_LOW, next.low)
            .putInt(KEY_MID, next.mid)
            .putInt(KEY_HIGH, next.high)
            .apply()
        val attached = synchronized(lock) { effects.values.toList() }
        _state.update { it.copy(settings = next) }
        attached.forEach { configure(it, next) }
    }

    private fun attach(session: Int, packageName: String?) {
        synchronized(lock) {
            if (effects.containsKey(session)) return
        }
        val equalizer = try {
            Equalizer(EFFECT_PRIORITY, session)
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot attach EQ to session $session ($packageName): ${t.message}")
            return
        }
        configure(equalizer, _state.value.settings)
        val count = synchronized(lock) {
            effects.put(session, equalizer)?.release()
            effects.size
        }
        _state.update { it.copy(attachedSessions = count) }
        Log.i(TAG, "EQ attached to session $session ($packageName)")
    }

    private fun release(session: Int) {
        val (removed, count) = synchronized(lock) { effects.remove(session) to effects.size }
        if (removed == null) return
        try {
            removed.release()
        } catch (_: Throwable) {
        }
        _state.update { it.copy(attachedSessions = count) }
        Log.i(TAG, "EQ released from session $session")
    }

    private fun configure(equalizer: Equalizer, settings: CustomEq) {
        try {
            val bandCount = equalizer.numberOfBands.toInt()
            val range = equalizer.bandLevelRange
            val centers = IntArray(bandCount) { equalizer.getCenterFreq(it.toShort()) }
            val levels = PhoneEqCurve.bandLevels(settings, centers, range[0], range[1])
            levels.forEachIndexed { band, level -> equalizer.setBandLevel(band.toShort(), level) }
            equalizer.enabled = settings.enabled
        } catch (t: Throwable) {
            // The player may have released its session, or a higher-priority effect owns it.
            Log.w(TAG, "Cannot configure EQ: ${t.message}")
        }
    }

    private fun loadSettings(): CustomEq = CustomEq(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        low = prefs.getInt(KEY_LOW, 50),
        mid = prefs.getInt(KEY_MID, 50),
        high = prefs.getInt(KEY_HIGH, 50)
    )

    private companion object {
        const val TAG = "ApodsPhoneEq"
        const val PREFS = "apods_phone_eq"
        const val KEY_ENABLED = "enabled"
        const val KEY_LOW = "low"
        const val KEY_MID = "mid"
        const val KEY_HIGH = "high"

        /** Above the default 0 that MusicFX and most players use, so this EQ keeps control. */
        const val EFFECT_PRIORITY = 100
    }
}

/**
 * Turns the three 0..100 sliders (50 = flat) into per-band levels for whatever bands the device's
 * [Equalizer] exposes. Low, mid and high sit at 100 Hz, 1 kHz and 8 kHz; bands between two anchors
 * are interpolated on a log-frequency scale and bands beyond them take the nearest anchor's gain.
 */
internal object PhoneEqCurve {
    /** Gain at either end of a slider: ±10 dB, in millibels. */
    const val MAX_GAIN_MB = 1_000

    private const val LOW_HZ = 100.0
    private const val MID_HZ = 1_000.0
    private const val HIGH_HZ = 8_000.0

    fun sliderToMillibels(value: Int): Int = (value.coerceIn(0, 100) - 50) * MAX_GAIN_MB / 50

    fun gainAt(frequencyHz: Double, eq: CustomEq): Int {
        val low = sliderToMillibels(eq.low)
        val mid = sliderToMillibels(eq.mid)
        val high = sliderToMillibels(eq.high)
        return when {
            frequencyHz <= LOW_HZ -> low
            frequencyHz >= HIGH_HZ -> high
            frequencyHz <= MID_HZ -> interpolate(low, mid, position(frequencyHz, LOW_HZ, MID_HZ))
            else -> interpolate(mid, high, position(frequencyHz, MID_HZ, HIGH_HZ))
        }
    }

    /** [centersMilliHz] are band centres as [Equalizer.getCenterFreq] reports them, in mHz. */
    fun bandLevels(eq: CustomEq, centersMilliHz: IntArray, minMb: Short, maxMb: Short): ShortArray =
        ShortArray(centersMilliHz.size) { band ->
            gainAt(centersMilliHz[band] / 1_000.0, eq)
                .coerceIn(minMb.toInt(), maxMb.toInt())
                .toShort()
        }

    private fun position(frequencyHz: Double, fromHz: Double, toHz: Double): Double =
        (log10(frequencyHz) - log10(fromHz)) / (log10(toHz) - log10(fromHz))

    private fun interpolate(from: Int, to: Int, t: Double): Int = (from + (to - from) * t).roundToInt()
}
