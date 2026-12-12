package io.github.ioannes78.voica.ui.theme

import androidx.compose.ui.graphics.Color
import io.github.ioannes78.voica.ui.ai.qaContrast
import io.github.ioannes78.voica.ui.ai.qaReadableForeground
import org.junit.Assert.*
import org.junit.Test

class OfflineQaThemeContractTest {
    @Test fun qaBubbleAndEvidenceRolesRemainReadableAcrossPresets() {
        for (preset in VoicaColorPreset.entries) {
            for (dark in listOf(false, true)) {
                for (tone in WenzhiPaperTone.entries) {
                    for (accent in listOf(VoicaThemeSettings.DEFAULT_CUSTOM_ACCENT, 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF808080.toInt())) {
                        val c = resolveVoicaColorScheme(preset, dark, tone, accent)
                        for ((fg,bg) in listOf(c.onPrimaryContainer to c.primaryContainer,
                            c.onSurface to c.surfaceContainerLow, c.primary to c.surfaceContainerLow)) {
                            val actual = qaReadableForeground(fg,bg)
                            assertTrue("$preset/$dark/$tone/$accent", qaContrast(actual,bg) >= 4.5f)
                            if (qaContrast(fg,bg) >= 4.5f) assertEquals(fg,actual)
                        }
                    }
                }
            }
        }
    }

    @Test fun fallbackDoesNotChangeReadableThemeColors() {
        assertEquals(Color.Black, qaReadableForeground(Color.Black, Color.White))
        assertEquals(Color.Black, qaReadableForeground(Color.White, Color.White))
        assertEquals(Color.White, qaReadableForeground(Color.Black, Color.Black))
    }
}
