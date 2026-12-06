package com.fenix.apods.extras.gestures

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** Persistence abstraction for gesture toggles, posture tuning, and crosshair coordinates. */
interface GesturesSettingsStore {
    var callGesturesEnabled: Boolean
    var notificationGesturesEnabled: Boolean
    var postureConfig: PostureConfig
    var calibratedBaselinePitch: Int
    var cameraStemTrigger: CameraStemTrigger
    fun loadCalibratedPoints(): Map<String, CalibratedPoint>
    fun saveCalibratedPoint(point: CalibratedPoint)
    fun removeCalibratedPoint(packageName: String)
}

/** Non-secret SharedPreferences implementation of [GesturesSettingsStore]. */
class AndroidGesturesSettingsStore(context: Context) : GesturesSettingsStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var callGesturesEnabled: Boolean
        get() = prefs.getBoolean(KEY_CALL_GESTURES_ENABLED, false)
        set(value) {
            prefs.edit { putBoolean(KEY_CALL_GESTURES_ENABLED, value) }
        }

    override var notificationGesturesEnabled: Boolean
        get() = prefs.getBoolean(KEY_NOTIFICATION_GESTURES_ENABLED, false)
        set(value) {
            prefs.edit { putBoolean(KEY_NOTIFICATION_GESTURES_ENABLED, value) }
        }

    override var postureConfig: PostureConfig
        get() {
            val defaults = PostureConfig()
            return PostureConfig(
                enabled = prefs.getBoolean(KEY_POSTURE_ENABLED, defaults.enabled),
                tiltThresholdUnits = prefs.getInt(KEY_POSTURE_TILT_THRESHOLD, defaults.tiltThresholdUnits),
                sustainedDurationMs = prefs.getLong(KEY_POSTURE_DURATION_MS, defaults.sustainedDurationMs),
                alertCooldownMs = prefs.getLong(KEY_POSTURE_COOLDOWN_MS, defaults.alertCooldownMs)
            )
        }
        set(value) {
            prefs.edit {
                putBoolean(KEY_POSTURE_ENABLED, value.enabled)
                putInt(KEY_POSTURE_TILT_THRESHOLD, value.tiltThresholdUnits)
                putLong(KEY_POSTURE_DURATION_MS, value.sustainedDurationMs)
                putLong(KEY_POSTURE_COOLDOWN_MS, value.alertCooldownMs)
            }
        }

    override var calibratedBaselinePitch: Int
        get() = prefs.getInt(KEY_POSTURE_BASELINE_PITCH, 0)
        set(value) {
            prefs.edit { putInt(KEY_POSTURE_BASELINE_PITCH, value) }
        }

    override var cameraStemTrigger: CameraStemTrigger
        get() {
            val stored = prefs.getString(KEY_CAMERA_STEM_TRIGGER, CameraStemTrigger.OFF.name)
            return CameraStemTrigger.entries.firstOrNull { it.name == stored } ?: CameraStemTrigger.OFF
        }
        set(value) {
            prefs.edit { putString(KEY_CAMERA_STEM_TRIGGER, value.name) }
        }

    override fun loadCalibratedPoints(): Map<String, CalibratedPoint> {
        val rawJson = prefs.getString(KEY_CALIBRATED_POINTS_JSON, null) ?: return emptyMap()
        return runCatching {
            val array = JSONArray(rawJson)
            val result = LinkedHashMap<String, CalibratedPoint>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val pkg = obj.optString("packageName").trim()
                val x = obj.optDouble("normalizedX", Double.NaN).toFloat()
                val y = obj.optDouble("normalizedY", Double.NaN).toFloat()
                if (pkg.isNotEmpty() && x in 0f..1f && y in 0f..1f) {
                    result[pkg] = CalibratedPoint(pkg, x, y)
                }
            }
            result
        }.getOrDefault(emptyMap())
    }

    override fun saveCalibratedPoint(point: CalibratedPoint) {
        val pkg = point.packageName.trim()
        if (pkg.isEmpty() || !point.normalizedX.isFinite() || !point.normalizedY.isFinite()) return
        val clamped = CalibratedPoint(
            packageName = pkg,
            normalizedX = point.normalizedX.coerceIn(0f, 1f),
            normalizedY = point.normalizedY.coerceIn(0f, 1f)
        )
        val current = LinkedHashMap(loadCalibratedPoints())
        current[pkg] = clamped
        persistPoints(current)
    }

    override fun removeCalibratedPoint(packageName: String) {
        val current = LinkedHashMap(loadCalibratedPoints())
        if (current.remove(packageName.trim()) != null) {
            persistPoints(current)
        }
    }

    private fun persistPoints(points: Map<String, CalibratedPoint>) {
        val array = JSONArray()
        for (point in points.values) {
            val obj = JSONObject()
                .put("packageName", point.packageName)
                .put("normalizedX", point.normalizedX.toDouble())
                .put("normalizedY", point.normalizedY.toDouble())
            array.put(obj)
        }
        prefs.edit { putString(KEY_CALIBRATED_POINTS_JSON, array.toString()) }
    }

    private companion object {
        const val PREFS_NAME = "apods_gestures_prefs"
        const val KEY_CALL_GESTURES_ENABLED = "call_gestures_enabled"
        const val KEY_NOTIFICATION_GESTURES_ENABLED = "notification_gestures_enabled"
        const val KEY_POSTURE_ENABLED = "posture_enabled"
        const val KEY_POSTURE_TILT_THRESHOLD = "posture_tilt_threshold"
        const val KEY_POSTURE_DURATION_MS = "posture_duration_ms"
        const val KEY_POSTURE_COOLDOWN_MS = "posture_cooldown_ms"
        const val KEY_POSTURE_BASELINE_PITCH = "posture_baseline_pitch"
        const val KEY_CAMERA_STEM_TRIGGER = "camera_stem_trigger"
        const val KEY_CALIBRATED_POINTS_JSON = "calibrated_points_json"
    }
}
