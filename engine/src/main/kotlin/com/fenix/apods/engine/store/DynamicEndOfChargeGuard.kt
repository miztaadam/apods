package com.fenix.apods.engine.store

/**
 * Keeps the earbuds' Dynamic End of Charge (the 80% hold) the way the user set it in Apods.
 *
 * AirPods Pro 3 can switch the hold back on by themselves. When the earbuds report a value that
 * differs from the user's choice, [onReported] returns the value to send back. It does so at most
 * once per connection, so Apods never ping-pongs with another device that set it differently.
 */
class DynamicEndOfChargeGuard(wanted: Boolean?) {

    private val lock = Any()
    private var wanted: Boolean? = wanted
    private var reappliedThisConnection: Boolean = false

    /** The user's own choice from the Settings switch. */
    fun choose(enabled: Boolean) {
        synchronized(lock) {
            wanted = enabled
            reappliedThisConnection = false
        }
    }

    /** Returns the value to send back to the earbuds, or null to leave them alone. */
    fun onReported(enabled: Boolean): Boolean? = synchronized(lock) {
        val target = wanted ?: return@synchronized null
        if (enabled == target || reappliedThisConnection) return@synchronized null
        reappliedThisConnection = true
        target
    }

    fun onConnectionLost() {
        synchronized(lock) { reappliedThisConnection = false }
    }
}
