package com.fenix.apods.engine.transport

enum class PacketDirection {
    TX,
    RX
}

data class PacketLogEntry(
    val timestampElapsedMs: Long,
    val direction: PacketDirection,
    val opcodeHex: String,
    val rawHex: String
)

/**
 * Thread-safe fixed-capacity ring buffer for diagnostic AACP packet inspection.
 * Evicts the oldest entry once [capacity] is reached so memory remains strictly bounded.
 */
class PacketRingBuffer(
    private val capacity: Int = DEFAULT_CAPACITY
) {
    init {
        require(capacity > 0) { "PacketRingBuffer capacity must be > 0, got $capacity" }
    }

    private val lock = Any()
    private val ring = arrayOfNulls<PacketLogEntry>(capacity)
    private var head: Int = 0
    private var count: Int = 0

    fun append(entry: PacketLogEntry) {
        synchronized(lock) {
            appendLocked(entry)
        }
    }

    fun snapshot(): List<PacketLogEntry> = synchronized(lock) {
        snapshotLocked()
    }

    fun appendAndSnapshot(entry: PacketLogEntry): List<PacketLogEntry> = synchronized(lock) {
        appendLocked(entry)
        snapshotLocked()
    }

    fun clear() {
        synchronized(lock) {
            ring.fill(null)
            head = 0
            count = 0
        }
    }

    private fun appendLocked(entry: PacketLogEntry) {
        if (count < capacity) {
            val tail = (head + count) % capacity
            ring[tail] = entry
            count++
        } else {
            ring[head] = entry
            head = (head + 1) % capacity
        }
    }

    private fun snapshotLocked(): List<PacketLogEntry> {
        if (count == 0) return emptyList()
        val out = ArrayList<PacketLogEntry>(count)
        for (i in 0 until count) {
            val item = ring[(head + i) % capacity]
            if (item != null) out.add(item)
        }
        return out
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 256
    }
}

private const val HEX_DIGITS = "0123456789ABCDEF"

internal fun ByteArray.toHexString(): String {
    if (isEmpty()) return ""
    val chars = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        chars[i * 2] = HEX_DIGITS[v ushr 4]
        chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
    }
    return String(chars)
}

internal fun extractOpcodeHex(packet: ByteArray): String {
    if (packet.size < 5) return "--"
    val op = packet[4].toInt() and 0xFF
    return "0x${HEX_DIGITS[op ushr 4]}${HEX_DIGITS[op and 0x0F]}"
}
