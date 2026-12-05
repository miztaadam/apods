package com.fenix.apods.engine.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import com.fenix.apods.hiddenapi.L2capSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Classic BR/EDR L2CAP PSM `0x1001` (`4097`) implementation of [AacpTransport].
 * Callers must verify `Manifest.permission.BLUETOOTH_CONNECT` before invoking [connect].
 */
class L2capAacpTransport(
    private val adapter: BluetoothAdapter,
    private val device: BluetoothDevice,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : AacpTransport {

    private val writeMutex = Mutex()

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var closedExplicitly: Boolean = false

    override val isConnected: Boolean
        get() = socket?.isConnected == true

    @SuppressLint("MissingPermission")
    override suspend fun connect() {
        withContext(ioDispatcher) {
            closedExplicitly = false
            val created = L2capSocketFactory.createAacpSocket(adapter, device)
            socket = created
            val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    runCatching { created.close() }
                }
            }
            try {
                created.connect()
                if (!currentCoroutineContext().isActive || closedExplicitly) {
                    runCatching { created.close() }
                    throw CancellationException("AACP L2CAP connect cancelled")
                }
            } catch (t: Throwable) {
                runCatching { created.close() }
                if (socket === created) {
                    socket = null
                }
                throw t
            } finally {
                handle?.dispose()
            }
        }
    }

    override suspend fun read(buffer: ByteArray): Int = withContext(ioDispatcher) {
        val active = socket ?: throw IOException("AACP L2CAP socket is not connected")
        active.inputStream.read(buffer)
    }

    override suspend fun write(packet: ByteArray) {
        writeMutex.withLock {
            withContext(ioDispatcher) {
                val active = socket ?: throw IOException("AACP L2CAP socket is not connected")
                val out = active.outputStream
                out.write(packet)
                out.flush()
            }
        }
    }

    override fun close() {
        closedExplicitly = true
        val active = socket
        socket = null
        if (active != null) {
            runCatching { active.close() }
        }
    }
}
