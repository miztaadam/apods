package com.fenix.apods.extras.findmy

enum class ProximityBand {
    UNKNOWN,
    FAR,
    NEAR,
    IMMEDIATE
}

data class ProximityEstimate(
    val band: ProximityBand,
    val smoothedDbm: Float?,
    val normalizedStrength: Float
)

/**
 * Exponential moving average (`alpha = 0.25f`) BLE RSSI proximity estimator mapping smoothed dBm
 * into Apple-style proximity bands (`IMMEDIATE > -55 dBm`, `NEAR -55..-72 dBm`, `FAR < -72 dBm`)
 * and normalized `0f..1f` radar strength across `-95..-40 dBm`.
 */
class RssiProximityEstimator(
    alpha: Float = DEFAULT_ALPHA
) {
    private val lock = Any()
    private val clampedAlpha: Float = if (alpha.isFinite()) alpha.coerceIn(0.01f, 1.0f) else DEFAULT_ALPHA
    private var smoothedDbm: Float? = null

    fun update(rawDbm: Int): ProximityEstimate = synchronized(lock) {
        if (rawDbm !in MIN_VALID_RSSI_DBM..MAX_VALID_RSSI_DBM) {
            return@synchronized currentLocked()
        }
        val prev = smoothedDbm
        val next = if (prev == null) {
            rawDbm.toFloat()
        } else {
            (clampedAlpha * rawDbm.toFloat()) + ((1f - clampedAlpha) * prev)
        }
        smoothedDbm = next
        estimateFor(next)
    }

    fun current(): ProximityEstimate = synchronized(lock) {
        currentLocked()
    }

    fun reset(): ProximityEstimate = synchronized(lock) {
        smoothedDbm = null
        UNKNOWN_ESTIMATE
    }

    private fun currentLocked(): ProximityEstimate {
        val currentSmoothed = smoothedDbm ?: return UNKNOWN_ESTIMATE
        return estimateFor(currentSmoothed)
    }

    private fun estimateFor(smoothed: Float): ProximityEstimate {
        val band = when {
            smoothed > IMMEDIATE_THRESHOLD_DBM -> ProximityBand.IMMEDIATE
            smoothed >= NEAR_THRESHOLD_DBM -> ProximityBand.NEAR
            else -> ProximityBand.FAR
        }
        val normalized = ((smoothed - MIN_STRENGTH_DBM) / (MAX_STRENGTH_DBM - MIN_STRENGTH_DBM))
            .coerceIn(0f, 1f)
        return ProximityEstimate(
            band = band,
            smoothedDbm = smoothed,
            normalizedStrength = normalized
        )
    }

    companion object {
        const val DEFAULT_ALPHA: Float = 0.25f
        private const val IMMEDIATE_THRESHOLD_DBM: Float = -55f
        private const val NEAR_THRESHOLD_DBM: Float = -72f
        private const val MIN_STRENGTH_DBM: Float = -95f
        private const val MAX_STRENGTH_DBM: Float = -40f
        private const val MIN_VALID_RSSI_DBM: Int = -127
        private const val MAX_VALID_RSSI_DBM: Int = 0

        val UNKNOWN_ESTIMATE = ProximityEstimate(
            band = ProximityBand.UNKNOWN,
            smoothedDbm = null,
            normalizedStrength = 0f
        )
    }
}
