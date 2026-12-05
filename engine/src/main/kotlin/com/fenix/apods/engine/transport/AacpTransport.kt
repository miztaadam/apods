package com.fenix.apods.engine.transport

/**
 * Bidirectional byte transport for AACP L2CAP sessions.
 * Abstracted so [ConnectionStateMachine] can run deterministically on JVM with fake transports.
 */
interface AacpTransport {
    val isConnected: Boolean

    suspend fun connect()

    /** Reads up to `buffer.size` bytes into [buffer], returning byte count or `-1` on EOF. */
    suspend fun read(buffer: ByteArray): Int

    suspend fun write(packet: ByteArray)

    fun close()
}
