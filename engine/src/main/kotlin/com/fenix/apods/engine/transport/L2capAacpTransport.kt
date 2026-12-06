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
import java.io.InputStream
import java.io.OutputStream

internal interface L2capSocketHandle {
    val isConnected: Boolean
    val inputStream: InputStream
    val outputStream: OutputStream
    fun connect()
    fun close()
}

private class AndroidBluetoothSocketHandle(
    private val delegate: BluetoothSocket
) : L2capSocketHandle {
    override val isConnected: Boolean
        get() = delegate.isConnected
    override val inputStream: InputStream
        get() = delegate.inputStream
    override val outputStream: OutputStream
        get() = delegate.outputStream

    @SuppressLint("MissingPermission")
    override fun connect() {
        delegate.connect()
    }

    override fun close() {
        delegate.close()
    }
}

/**
 * Classic BR/EDR L2CAP PSM `0x1001` (`4097`) implementation of [AacpTransport].
 * Callers must verify `Manifest.permission.BLUETOOTH_CONNECT` before invoking [connect].
 */
class L2capAacpTransport internal constructor(
    private val socketFactory: () -> L2capSocketHandle,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : AacpTransport {

    constructor(
        adapter: BluetoothAdapter,
        device: BluetoothDevice,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : this(
        socketFactory = {
            AndroidBluetoothSocketHandle(L2capSocketFactory.createAacpSocket(adapter, device))
        },
        ioDispatcher = ioDispatcher
    )

    private val socketLock = Any()
    private val writeMutex = Mutex()

    @Volatile
    private var socket: L2capSocketHandle? = null

    @Volatile
    private var closedExplicitly: Boolean = false

    override val isConnected: Boolean
        get() = socket?.isConnected == true

    override suspend fun connect() {
        withContext(ioDispatcher) {
            if (closedExplicitly || !currentCoroutineContext().isActive) {
                throw CancellationException("AACP L2CAP connect cancelled")
            }
            val created = socketFactory()
            val shouldAbort = synchronized(socketLock) {
                if (closedExplicitly) {
                    true
                } else {
                    socket = created
                    false
                }
            }
            if (shouldAbort) {
                runCatching { created.close() }
                throw CancellationException("AACP L2CAP connect cancelled")
            }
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
                synchronized(socketLock) {
                    if (socket === created) {
                        socket = null
                    }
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
        val active = synchronized(socketLock) {
            closedExplicitly = true
            val current = socket
            socket = null
            current
        }
        if (active != null) {
            runCatching { active.close() }
        }
    }
}
