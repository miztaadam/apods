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
import android.os.DeadObjectException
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
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.time.Duration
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
    suspend fun isAudioConnected(device: BluetoothDevice): Boolean = false
    suspend fun warmUpProxies() = Unit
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

    @Volatile
    private var closed: Boolean = false

    override fun currentTier(): ProfileDriverTier = activeTier

    override suspend fun connectAudio(device: BluetoothDevice): ProfileResult =
        executeProfileAction(device = device, connect = true)

    override suspend fun disconnectAudio(device: BluetoothDevice): ProfileResult =
        executeProfileAction(device = device, connect = false)

    override suspend fun warmUpProxies() {
        withContext(ioDispatcher) {
            if (!hasBluetoothConnectPermission() || closed) return@withContext
            getProfileProxy(BluetoothProfile.A2DP)
            getProfileProxy(BluetoothProfile.HEADSET)
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun isAudioConnected(device: BluetoothDevice): Boolean = withContext(ioDispatcher) {
        if (!hasBluetoothConnectPermission()) return@withContext false
        val a2dpProxy = cachedA2dp ?: (getProfileProxy(BluetoothProfile.A2DP) as? BluetoothA2dp)
            ?: return@withContext false
        try {
            val state = a2dpProxy.getConnectionState(device)
            state == BluetoothProfile.STATE_CONNECTED || state == BluetoothProfile.STATE_CONNECTING
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    fun close() {
        closed = true
        val btAdapter = adapter ?: return
        val a2dp = cachedA2dp
        val headset = cachedHeadset
        cachedA2dp = null
        cachedHeadset = null
        a2dp?.let { proxy ->
            runCatching { btAdapter.closeProfileProxy(BluetoothProfile.A2DP, proxy) }
        }
        headset?.let { proxy ->
            runCatching { btAdapter.closeProfileProxy(BluetoothProfile.HEADSET, proxy) }
        }
    }

    @SuppressLint("MissingPermission")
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
                    if (connect) {
                        // Kick A2DP in parallel using the already-warmed proxy so AVDTP starts
                        // immediately alongside HFP RFCOMM rather than waiting for HFP SLC setup.
                        cachedA2dp?.let { a2dp ->
                            val state = runCatching { a2dp.getConnectionState(device) }
                                .getOrDefault(BluetoothProfile.STATE_DISCONNECTED)
                            if (state == BluetoothProfile.STATE_DISCONNECTED) {
                                ProfileReflection.connectA2dp(a2dp, device)
                            }
                        }
                    }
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
                    if (a2dpResult.cause is DeadObjectException) {
                        cachedA2dp = null
                    }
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
        if (closed) return null
        cachedProxyFor(profile)?.let { return it }
        val btAdapter = adapter ?: return null

        return proxyMutex.withLock {
            if (closed) return@withLock null
            cachedProxyFor(profile)?.let { return@withLock it }
            withTimeoutOrNull(PROXY_BIND_TIMEOUT_MS) {
                suspendCancellableCoroutine<BluetoothProfile?> { cont ->
                    val listener = object : BluetoothProfile.ServiceListener {
                        override fun onServiceConnected(profileId: Int, proxy: BluetoothProfile) {
                            if (closed) {
                                runCatching { btAdapter.closeProfileProxy(profileId, proxy) }
                                if (cont.isActive) {
                                    cont.resume(null)
                                }
                                return
                            }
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
            ShizukuProfileInvoker.invokeConnectOrDisconnect(
                service = shizukuService,
                aidlInterface = aidlInterface,
                connect = methodName == "connect",
                device = device,
                deviceType = BluetoothDevice::class.java,
                primaryAttributionSource = attributionSource,
                attributionType = AttributionSource::class.java,
                fallbackAttributionSource = context.attributionSource
            )
        } catch (_: Throwable) {
            false
        }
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

/**
 * Reflective AIDL dispatcher supporting Android 13-17 Bluetooth Mainline 3-arg
 * `(BluetoothDevice, AttributionSource, SynchronousResultReceiver)` signatures as well as
 * 2-arg `(BluetoothDevice, AttributionSource)` and legacy 1-arg `(BluetoothDevice)` signatures.
 */
internal object ShizukuProfileInvoker {
    private const val RESULT_TIMEOUT_MS: Long = 5_000L

    fun invokeConnectOrDisconnect(
        service: Any,
        aidlInterface: Class<*>,
        connect: Boolean,
        device: Any,
        deviceType: Class<*>,
        primaryAttributionSource: Any,
        attributionType: Class<*>,
        fallbackAttributionSource: Any? = null
    ): Boolean {
        val preferredNames = if (connect) {
            listOf("connectWithAttribution", "connect")
        } else {
            listOf("disconnectWithAttribution", "disconnect")
        }

        val candidates = preferredNames.flatMap { targetName ->
            aidlInterface.methods
                .filter { it.name == targetName }
                .sortedByDescending { it.parameterTypes.size }
        }

        for (method in candidates) {
            val params = method.parameterTypes
            when {
                params.size == 3 &&
                    params[0] == deviceType &&
                    params[1] == attributionType &&
                    isSynchronousResultReceiverType(params[2]) -> {
                    val outcome = invokeWithResultReceiver(
                        service = service,
                        method = method,
                        device = device,
                        receiverClass = params[2],
                        primaryAttributionSource = primaryAttributionSource,
                        fallbackAttributionSource = fallbackAttributionSource
                    )
                    if (outcome != null) return outcome
                }
                params.size == 2 &&
                    params[0] == deviceType &&
                    params[1] == attributionType -> {
                    val outcome = invokeDirectBooleanWithAttribution(
                        service = service,
                        method = method,
                        device = device,
                        primaryAttributionSource = primaryAttributionSource,
                        fallbackAttributionSource = fallbackAttributionSource
                    )
                    if (outcome != null) return outcome
                }
                params.size == 1 && params[0] == deviceType -> {
                    val outcome = runCatching {
                        method.invoke(service, device) as? Boolean
                    }.getOrNull()
                    if (outcome != null) return outcome
                }
            }
        }
        return false
    }

    private fun invokeWithResultReceiver(
        service: Any,
        method: Method,
        device: Any,
        receiverClass: Class<*>,
        primaryAttributionSource: Any,
        fallbackAttributionSource: Any?
    ): Boolean? {
        return try {
            val receiver = instantiateResultReceiver(receiverClass) ?: return null
            method.invoke(service, device, primaryAttributionSource, receiver)
            awaitBooleanResult(receiver)
        } catch (ite: InvocationTargetException) {
            if (ite.targetException is SecurityException &&
                fallbackAttributionSource != null &&
                fallbackAttributionSource !== primaryAttributionSource
            ) {
                runCatching {
                    val retryReceiver = instantiateResultReceiver(receiverClass) ?: return@runCatching null
                    method.invoke(service, device, fallbackAttributionSource, retryReceiver)
                    awaitBooleanResult(retryReceiver)
                }.getOrNull()
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun invokeDirectBooleanWithAttribution(
        service: Any,
        method: Method,
        device: Any,
        primaryAttributionSource: Any,
        fallbackAttributionSource: Any?
    ): Boolean? {
        return try {
            method.invoke(service, device, primaryAttributionSource) as? Boolean
        } catch (ite: InvocationTargetException) {
            if (ite.targetException is SecurityException &&
                fallbackAttributionSource != null &&
                fallbackAttributionSource !== primaryAttributionSource
            ) {
                runCatching {
                    method.invoke(service, device, fallbackAttributionSource) as? Boolean
                }.getOrNull()
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun isSynchronousResultReceiverType(cls: Class<*>): Boolean =
        cls.simpleName == "SynchronousResultReceiver" ||
            cls.name.endsWith("SynchronousResultReceiver") ||
            cls.methods.any { it.name == "awaitResultNoInterrupt" || it.name == "awaitResult" }

    private fun instantiateResultReceiver(receiverClass: Class<*>): Any? {
        runCatching {
            val getMethod = receiverClass.getMethod("get")
            if (Modifier.isStatic(getMethod.modifiers)) {
                return getMethod.invoke(null)
            }
        }
        return runCatching {
            val ctor = receiverClass.getDeclaredConstructor()
            ctor.isAccessible = true
            ctor.newInstance()
        }.getOrNull()
    }

    private fun awaitBooleanResult(receiver: Any): Boolean? {
        val receiverClass = receiver.javaClass
        val resultObj = runCatching {
            val awaitDuration = receiverClass.getMethod("awaitResultNoInterrupt", Duration::class.java)
            awaitDuration.isAccessible = true
            awaitDuration.invoke(receiver, Duration.ofMillis(RESULT_TIMEOUT_MS))
        }.recoverCatching { throwable ->
            if (throwable is InvocationTargetException) throw throwable
            val awaitDuration = receiverClass.getMethod("awaitResult", Duration::class.java)
            awaitDuration.isAccessible = true
            awaitDuration.invoke(receiver, Duration.ofMillis(RESULT_TIMEOUT_MS))
        }.recoverCatching { throwable ->
            if (throwable is InvocationTargetException) throw throwable
            val awaitLong = receiverClass.getMethod("awaitResultNoInterrupt", Long::class.javaPrimitiveType)
            awaitLong.isAccessible = true
            awaitLong.invoke(receiver, RESULT_TIMEOUT_MS)
        }.getOrElse { throwable ->
            if (throwable is InvocationTargetException) throw throwable
            receiver
        } ?: return null

        if (resultObj is Boolean) return resultObj

        return runCatching {
            val getValueWithDefault = resultObj.javaClass.getMethod("getValue", Any::class.java)
            getValueWithDefault.isAccessible = true
            getValueWithDefault.invoke(resultObj, false) as? Boolean
        }.recoverCatching { throwable ->
            if (throwable is InvocationTargetException) throw throwable
            val getValueNoArg = resultObj.javaClass.getMethod("getValue")
            getValueNoArg.isAccessible = true
            getValueNoArg.invoke(resultObj) as? Boolean
        }.getOrThrow()
    }
}
