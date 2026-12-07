package com.fenix.apods.ui.components

import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.EarPlacement
import com.fenix.apods.protocol.model.PodComponent
import org.junit.Assert.assertEquals
import org.junit.Test

class BudBadgeTest {

    private fun reading(level: Int, status: ChargeStatus) =
        BatteryReading(PodComponent.LEFT, level, status, DataSource.AACP, 0L)

    @Test
    fun heldBudSaysWhereItIsHeld() {
        assertEquals("Held at 80%", budBadge(reading(80, ChargeStatus.HELD), EarPlacement.IN_CASE))
    }

    @Test
    fun otherwiseTheBadgeIsThePlacement() {
        assertEquals("In Case", budBadge(reading(81, ChargeStatus.CHARGING), EarPlacement.IN_CASE))
        assertEquals("In Ear", budBadge(null, EarPlacement.IN_EAR))
    }
}
