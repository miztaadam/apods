package com.fenix.apods.protocol

/** Shared little-endian binary read/write helpers internal to `:protocol`. */
internal object LittleEndian {

    fun readUInt16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    fun readInt16(bytes: ByteArray, offset: Int): Short =
        readUInt16(bytes, offset).toShort()

    fun readInt32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    fun readUInt32(bytes: ByteArray, offset: Int): UInt =
        readInt32(bytes, offset).toUInt()

    fun writeInt32(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value and 0xFF).toByte()
        dest[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dest[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dest[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    fun writeUInt32(dest: ByteArray, offset: Int, value: UInt) {
        writeInt32(dest, offset, value.toInt())
    }
}
