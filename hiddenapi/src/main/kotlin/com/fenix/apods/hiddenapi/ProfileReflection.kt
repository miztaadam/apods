package com.fenix.apods.hiddenapi

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import java.lang.reflect.InvocationTargetException

/**
 * Typed reflection bridge for Bluetooth device and audio profile connect/disconnect methods.
 */
object ProfileReflection {

    sealed interface InvokeResult<out T> {
        data class Success<T>(val value: T) : InvokeResult<T>
        data class SecurityFailure(val cause: SecurityException) : InvokeResult<Nothing>
        data class Failure(val cause: Throwable) : InvokeResult<Nothing>
    }

    fun connectDevice(device: BluetoothDevice): InvokeResult<Int> =
        invokeIntMethod(target = device, methodName = "connect")

    fun disconnectDevice(device: BluetoothDevice): InvokeResult<Int> =
        invokeIntMethod(target = device, methodName = "disconnect")

    fun connectA2dp(proxy: BluetoothA2dp, device: BluetoothDevice): InvokeResult<Boolean> =
        invokeBooleanDeviceMethod(target = proxy, methodName = "connect", device = device)

    fun disconnectA2dp(proxy: BluetoothA2dp, device: BluetoothDevice): InvokeResult<Boolean> =
        invokeBooleanDeviceMethod(target = proxy, methodName = "disconnect", device = device)

    fun connectHeadset(proxy: BluetoothHeadset, device: BluetoothDevice): InvokeResult<Boolean> =
        invokeBooleanDeviceMethod(target = proxy, methodName = "connect", device = device)

    fun disconnectHeadset(proxy: BluetoothHeadset, device: BluetoothDevice): InvokeResult<Boolean> =
        invokeBooleanDeviceMethod(target = proxy, methodName = "disconnect", device = device)

    private fun invokeIntMethod(target: Any, methodName: String): InvokeResult<Int> =
        invokeHidden(
            target = target,
            methodName = methodName,
            paramTypes = emptyArray(),
            args = emptyArray()
        ) { result ->
            result as? Int ?: throw ClassCastException("Expected Int from $methodName, got $result")
        }

    private fun invokeBooleanDeviceMethod(
        target: Any,
        methodName: String,
        device: BluetoothDevice
    ): InvokeResult<Boolean> = invokeHidden(
        target = target,
        methodName = methodName,
        paramTypes = arrayOf(BluetoothDevice::class.java),
        args = arrayOf(device)
    ) { result ->
        result as? Boolean ?: throw ClassCastException("Expected Boolean from $methodName, got $result")
    }

    private inline fun <T> invokeHidden(
        target: Any,
        methodName: String,
        paramTypes: Array<Class<*>>,
        args: Array<Any?>,
        transform: (Any?) -> T
    ): InvokeResult<T> {
        HiddenApiBridge.ensureExemptions()
        return try {
            val method = target.javaClass.getMethod(methodName, *paramTypes)
            method.isAccessible = true
            InvokeResult.Success(transform(method.invoke(target, *args)))
        } catch (ite: InvocationTargetException) {
            val cause = ite.targetException ?: ite
            if (cause is SecurityException) {
                InvokeResult.SecurityFailure(cause)
            } else {
                InvokeResult.Failure(cause)
            }
        } catch (se: SecurityException) {
            InvokeResult.SecurityFailure(se)
        } catch (t: Throwable) {
            InvokeResult.Failure(t)
        }
    }
}
