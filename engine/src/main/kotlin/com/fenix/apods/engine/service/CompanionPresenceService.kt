package com.fenix.apods.engine.service

import android.annotation.SuppressLint
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.os.Build
import androidx.annotation.RequiresApi
import com.fenix.apods.engine.ApodsEngine
import java.util.Locale

/**
 * Bound by Android's `CompanionDeviceManager` under `BIND_COMPANION_DEVICE_SERVICE` whenever
 * the associated AirPods appear or disappear nearby, waking [ApodsForegroundService] reliably
 * under ColorOS 17 background restrictions.
 */
class CompanionPresenceService : CompanionDeviceService() {

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) return
        val mac = associationInfo.deviceMacAddress?.toString()?.uppercase(Locale.US)
        handleAppeared(mac = mac, isBluetoothConnected = false)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) return
        val mac = associationInfo.deviceMacAddress?.toString()?.uppercase(Locale.US)
        handleDisappeared(mac)
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        val mac = resolveMacForAssociation(event.associationId)
        when (event.event) {
            DevicePresenceEvent.EVENT_BT_CONNECTED ->
                handleAppeared(mac = mac, isBluetoothConnected = true)

            DevicePresenceEvent.EVENT_BLE_APPEARED,
            DevicePresenceEvent.EVENT_SELF_MANAGED_APPEARED,
            DevicePresenceEvent.EVENT_SELF_MANAGED_NEARBY ->
                handleAppeared(mac = mac, isBluetoothConnected = false)

            DevicePresenceEvent.EVENT_BLE_DISAPPEARED,
            DevicePresenceEvent.EVENT_BT_DISCONNECTED,
            DevicePresenceEvent.EVENT_SELF_MANAGED_DISAPPEARED,
            DevicePresenceEvent.EVENT_SELF_MANAGED_NOT_NEARBY -> handleDisappeared(mac)
        }
    }

    private fun handleAppeared(mac: String?, isBluetoothConnected: Boolean) {
        val engine = ApodsEngine.getInstance(application)
        engine.onCompanionDeviceAppeared(mac, isBluetoothConnected = isBluetoothConnected)
        val shouldWakeService = isBluetoothConnected || engine.autoConnectEnabled
        if (shouldWakeService && !engine.snapshot.value.isHandoffSuppressed) {
            ApodsForegroundService.startFromCompanionPresence(applicationContext, mac)
        }
    }

    private fun handleDisappeared(mac: String?) {
        ApodsEngine.getInstance(application).onCompanionDeviceDisappeared(mac)
    }

    @SuppressLint("MissingPermission")
    private fun resolveMacForAssociation(associationId: Int): String? {
        val cdm = getSystemService(CompanionDeviceManager::class.java) ?: return null
        return runCatching {
            cdm.myAssociations
                .firstOrNull { it.id == associationId }
                ?.deviceMacAddress
                ?.toString()
                ?.uppercase(Locale.US)
        }.getOrNull()
    }
}
