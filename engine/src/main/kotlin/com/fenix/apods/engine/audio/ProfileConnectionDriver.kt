package com.fenix.apods.engine.audio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.AttributionSource
import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.IInterface
import android.os.Process
import com.fenix.apods.hiddenapi.HiddenApiBridge
import com.fenix.apods.hiddenapi.ProfileReflection
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import java.lang.reflect.InvocationTargetException
import kotlin.coroutines.resume

enum class ProfileDriverTier {
    DIRECT_CDM,
    DIRECT_A2DP,
    SHIZUKU,
    USER_PROMPT_FALLBACK
}

sealed interface ProfileResult {
    data class Connected(val tier: ProfileDriverTier) : ProfileResult
    data class Disconnected(val tier: ProfileDriverTier) : ProfileResult
    data object NeedsUserPrompt : ProfileResult
    data class Failed(val reason: String) : ProfileResult
}

interface ProfileConnectionDriver {
    suspend fun connectAudio(device: BluetoothDevice): ProfileResult
    suspend fun disconnectAudio(device: BluetoothDevice): ProfileResult
    fun currentTier(): ProfileDriverTier
}

/**
 * 3-tier non-root audio profile connection driver verified against Phase 0 ColorOS 17 results:
 * 1. Tier 1a (`DIRECT_CDM`): `BluetoothDevice.connect()`/`disconnect()` (unlocked by CDM association).
 * 2. Tier 1b (`DIRECT_A2DP`): Direct `BluetoothA2dp.connect()`/`disconnect()` (permitted on ColorOS 17).
 * 3. Tier 2 (`SHIZUKU`): Opt-in Shizuku `IBluetoothA2dp`/`IBluetoothHeadset` binder proxy if direct tiers fail security checks.
 * 4. Tier 3 (`USER_PROMPT_FALLBACK`): Returns [ProfileResult.NeedsUserPrompt] without crashing.
 */
class AndroidProfileConnectionDriver(
    private val context: Context,
    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val shizukuEnabled: () -> Boolean = { true }
) : ProfileConnectionDriver {

    private val proxyMutex = Mutex()

    @Volatile
    private var cachedA2dp: BluetoothA2dp? = null

    @Volatile
    private var cachedHeadset: BluetoothHeadset? = null

    @Volatile
    private var activeTier: ProfileDriverTier = ProfileDriverTier.USER_PROMPT_FALLBACK

    override fun currentTier(): ProfileDriverTier = activeTier

    override suspend fun connectAudio(device: BluetoothDevice): ProfileResult =
        executeProfileAction(device = device, connect = true)

    override suspend fun disconnectAudio(device: BluetoothDevice): ProfileResult =
        executeProfileAction(device = device, connect = false)

    fun close() {
        val btAdapter = adapter ?: return
        cachedA2dp?.let { proxy ->
            runCatching { btAdapter.closeProfileProxy(BluetoothProfile.A2DP, proxy) }
        }
        cachedHeadset?.let { proxy ->
            runCatching { btAdapter.closeProfileProxy(BluetoothProfile.HEADSET, proxy) }
        }
        cachedA2dp = null
        cachedHeadset = null
    }

    private suspend fun executeProfileAction(
        device: BluetoothDevice,
        connect: Boolean
    ): ProfileResult = withContext(ioDispatcher) {
        if (!hasBluetoothConnectPermission()) {
            return@withContext ProfileResult.Failed("BLUETOOTH_CONNECT permission not granted")
        }

        var sawSecurityFailure = false
        var lastFailureReason: String? = null

        // Tier 1a: Unified CDM-backed BluetoothDevice.connect() / disconnect()
        val deviceResult = if (connect) {
            ProfileReflection.connectDevice(device)
        } else {
            ProfileReflection.disconnectDevice(device)
        }
        when (deviceResult) {
            is ProfileReflection.InvokeResult.Success -> {
                if (deviceResult.value == BluetoothStatusCodes.SUCCESS) {
                    activeTier = ProfileDriverTier.DIRECT_CDM
                    return@withContext successResult(connect, ProfileDriverTier.DIRECT_CDM)
                }
                lastFailureReason = "BluetoothDevice ${actionName(connect)} returned status ${deviceResult.value}"
            }
            is ProfileReflection.InvokeResult.SecurityFailure -> {
                sawSecurityFailure = true
            }
            is ProfileReflection.InvokeResult.Failure -> {
                lastFailureReason = deviceResult.cause.message ?: deviceResult.cause::class.simpleName
            }
        }

        // Tier 1b: Direct BluetoothA2dp reflection (works directly on ColorOS 17 without privileged perms)
        val a2dpProxy = getProfileProxy(BluetoothProfile.A2DP) as? BluetoothA2dp

        if (a2dpProxy != null) {
            val a2dpResult = if (connect) {
                ProfileReflection.connectA2dp(a2dpProxy, device)
            } else {
                ProfileReflection.disconnectA2dp(a2dpProxy, device)
            }
            when (a2dpResult) {
                is ProfileReflection.InvokeResult.Success -> {
                    if (a2dpResult.value) {
                        // Best-effort HFP call alongside A2DP; ignore SecurityException on HFP.
                        (getProfileProxy(BluetoothProfile.HEADSET) as? BluetoothHeadset)?.let { hfp ->
                            if (connect) {
                                ProfileReflection.connectHeadset(hfp, device)
                            } else {
                                ProfileReflection.disconnectHeadset(hfp, device)
                            }
                        }
                        activeTier = ProfileDriverTier.DIRECT_A2DP
                        return@withContext successResult(connect, ProfileDriverTier.DIRECT_A2DP)
                    }
                    lastFailureReason = "BluetoothA2dp.${actionName(connect)} returned false"
                }
                is ProfileReflection.InvokeResult.SecurityFailure -> {
                    sawSecurityFailure = true
                }
                is ProfileReflection.InvokeResult.Failure -> {
                    lastFailureReason = a2dpResult.cause.message ?: a2dpResult.cause::class.simpleName
                }
            }
        } else if (lastFailureReason == null) {
            lastFailureReason = "BluetoothA2dp proxy unavailable"
        }

        // Tier 2: Opt-in Shizuku privileged binder proxy when direct tiers are blocked
        if (shizukuEnabled() && isShizukuReady()) {
            val action = actionName(connect)
            val headsetProxy = getProfileProxy(BluetoothProfile.HEADSET) as? BluetoothHeadset
            val a2dpOk = invokeViaShizuku(a2dpProxy, action, device)
            val hfpOk = invokeViaShizuku(headsetProxy, action, device)
            if (a2dpOk || hfpOk) {
                activeTier = ProfileDriverTier.SHIZUKU
                return@withContext successResult(connect, ProfileDriverTier.SHIZUKU)
            }
        }

        // Tier 3: Graceful non-crashing fallback
        activeTier = ProfileDriverTier.USER_PROMPT_FALLBACK
        if (sawSecurityFailure) {
            ProfileResult.NeedsUserPrompt
        } else {
            ProfileResult.Failed(lastFailureReason ?: "Unable to ${actionName(connect)} audio profiles")
        }
    }

    private fun successResult(connect: Boolean, tier: ProfileDriverTier): ProfileResult =
        if (connect) ProfileResult.Connected(tier) else ProfileResult.Disconnected(tier)

    private fun actionName(connect: Boolean): String = if (connect) "connect" else "disconnect"

    private fun hasBluetoothConnectPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private suspend fun getProfileProxy(profile: Int): BluetoothProfile? {
        cachedProxyFor(profile)?.let { return it }
        val btAdapter = adapter ?: return null

        return proxyMutex.withLock {
            cachedProxyFor(profile)?.let { return@withLock it }
            withTimeoutOrNull(PROXY_BIND_TIMEOUT_MS) {
                suspendCancellableCoroutine<BluetoothProfile?> { cont ->
                    val listener = object : BluetoothProfile.ServiceListener {
                        override fun onServiceConnected(profileId: Int, proxy: BluetoothProfile) {
                            storeCachedProxy(profileId, proxy)
                            if (cont.isActive) {
                                cont.resume(proxy)
                            }
                        }

                        override fun onServiceDisconnected(profileId: Int) {
                            storeCachedProxy(profileId, null)
                        }
                    }
                    val initiated = try {
                        btAdapter.getProfileProxy(context, listener, profile)
                    } catch (_: Throwable) {
                        false
                    }
                    if (!initiated && cont.isActive) {
                        cont.resume(null)
                    }
                }
            }
        }
    }

    private fun cachedProxyFor(profile: Int): BluetoothProfile? = when (profile) {
        BluetoothProfile.A2DP -> cachedA2dp
        BluetoothProfile.HEADSET -> cachedHeadset
        else -> null
    }

    private fun storeCachedProxy(profile: Int, proxy: BluetoothProfile?) {
        when (profile) {
            BluetoothProfile.A2DP -> cachedA2dp = proxy as? BluetoothA2dp
            BluetoothProfile.HEADSET -> cachedHeadset = proxy as? BluetoothHeadset
        }
    }

    private fun isShizukuReady(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    private fun invokeViaShizuku(
        proxy: BluetoothProfile?,
        methodName: String,
        device: BluetoothDevice
    ): Boolean {
        if (proxy == null) return false
        HiddenApiBridge.ensureExemptions()

        return try {
            val serviceInterface = extractProfileServiceInterface(proxy) ?: return false
            val rawBinder = serviceInterface.asBinder()
            val aidlInterface = serviceInterface.javaClass.interfaces.firstOrNull {
                IInterface::class.java.isAssignableFrom(it)
            } ?: return false

            val stubClass = Class.forName("${aidlInterface.name}\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            val shizukuService = asInterface.invoke(null, ShizukuBinderWrapper(rawBinder))
                ?: return false

            val attributionSource = buildShizukuAttributionSource()
            invokeProfileServiceMethod(shizukuService, aidlInterface, methodName, device, attributionSource)
        } catch (_: Throwable) {
            false
        }
    }

    private fun invokeProfileServiceMethod(
        service: Any,
        aidlInterface: Class<*>,
        methodName: String,
        device: BluetoothDevice,
        shizukuAttributionSource: AttributionSource
    ): Boolean {
        val methods = aidlInterface.methods.filter { it.name == methodName }
        for (method in methods) {
            val params = method.parameterTypes
            val args: Array<Any> = when {
                params.size == 2 &&
                    params[0] == BluetoothDevice::class.java &&
                    params[1] == AttributionSource::class.java -> {
                    arrayOf(device, shizukuAttributionSource)
                }
                params.size == 1 && params[0] == BluetoothDevice::class.java -> {
                    arrayOf(device)
                }
                else -> continue
            }

            try {
                val result = method.invoke(service, *args)
                return result as? Boolean ?: false
            } catch (ite: InvocationTargetException) {
                if (ite.targetException is SecurityException && params.size == 2) {
                    // Retry once with app AttributionSource if OEM binder validates app attribution.
                    val retry = runCatching {
                        method.invoke(service, device, context.attributionSource) as? Boolean
                    }.getOrNull()
                    if (retry == true) return true
                }
            } catch (_: Throwable) {
                // Try next overloaded method signature if available.
            }
        }
        return false
    }

    private fun buildShizukuAttributionSource(): AttributionSource {
        val uid = runCatching { Shizuku.getUid() }.getOrDefault(Process.SHELL_UID)
        val pkg = when (uid) {
            Process.SHELL_UID -> "com.android.shell"
            0 -> "android"
            else -> context.packageName
        }
        return AttributionSource.Builder(uid)
            .setPackageName(pkg)
            .build()
    }

    private fun extractProfileServiceInterface(proxy: BluetoothProfile): IInterface? {
        // Check direct getService() or mService field on proxy, or via mProfileConnector (Android 13+).
        invokeNoArgMember(proxy, "getService")?.let { if (it is IInterface) return it }
        readField(proxy, "mService")?.let { if (it is IInterface) return it }
        val connector = readField(proxy, "mProfileConnector") ?: return null
        invokeNoArgMember(connector, "getService")?.let { if (it is IInterface) return it }
        return readField(connector, "mService") as? IInterface
    }

    private fun invokeNoArgMember(target: Any, methodName: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                val method = cls.getDeclaredMethod(methodName)
                method.isAccessible = true
                return method.invoke(target)
            } catch (_: NoSuchMethodException) {
                cls = cls.superclass
            } catch (_: Throwable) {
                return null
            }
        }
        return null
    }

    private fun readField(target: Any, fieldName: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                val field = cls.getDeclaredField(fieldName)
                field.isAccessible = true
                return field.get(target)
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            } catch (_: Throwable) {
                return null
            }
        }
        return null
    }

    private companion object {
        const val PROXY_BIND_TIMEOUT_MS: Long = 1_500L
    }
}
