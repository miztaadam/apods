package com.fenix.apods.protocol.aacp

/**
 * Stateful L2CAP stream framer for AACP packets (`04 00 04 00` messages and `00 00 04 00` connects).
 *
 * Splits coalesced packets received in a single socket read, reassembles packets fragmented across
 * multiple reads, recovers from corrupted lengths/headers, and caps internal buffering at 64 KB.
 */
class AacpFramer(
    private val maxBufferBytes: Int = DEFAULT_MAX_BUFFER_BYTES
) {
    private var buf: ByteArray = ByteArray(INITIAL_CAPACITY)
    private var len: Int = 0

    /** Appends [chunk] to the internal stream buffer and returns all complete frames ready now. */
    fun feed(chunk: ByteArray): List<ByteArray> {
        if (chunk.isEmpty()) return emptyList()
        appendBounded(chunk)

        val frames = ArrayList<ByteArray>()
        while (len > 0) {
            if (!alignToHeader()) break
            if (len < AacpOpcodes.MIN_PACKET_SIZE) break

            when (val sizeResult = determineFrameLength()) {
                FrameLength.NeedMoreBytes -> {
                    if (len >= maxBufferBytes) {
                        // Prevent stalled buffer when a bogus length traps the stream near cap.
                        consume(AacpOpcodes.HEADER_SIZE)
                    } else {
                        break
                    }
                }
                FrameLength.Invalid -> consume(AacpOpcodes.HEADER_SIZE)
                is FrameLength.Exact -> {
                    if (sizeResult.size > maxBufferBytes) {
                        consume(AacpOpcodes.HEADER_SIZE)
                    } else if (len < sizeResult.size) {
                        break
                    } else {
                        frames.add(buf.copyOfRange(0, sizeResult.size))
                        consume(sizeResult.size)
                    }
                }
                FrameLength.Variable -> {
                    val nextHeader = findHeaderIndex(startFrom = AacpOpcodes.MIN_PACKET_SIZE)
                    if (nextHeader >= AacpOpcodes.MIN_PACKET_SIZE) {
                        frames.add(buf.copyOfRange(0, nextHeader))
                        consume(nextHeader)
                    } else {
                        break
                    }
                }
            }
        }
        return frames
    }

    /**
     * Emits a buffered variable-length tail frame (such as `INFORMATION 0x1D`) after a complete
     * L2CAP read ends with no subsequent packet header yet. Incomplete fixed-length frames are kept.
     */
    fun flushPending(): List<ByteArray> {
        if (len < AacpOpcodes.MIN_PACKET_SIZE) return emptyList()
        if (!alignToHeader()) return emptyList()
        if (len < AacpOpcodes.MIN_PACKET_SIZE) return emptyList()

        return if (determineFrameLength() == FrameLength.Variable) {
            val frame = buf.copyOfRange(0, len)
            consume(len)
            listOf(frame)
        } else {
            emptyList()
        }
    }

    /** Returns `true` when un-emitted partial or variable-length bytes remain buffered. */
    fun hasPendingBytes(): Boolean = len > 0

    /** Clears all buffered partial bytes. */
    fun reset() {
        len = 0
    }

    private fun appendBounded(chunk: ByteArray) {
        if (chunk.size >= maxBufferBytes) {
            val start = chunk.size - maxBufferBytes
            ensureCapacity(maxBufferBytes)
            chunk.copyInto(buf, destinationOffset = 0, startIndex = start, endIndex = chunk.size)
            len = maxBufferBytes
            return
        }

        val combined = len + chunk.size
        if (combined > maxBufferBytes) {
            val drop = combined - maxBufferBytes
            consume(drop)
        }
        ensureCapacity(len + chunk.size)
        chunk.copyInto(buf, destinationOffset = len)
        len += chunk.size
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buf.size) return
        var newCap = buf.size.coerceAtLeast(INITIAL_CAPACITY)
        while (newCap < required) {
            newCap *= 2
        }
        buf = buf.copyOf(newCap)
    }

    private fun alignToHeader(): Boolean {
        val headerIdx = findHeaderIndex(startFrom = 0)
        if (headerIdx == 0) return true
        if (headerIdx > 0) {
            consume(headerIdx)
            return true
        }
        val retain = trailingHeaderPrefixLength()
        if (len > retain) {
            consume(len - retain)
        }
        return false
    }

    private fun findHeaderIndex(startFrom: Int): Int {
        val limit = len - AacpOpcodes.HEADER_SIZE
        var i = startFrom
        while (i <= limit) {
            if (isHeaderAt(i)) return i
            i++
        }
        return -1
    }

    private fun trailingHeaderPrefixLength(): Int {
        val maxCheck = minOf(CONNECT_SIGNATURE_BYTES.size - 1, len)
        for (k in maxCheck downTo 1) {
            val start = len - k
            if (matchesHeaderPrefix(start, k)) return k
        }
        return 0
    }

    private fun matchesHeaderPrefix(start: Int, count: Int): Boolean {
        if (count < MESSAGE_HEADER_BYTES.size &&
            (0 until count).all { idx -> buf[start + idx] == MESSAGE_HEADER_BYTES[idx] }
        ) {
            return true
        }
        return count < CONNECT_SIGNATURE_BYTES.size &&
            (0 until count).all { idx -> buf[start + idx] == CONNECT_SIGNATURE_BYTES[idx] }
    }

    private fun isHeaderAt(offset: Int): Boolean =
        isMessageHeaderAt(offset) || isConnectHeaderAt(offset)

    private fun isMessageHeaderAt(offset: Int): Boolean {
        if (offset < 0 || offset + AacpOpcodes.HEADER_SIZE > len) return false
        return buf[offset] == 0x04.toByte() &&
            buf[offset + 1] == 0x00.toByte() &&
            buf[offset + 2] == 0x04.toByte() &&
            buf[offset + 3] == 0x00.toByte()
    }

    private fun isConnectHeaderAt(offset: Int): Boolean {
        // Require the full 6-byte connect signature `00 00 04 00 01 00` so a variable-length
        // packet ending in `00 00` immediately before a `04 00 04 00` message header is NEVER
        // misread as a 16-byte connect packet that swallows the next real frame.
        if (offset < 0 || offset + CONNECT_SIGNATURE_BYTES.size > len) return false
        return buf[offset] == 0x00.toByte() &&
            buf[offset + 1] == 0x00.toByte() &&
            buf[offset + 2] == 0x04.toByte() &&
            buf[offset + 3] == 0x00.toByte() &&
            buf[offset + 4] == 0x01.toByte() &&
            buf[offset + 5] == 0x00.toByte()
    }

    private fun isConnectAtZero(): Boolean = isConnectHeaderAt(0)

    private fun determineFrameLength(): FrameLength {
        if (isConnectAtZero()) return FrameLength.Exact(CONNECT_PACKET_LENGTH)

        return when (buf[4]) {
            AacpOpcodes.CONTROL_COMMAND -> FrameLength.Exact(CONTROL_COMMAND_LENGTH)
            AacpOpcodes.EAR_DETECTION -> FrameLength.Exact(EAR_DETECTION_LENGTH)
            AacpOpcodes.STEM_PRESS -> FrameLength.Exact(STEM_PRESS_LENGTH)
            AacpOpcodes.CONVERSATION_AWARENESS -> FrameLength.Exact(CONVERSATION_AWARENESS_LENGTH)
            AacpOpcodes.HEADPHONE_ACCOMMODATION -> FrameLength.Exact(HEADPHONE_ACCOMMODATION_LENGTH)
            AacpOpcodes.CUSTOM_EQ -> FrameLength.Exact(CUSTOM_EQ_LENGTH)
            AacpOpcodes.BATTERY_INFO -> {
                if (len < 7) FrameLength.NeedMoreBytes
                else {
                    val count = buf[6].toInt() and 0xFF
                    if (count > MAX_BATTERY_ENTRIES) FrameLength.Invalid
                    else FrameLength.Exact(7 + count * 5)
                }
            }
            AacpOpcodes.BUDDY_COMMAND -> {
                if (len < 12) FrameLength.NeedMoreBytes
                else FrameLength.Exact(12 + readUInt16Le(10))
            }
            AacpOpcodes.MICROPHONE_STREAM -> {
                if (len < 10) FrameLength.NeedMoreBytes
                else FrameLength.Exact(10 + readUInt16Le(8))
            }
            AacpOpcodes.RENAME -> {
                if (len < 9) FrameLength.NeedMoreBytes
                else FrameLength.Exact(9 + readUInt16Le(7))
            }
            AacpOpcodes.MAGIC_KEYS_RESPONSE -> determineMagicKeysLength()
            else -> FrameLength.Variable
        }
    }

    private fun determineMagicKeysLength(): FrameLength {
        if (len < 7) return FrameLength.NeedMoreBytes
        val count = buf[6].toInt() and 0xFF
        if (count > MAX_MAGIC_KEY_ENTRIES) return FrameLength.Invalid

        var pos = 7
        repeat(count) {
            if (pos + 4 > len) return FrameLength.NeedMoreBytes
            val keyLen = readUInt16Le(pos + 2)
            if (keyLen > MAX_MAGIC_KEY_LENGTH) return FrameLength.Invalid
            pos += 4 + keyLen
            if (pos > maxBufferBytes) return FrameLength.Invalid
        }
        return FrameLength.Exact(pos)
    }

    private fun readUInt16Le(offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    private fun consume(count: Int) {
        if (count <= 0) return
        if (count >= len) {
            len = 0
            return
        }
        buf.copyInto(buf, destinationOffset = 0, startIndex = count, endIndex = len)
        len -= count
    }

    private sealed interface FrameLength {
        data object NeedMoreBytes : FrameLength
        data object Invalid : FrameLength
        data class Exact(val size: Int) : FrameLength
        data object Variable : FrameLength
    }

    companion object {
        const val DEFAULT_MAX_BUFFER_BYTES: Int = 64 * 1024
        private const val INITIAL_CAPACITY: Int = 4096
        private const val CONNECT_PACKET_LENGTH: Int = 16
        private const val CONTROL_COMMAND_LENGTH: Int = 11
        private const val EAR_DETECTION_LENGTH: Int = 8
        private const val STEM_PRESS_LENGTH: Int = 8
        private const val CONVERSATION_AWARENESS_LENGTH: Int = 10
        private const val CUSTOM_EQ_LENGTH: Int = 10
        private const val HEADPHONE_ACCOMMODATION_LENGTH: Int = 140
        private const val MAX_BATTERY_ENTRIES: Int = 16
        private const val MAX_MAGIC_KEY_ENTRIES: Int = 32
        private const val MAX_MAGIC_KEY_LENGTH: Int = 4096

        private val MESSAGE_HEADER_BYTES = byteArrayOf(0x04, 0x00, 0x04, 0x00)
        private val CONNECT_SIGNATURE_BYTES = byteArrayOf(0x00, 0x00, 0x04, 0x00, 0x01, 0x00)
    }
}
