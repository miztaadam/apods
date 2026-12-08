package com.fenix.apods.ui.screens

import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.AutoConnectTraceEntry
import java.time.ZoneOffset
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsDumpTest {

    @Test
    fun copyIncludesTheLidAndAutoConnectTraceWithTimes() {
        val dump = buildDiagnosticsDump(
            snapshot = ApodsSnapshot(),
            packets = emptyList(),
            autoConnectTrace = listOf(
                AutoConnectTraceEntry(elapsedMs = 1L, wallClockMs = 3_723_004L, message = "Lid open -> connecting"),
                AutoConnectTraceEntry(elapsedMs = 2L, wallClockMs = 3_724_000L, message = "Phase -> READY")
            ),
            zone = ZoneOffset.UTC
        )

        assertTrue(dump, dump.contains("--- Lid & auto-connect (2, oldest first) ---"))
        assertTrue(dump, dump.contains("01:02:03.004 Lid open -> connecting\n01:02:04.000 Phase -> READY"))
        assertTrue(dump, dump.contains("Lid=closed HandoffHold=false"))
    }
}
