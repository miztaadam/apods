package com.fenix.apods.hiddenapi

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.ParcelUuid
import java.lang.reflect.InvocationTargetException

/**
 * Constructs Classic BR/EDR L2CAP sockets targeting the Apple AACP PSM (`0x1001` / `4097`).
 */
object L2capSocketFactory {

    val AACP_UUID: ParcelUuid = ParcelUuid.fromString("74ec2172-0bad-4d01-8f77-997b2be0722a")
    const val AACP_PSM: Int = 4097

    private const val TYPE_L2CAP: Int = 3

    private data class ConstructorCandidate(
        val paramTypes: List<Class<*>>,
        val args: List<Any?>
    )

    /**
     * Creates a connected-ready (unconnected) BR/EDR L2CAP [BluetoothSocket] for [device].
     * Prioritizes the ColorOS 17 / API 37 verified 7-argument signature and falls back to
     * legacy AOSP signatures defensively.
     */
    fun createAacpSocket(adapter: BluetoothAdapter, device: BluetoothDevice): BluetoothSocket {
        HiddenApiBridge.ensureExemptions()

        val candidates = listOf(
            // Phase 0 verified on Android 17 / ColorOS 17 (`ctor[3]`).
            ConstructorCandidate(
                paramTypes = listOf(
                    BluetoothAdapter::class.java,
                    BluetoothDevice::class.java,
                    Int::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    ParcelUuid::class.java
                ),
                args = listOf(adapter, device, TYPE_L2CAP, true, true, AACP_PSM, AACP_UUID)
            ),
            ConstructorCandidate(
                paramTypes = listOf(
                    BluetoothDevice::class.java,
                    Int::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    ParcelUuid::class.java
                ),
                args = listOf(device, TYPE_L2CAP, true, true, AACP_PSM, AACP_UUID)
            ),
            ConstructorCandidate(
                paramTypes = listOf(
                    BluetoothDevice::class.java,
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    ParcelUuid::class.java
                ),
                args = listOf(device, TYPE_L2CAP, -1, true, true, AACP_PSM, AACP_UUID)
            ),
            ConstructorCandidate(
                paramTypes = listOf(
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    BluetoothDevice::class.java,
                    Int::class.javaPrimitiveType!!,
                    ParcelUuid::class.java
                ),
                args = listOf(TYPE_L2CAP, -1, true, true, device, AACP_PSM, AACP_UUID)
            ),
            ConstructorCandidate(
                paramTypes = listOf(
                    Int::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    BluetoothDevice::class.java,
                    Int::class.javaPrimitiveType!!,
                    ParcelUuid::class.java
                ),
                args = listOf(TYPE_L2CAP, true, true, device, AACP_PSM, AACP_UUID)
            )
        )

        var lastError: Throwable? = null
        for (candidate in candidates) {
            try {
                val ctor = BluetoothSocket::class.java.getDeclaredConstructor(
                    *candidate.paramTypes.toTypedArray()
                )
                ctor.isAccessible = true
                return ctor.newInstance(*candidate.args.toTypedArray())
            } catch (ite: InvocationTargetException) {
                lastError = ite.targetException ?: ite
            } catch (t: Throwable) {
                lastError = t
            }
        }

        throw IllegalStateException(
            "Unable to construct BR/EDR L2CAP BluetoothSocket for PSM $AACP_PSM",
            lastError
        )
    }
}
