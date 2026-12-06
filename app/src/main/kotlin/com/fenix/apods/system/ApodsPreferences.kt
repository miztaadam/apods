package com.fenix.apods.system

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight non-secret UI/behavior preferences for `:app`.
 * Sensitive keys (`IRK`, `ENC_KEY`, Gemini API key, HMAC secret) live exclusively in `MagicKeyStore`.
 */
class ApodsPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _qsTileOpensSheet = MutableStateFlow(prefs.getBoolean(KEY_QS_TILE_OPENS_SHEET, false))
    val qsTileOpensSheet: StateFlow<Boolean> = _qsTileOpensSheet.asStateFlow()

    fun setQsTileOpensSheet(opensSheet: Boolean) {
        prefs.edit { putBoolean(KEY_QS_TILE_OPENS_SHEET, opensSheet) }
        _qsTileOpensSheet.value = opensSheet
    }

    fun isQsTileOpensSheet(): Boolean = prefs.getBoolean(KEY_QS_TILE_OPENS_SHEET, false)

    fun setShowStatusNotification(show: Boolean) {
        prefs.edit { putBoolean(KEY_SHOW_STATUS_NOTIFICATION, show) }
    }

    /** When false the status notification moves to a minimised channel (see [ApodsNotificationManager]). */
    fun isShowStatusNotification(): Boolean = prefs.getBoolean(KEY_SHOW_STATUS_NOTIFICATION, true)

    private companion object {
        const val PREFS_NAME = "apods_ui_prefs"
        const val KEY_QS_TILE_OPENS_SHEET = "qs_tile_opens_sheet"
        const val KEY_SHOW_STATUS_NOTIFICATION = "show_status_notification"
    }
}
