package com.fenix.apods.engine.ble

/**
 * Records which Bluetooth addresses the AirPods' own adverts arrive from, to learn whether a
 * scan filter on their address would work. A static random address (top two bits 11) keeps until
 * the AirPods power-cycle; a resolvable private address (top bits 01) rotates every few minutes.
 * Addresses are tracked per kind, so adverts alternating between kinds are not counted as changes.
 */
class AdvertAddressTracker {

    enum class Kind(val label: String) {
        STATIC_RANDOM("static random"),
        ROTATING_PRIVATE("rotating private"),
        OTHER("public or non-resolvable")
    }

    private data class Seen(val address: String, val sinceMs: Long, val changes: Int)

    private val byKind = LinkedHashMap<Kind, Seen>()

    /** Returns a trace line when an address is first seen or changes for its kind, else null. */
    @Synchronized
    fun onOurAdvert(address: String, nowMs: Long): String? {
        val kind = kindOf(address)
        val previous = byKind[kind]
        if (previous?.address == address) return null
        val changes = if (previous == null) 0 else previous.changes + 1
        byKind[kind] = Seen(address, nowMs, changes)
        return if (previous == null) {
            "Your AirPods advertise from $address (${kind.label})"
        } else {
            "Your AirPods' ${kind.label} address changed: ${previous.address} -> $address " +
                "after ${(nowMs - previous.sinceMs) / 60_000} min (change $changes)"
        }
    }

    /** Short summary for the once-a-minute stats line, or null if nothing has been seen. */
    @Synchronized
    fun summary(nowMs: Long): String? {
        if (byKind.isEmpty()) return null
        return byKind.entries.joinToString("; ") { (kind, seen) ->
            "${kind.label} ${seen.address} for ${(nowMs - seen.sinceMs) / 60_000} min, ${seen.changes} changes"
        }
    }

    companion object {
        fun kindOf(address: String): Kind {
            val top = address.substringBefore(':').toIntOrNull(16) ?: return Kind.OTHER
            return when (top and 0xC0) {
                0xC0 -> Kind.STATIC_RANDOM
                0x40 -> Kind.ROTATING_PRIVATE
                else -> Kind.OTHER
            }
        }
    }
}
