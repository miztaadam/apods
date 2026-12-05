package com.fenix.apods.engine.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration

class ShizukuProfileInvokerTest {

    data class FakeDevice(val address: String)
    data class FakeAttribution(val uid: Int, val packageName: String)

    class FakeSyncResult<T>(
        private val value: T,
        private val error: Throwable? = null
    ) {
        fun getValue(defaultValue: T): T {
            error?.let { throw it }
            return value ?: defaultValue
        }
    }

    class FakeStaticSyncReceiver private constructor() {
        var result: FakeSyncResult<Boolean> = FakeSyncResult(false)

        fun awaitResultNoInterrupt(timeout: Duration): FakeSyncResult<Boolean> {
            require(timeout.toMillis() > 0)
            return result
        }

        companion object {
            @JvmStatic
            fun get(): FakeStaticSyncReceiver = FakeStaticSyncReceiver()
        }
    }

    class FakeCtorSyncReceiver {
        var result: FakeSyncResult<Boolean> = FakeSyncResult(false)

        fun awaitResult(timeout: Duration): FakeSyncResult<Boolean> {
            require(timeout.toMillis() > 0)
            return result
        }
    }

    interface Api37MainlineProfileService {
        fun connect(device: FakeDevice): Boolean
        fun connect(device: FakeDevice, attribution: FakeAttribution): Boolean
        fun connectWithAttribution(
            device: FakeDevice,
            attribution: FakeAttribution,
            receiver: FakeStaticSyncReceiver
        )

        fun disconnect(
            device: FakeDevice,
            attribution: FakeAttribution,
            receiver: FakeCtorSyncReceiver
        )
    }

    interface LegacyTwoArgProfileService {
        fun connect(device: FakeDevice, attribution: FakeAttribution): Boolean
        fun disconnect(device: FakeDevice): Boolean
    }

    @Test
    fun testPrefers3ArgWithAttributionAndSynchronousResultReceiverForApi35To37() {
        val calls = mutableListOf<String>()
        val device = FakeDevice("AA:BB:CC:DD:EE:FF")
        val shellAttr = FakeAttribution(2000, "com.android.shell")
        val appAttr = FakeAttribution(10553, "com.fenix.apods")

        val service = object : Api37MainlineProfileService {
            override fun connect(device: FakeDevice): Boolean {
                calls.add("1arg")
                return false
            }

            override fun connect(device: FakeDevice, attribution: FakeAttribution): Boolean {
                calls.add("2arg")
                return false
            }

            override fun connectWithAttribution(
                device: FakeDevice,
                attribution: FakeAttribution,
                receiver: FakeStaticSyncReceiver
            ) {
                calls.add("3arg:${attribution.packageName}")
                receiver.result = if (attribution == shellAttr) {
                    FakeSyncResult(value = false, error = SecurityException("UID/package mismatch"))
                } else {
                    FakeSyncResult(value = true)
                }
            }

            override fun disconnect(
                device: FakeDevice,
                attribution: FakeAttribution,
                receiver: FakeCtorSyncReceiver
            ) {
                calls.add("disconnect3arg:${attribution.packageName}")
                receiver.result = FakeSyncResult(value = true)
            }
        }

        val connected = ShizukuProfileInvoker.invokeConnectOrDisconnect(
            service = service,
            aidlInterface = Api37MainlineProfileService::class.java,
            connect = true,
            device = device,
            deviceType = FakeDevice::class.java,
            primaryAttributionSource = shellAttr,
            attributionType = FakeAttribution::class.java,
            fallbackAttributionSource = appAttr
        )
        assertTrue(connected)
        assertEquals(listOf("3arg:com.android.shell", "3arg:com.fenix.apods"), calls)

        calls.clear()
        val disconnected = ShizukuProfileInvoker.invokeConnectOrDisconnect(
            service = service,
            aidlInterface = Api37MainlineProfileService::class.java,
            connect = false,
            device = device,
            deviceType = FakeDevice::class.java,
            primaryAttributionSource = shellAttr,
            attributionType = FakeAttribution::class.java,
            fallbackAttributionSource = appAttr
        )
        assertTrue(disconnected)
        assertEquals(listOf("disconnect3arg:com.android.shell"), calls)
    }

    @Test
    fun testFallsBackTo2ArgAnd1ArgSignaturesWhen3ArgUnavailable() {
        val device = FakeDevice("11:22:33:44:55:66")
        val shellAttr = FakeAttribution(2000, "com.android.shell")

        val service = object : LegacyTwoArgProfileService {
            override fun connect(device: FakeDevice, attribution: FakeAttribution): Boolean = true
            override fun disconnect(device: FakeDevice): Boolean = false
        }

        assertTrue(
            ShizukuProfileInvoker.invokeConnectOrDisconnect(
                service = service,
                aidlInterface = LegacyTwoArgProfileService::class.java,
                connect = true,
                device = device,
                deviceType = FakeDevice::class.java,
                primaryAttributionSource = shellAttr,
                attributionType = FakeAttribution::class.java
            )
        )
        assertFalse(
            ShizukuProfileInvoker.invokeConnectOrDisconnect(
                service = service,
                aidlInterface = LegacyTwoArgProfileService::class.java,
                connect = false,
                device = device,
                deviceType = FakeDevice::class.java,
                primaryAttributionSource = shellAttr,
                attributionType = FakeAttribution::class.java
            )
        )
    }
}
