package com.fenix.apods.ui.theme

import androidx.compose.ui.text.lerp
import org.junit.Assert.assertEquals
import org.junit.Test

class ApodsTypographyTest {

    @Test
    fun allTypographyPairsLerpCleanlyWithoutSpEmUnitMismatch() {
        val styles = listOf(
            ApodsTypography.displayLarge,
            ApodsTypography.displayMedium,
            ApodsTypography.displaySmall,
            ApodsTypography.headlineLarge,
            ApodsTypography.headlineMedium,
            ApodsTypography.headlineSmall,
            ApodsTypography.titleLarge,
            ApodsTypography.titleMedium,
            ApodsTypography.titleSmall,
            ApodsTypography.bodyLarge,
            ApodsTypography.bodyMedium,
            ApodsTypography.bodySmall,
            ApodsTypography.labelLarge,
            ApodsTypography.labelMedium,
            ApodsTypography.labelSmall,
            ApodsTypography.sectionLabel
        )

        for (start in styles) {
            for (end in styles) {
                val mid = lerp(start, end, 0.5f)
                assertEquals(start.letterSpacing.type, end.letterSpacing.type)
                assertEquals(start.fontSize.type, mid.fontSize.type)
            }
        }
    }
}
