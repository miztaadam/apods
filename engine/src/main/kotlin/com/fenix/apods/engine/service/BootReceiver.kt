package com.fenix.apods.engine.service

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.fenix.apods.engine.ApodsEngine

/**
 * Non-exported receiver waking CompanionDevice presence observation and [ApodsForegroundService]
 * on boot or app update when Bluetooth runtime permissions have already been granted.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val hasBtConnect = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
        val hasBtScan = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BLUETOOTH_SCAN
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasBtConnect && !hasBtScan) {
            return
        }

        val engine = ApodsEngine.getInstance(context)
        engine.ensureCdmPresenceObservation()
        if (engine.autoConnectEnabled && (engine.hasCdmAssociation() || engine.findTargetAirPodsDevice() != null)) {
            ApodsForegroundService.startFromBoot(context.applicationContext)
        }
    }
}
