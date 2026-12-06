package com.fenix.apods.extras.audiopro

import kotlin.math.sqrt

/**
 * Pure-Kotlin PCM utilities for downsampling AirPods 64kHz mono 16-bit little-endian PCM to
 * 16kHz mono 16-bit PCM using a 4-tap box anti-aliasing low-pass filter and safe Int16 clamping.
 */
object PcmResampler {

    const val INPUT_SAMPLE_RATE_HZ: Int = 64_000
    const val OUTPUT_SAMPLE_RATE_HZ: Int = 16_000
    const val DECIMATION_FACTOR: Int = 4

    /**
     * Downsamples 64kHz mono 16-bit LE PCM bytes to 16kHz mono 16-bit LE PCM bytes (exact 4:1 ratio
     * across complete 4-sample / 8-byte blocks).
     */
    fun downsample64kTo16k(pcm64kLeBytes: ByteArray): ByteArray {
        val groupCount = pcm64kLeBytes.size / (DECIMATION_FACTOR * 2)
        if (groupCount <= 0) return ByteArray(0)

        val out = ByteArray(groupCount * 2)
        for (g in 0 until groupCount) {
            val baseByte = g * 8
            val s0 = readLeInt16(pcm64kLeBytes, baseByte)
            val s1 = readLeInt16(pcm64kLeBytes, baseByte + 2)
            val s2 = readLeInt16(pcm64kLeBytes, baseByte + 4)
            val s3 = readLeInt16(pcm64kLeBytes, baseByte + 6)
            val filtered = clampToInt16((s0.toLong() + s1.toLong() + s2.toLong() + s3.toLong()) / 4L)
            val outPos = g * 2
            val bits = filtered.toInt()
            out[outPos] = (bits and 0xFF).toByte()
            out[outPos + 1] = ((bits ushr 8) and 0xFF).toByte()
        }
        return out
    }

    /** Downsamples 64kHz mono 16-bit samples to 16kHz mono 16-bit samples with 4-tap box filter. */
    fun downsample64kTo16kSamples(samples64k: ShortArray): ShortArray {
        val groupCount = samples64k.size / DECIMATION_FACTOR
        if (groupCount <= 0) return ShortArray(0)
        return ShortArray(groupCount) { g ->
            val base = g * DECIMATION_FACTOR
            val avg = (
                samples64k[base].toLong() +
                    samples64k[base + 1].toLong() +
                    samples64k[base + 2].toLong() +
                    samples64k[base + 3].toLong()
                ) / 4L
            clampToInt16(avg)
        }
    }

    fun clampToInt16(value: Int): Short =
        value.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    fun clampToInt16(value: Long): Short =
        value.coerceIn(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong()).toShort()

    /** Computes normalized RMS amplitude in `[0f, 1f]` from 16-bit little-endian PCM bytes. */
    fun calculateRmsLevel(pcm16LeBytes: ByteArray): Float {
        val sampleCount = pcm16LeBytes.size / 2
        if (sampleCount <= 0) return 0f
        var sumSquares = 0.0
        for (i in 0 until sampleCount) {
            val sample = readLeInt16(pcm16LeBytes, i * 2).toDouble() / 32768.0
            sumSquares += sample * sample
        }
        val rms = sqrt(sumSquares / sampleCount.toDouble())
        return (rms * 2.8).toFloat().coerceIn(0f, 1f)
    }

    private fun readLeInt16(bytes: ByteArray, offset: Int): Short {
        val lo = bytes[offset].toInt() and 0xFF
        val hi = bytes[offset + 1].toInt()
        return ((hi shl 8) or lo).toShort()
    }
}

/**
 * Stateful streaming wrapper around [PcmResampler.downsample64kTo16k] that preserves sub-block
 * remainder bytes across arbitrary AAC-ELD decode frame boundaries.
 */
class Stream64kTo16kResampler {
    private var remainder = ByteArray(0)

    fun process(chunk64kBytes: ByteArray): ByteArray {
        if (chunk64kBytes.isEmpty()) return ByteArray(0)
        val combined = if (remainder.isEmpty()) {
            chunk64kBytes
        } else {
            remainder + chunk64kBytes
        }
        val alignedLen = (combined.size / 8) * 8
        remainder = if (alignedLen < combined.size) {
            combined.copyOfRange(alignedLen, combined.size)
        } else {
            ByteArray(0)
        }
        if (alignedLen == 0) return ByteArray(0)
        val alignedSlice = if (alignedLen == combined.size) combined else combined.copyOfRange(0, alignedLen)
        return PcmResampler.downsample64kTo16k(alignedSlice)
    }

    fun reset() {
        remainder = ByteArray(0)
    }
}
