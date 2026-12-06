package com.fenix.apods.extras.audiopro

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Decodes AirPods 64kHz mono AAC-ELD frames (`0x58`) into 16-bit little-endian PCM bytes. */
interface EldFrameDecoder : AutoCloseable {
    fun decodeToPcm64k(aacEldBytes: ByteArray): ByteArray
    override fun close()
}

/**
 * `MediaCodec` decoder configured for `audio/mp4a-latm` (`AACObjectELD`, `64000 Hz`, mono,
 * `csd-0 = F8 E6 30 00`), verified working on ColorOS 17 (`c2.android.aac.decoder`).
 */
class EldAudioDecoder : EldFrameDecoder {

    private val lock = Any()
    private var codec: MediaCodec? = null
    private var closed: Boolean = false
    private var frameCounter: Long = 0L

    override fun decodeToPcm64k(aacEldBytes: ByteArray): ByteArray {
        if (aacEldBytes.isEmpty()) return ByteArray(0)
        synchronized(lock) {
            if (closed) return ByteArray(0)
            val activeCodec = ensureCodecLocked()
            return try {
                val inputIndex = activeCodec.dequeueInputBuffer(INPUT_TIMEOUT_US)
                if (inputIndex >= 0) {
                    val inputBuffer = activeCodec.getInputBuffer(inputIndex)
                    if (inputBuffer != null) {
                        inputBuffer.clear()
                        val writeLen = minOf(aacEldBytes.size, inputBuffer.remaining())
                        inputBuffer.put(aacEldBytes, 0, writeLen)
                        val ptsUs = frameCounter * FRAME_DURATION_US
                        frameCounter++
                        activeCodec.queueInputBuffer(inputIndex, 0, writeLen, ptsUs, 0)
                    } else {
                        activeCodec.queueInputBuffer(inputIndex, 0, 0, 0L, 0)
                    }
                }

                val outputStream = ByteArrayOutputStream()
                val bufferInfo = MediaCodec.BufferInfo()
                var timeoutUs = FIRST_OUTPUT_TIMEOUT_US
                var formatChanges = 0
                while (true) {
                    val outIndex = activeCodec.dequeueOutputBuffer(bufferInfo, timeoutUs)
                    when {
                        outIndex >= 0 -> {
                            timeoutUs = 0L
                            try {
                                if (bufferInfo.size > 0) {
                                    val outBuffer = activeCodec.getOutputBuffer(outIndex)
                                    if (outBuffer != null &&
                                        bufferInfo.offset >= 0 &&
                                        bufferInfo.size <= outBuffer.capacity() - bufferInfo.offset
                                    ) {
                                        outBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                        outBuffer.position(bufferInfo.offset)
                                        val pcmChunk = ByteArray(bufferInfo.size)
                                        outBuffer.get(pcmChunk)
                                        outputStream.write(pcmChunk)
                                    }
                                }
                            } finally {
                                activeCodec.releaseOutputBuffer(outIndex, false)
                            }
                        }
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            formatChanges++
                            if (formatChanges > MAX_FORMAT_CHANGES_PER_FRAME) {
                                timeoutUs = 0L
                            }
                        }
                        else -> break
                    }
                }
                outputStream.toByteArray()
            } catch (t: Throwable) {
                releaseCodecLocked()
                throw t
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            releaseCodecLocked()
        }
    }

    private fun releaseCodecLocked() {
        val active = codec
        codec = null
        if (active != null) {
            runCatching { active.stop() }
            runCatching { active.release() }
        }
    }

    private fun ensureCodecLocked(): MediaCodec {
        codec?.let { return it }
        val format = MediaFormat.createAudioFormat(MIME_AAC, SAMPLE_RATE_HZ, CHANNEL_COUNT).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, AAC_OBJECT_ELD)
            setByteBuffer("csd-0", ByteBuffer.wrap(ASC_ELD_64K_MONO.copyOf()))
        }
        val created = MediaCodec.createDecoderByType(MIME_AAC)
        try {
            created.configure(format, null, null, 0)
            created.start()
        } catch (t: Throwable) {
            runCatching { created.release() }
            throw t
        }
        codec = created
        return created
    }

    companion object {
        const val MIME_AAC: String = MediaFormat.MIMETYPE_AUDIO_AAC
        const val SAMPLE_RATE_HZ: Int = 64_000
        const val CHANNEL_COUNT: Int = 1
        const val AAC_OBJECT_ELD: Int = MediaCodecInfo.CodecProfileLevel.AACObjectELD
        val ASC_ELD_64K_MONO: ByteArray = byteArrayOf(
            0xF8.toByte(),
            0xE6.toByte(),
            0x30,
            0x00
        )
        private const val INPUT_TIMEOUT_US: Long = 10_000L
        private const val FIRST_OUTPUT_TIMEOUT_US: Long = 2_000L
        private const val FRAME_DURATION_US: Long = 7_500L
        private const val MAX_FORMAT_CHANGES_PER_FRAME: Int = 2
    }
}
