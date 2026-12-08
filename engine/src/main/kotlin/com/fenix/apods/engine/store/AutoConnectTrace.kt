package com.fenix.apods.engine.store

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One line of [AutoConnectTrace]: when it happened (elapsed realtime) and what was decided. */
data class AutoConnectTraceEntry(
    val elapsedMs: Long,
    val wallClockMs: Long,
    val message: String
)

/**
 * The last [capacity] lid-open and auto-connect decisions, kept in memory so the Diagnostics copy
 * can say why the AirPods did or did not connect, on a phone with no adb attached.
 */
class AutoConnectTrace(
    private val clock: MonotonicClock,
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val capacity: Int = DEFAULT_CAPACITY,
    private val logcat: (String) -> Unit = {}
) {
    private val lock = Any()
    private val buffer = ArrayDeque<AutoConnectTraceEntry>()
    private val _entries = MutableStateFlow<List<AutoConnectTraceEntry>>(emptyList())
    val entries: StateFlow<List<AutoConnectTraceEntry>> = _entries.asStateFlow()

    fun record(message: String) {
        val entry = AutoConnectTraceEntry(
            elapsedMs = clock.elapsedRealtimeMs(),
            wallClockMs = wallClockMs(),
            message = message
        )
        synchronized(lock) {
            buffer.addLast(entry)
            while (buffer.size > capacity) {
                buffer.removeFirst()
            }
            _entries.value = buffer.toList()
        }
        runCatching { logcat(message) }
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 800
    }
}
