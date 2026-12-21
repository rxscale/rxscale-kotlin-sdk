package com.rxscale.patient.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.rxscale.patient.core.RxColors
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogLevel
import com.rxscale.patient.core.RxTheme
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeTest {
    private val host = lightColorScheme(
        primary = Color(0xFF6200EE),
        onPrimary = Color(0xFFFFFFFF),
        background = Color(0xFFFAFAFA),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF1C1B1F),
        onSurfaceVariant = Color(0xFF49454F),
        outline = Color(0xFF79747E),
        error = Color(0xFFB3261E),
    )
    private val hostDark = darkColorScheme(
        primary = Color(0xFFD0BCFF),
        onPrimary = Color(0xFF381E72),
        background = Color(0xFF121212),
        surface = Color(0xFF1C1B1F),
        onSurface = Color(0xFFE6E1E5),
        onSurfaceVariant = Color(0xFFCAC4D0),
        outline = Color(0xFF938F99),
        error = Color(0xFFF2B8B5),
    )
    private val brand = 0xFF0B5FFF.toInt()

    @Test
    fun darkModeFollowsTheHostSchemeNotTheSystem() {
        assertEquals("a light host scheme is light", false, isDarkScheme(host))
        assertEquals("a dark host scheme is dark", true, isDarkScheme(hostDark))
        assertEquals("Material's own light scheme is light", false, isDarkScheme(lightColorScheme()))
        assertEquals("Material's own dark scheme is dark", true, isDarkScheme(darkColorScheme()))
    }

    @Test
    fun themeFallsBackToHostTheme() {
        val unset = resolveColors(RxTheme(), host, darkTheme = false)
        assertEquals(
            RxResolvedColors(
                primary = Color(0xFF6200EE),
                onPrimary = Color(0xFFFFFFFF),
                background = Color(0xFFFAFAFA),
                surface = Color(0xFFFFFFFF),
                text = Color(0xFF1C1B1F),
                textSecondary = Color(0xFF49454F),
                border = Color(0xFF79747E),
                error = Color(0xFFB3261E),
                success = Color(0xFF2E7D32),
            ),
            unset,
        )

        val partly = resolveColors(RxTheme(colors = RxColors(primary = brand, background = 0xFFF4F7FB.toInt())), host, darkTheme = false)
        assertEquals(Color(0xFF0B5FFF), partly.primary)
        assertEquals(Color(0xFFF4F7FB), partly.background)
        assertEquals("white reads better than black on the brand primary", Color(0xFFFFFFFF), partly.onPrimary)
        assertEquals(Color(0xFF1C1B1F), partly.text)

        val darkWithoutDarkSet = resolveColors(
            RxTheme(colors = RxColors(primary = brand, onPrimary = 0xFFFFFFFF.toInt(), background = 0xFFF4F7FB.toInt())),
            hostDark,
            darkTheme = true,
        )
        assertEquals("dark mode keeps the brand primary", Color(0xFF0B5FFF), darkWithoutDarkSet.primary)
        assertEquals(Color(0xFFFFFFFF), darkWithoutDarkSet.onPrimary)
        assertEquals("light surfaces stay out of dark mode", Color(0xFF121212), darkWithoutDarkSet.background)
        assertEquals(Color(0xFFE6E1E5), darkWithoutDarkSet.text)
        assertEquals(Color(0xFF81C995), darkWithoutDarkSet.success)

        val darkSet = resolveColors(
            RxTheme(colors = RxColors(primary = brand), darkColors = RxColors(primary = 0xFF8AB4FF.toInt(), surface = 0xFF0E1726.toInt())),
            hostDark,
            darkTheme = true,
        )
        assertEquals(Color(0xFF8AB4FF), darkSet.primary)
        assertEquals(Color(0xFF0E1726), darkSet.surface)
        assertEquals("black reads better than white on the light dark-mode primary", Color(0xFF000000), darkSet.onPrimary)
        assertEquals("unset dark tokens come from the dark host", Color(0xFF121212), darkSet.background)

        val lightIgnoresDarkSet = resolveColors(
            RxTheme(colors = RxColors(primary = brand), darkColors = RxColors(primary = 0xFF8AB4FF.toInt())),
            host,
            darkTheme = false,
        )
        assertEquals(Color(0xFF0B5FFF), lightIgnoresDarkSet.primary)
    }

    @Test
    fun picksBlackOrWhiteOnACustomerPrimary() {
        val amber = resolveColors(RxTheme(colors = RxColors(primary = 0xFFFFC107.toInt())), host, darkTheme = false)
        assertEquals(Color(0xFF000000), amber.onPrimary)
        val indigo = resolveColors(RxTheme(colors = RxColors(primary = 0xFF1A237E.toInt())), host, darkTheme = false)
        assertEquals(Color(0xFFFFFFFF), indigo.onPrimary)
        val indigoDark = resolveColors(RxTheme(colors = RxColors(primary = 0xFF1A237E.toInt())), hostDark, darkTheme = true)
        assertEquals("dark mode picks for the brand primary, not the dark host's", Color(0xFFFFFFFF), indigoDark.onPrimary)

        val chosen = resolveColors(
            RxTheme(colors = RxColors(primary = 0xFFFFC107.toInt(), onPrimary = 0xFF3E2723.toInt())),
            host,
            darkTheme = false,
        )
        assertEquals("a set onPrimary is kept", Color(0xFF3E2723), chosen.onPrimary)

        val lavenderHost = host.copy(onPrimary = Color(0xFFEADDFF))
        assertEquals(
            "without a theme primary the host's own pair stays",
            Color(0xFFEADDFF),
            resolveColors(RxTheme(), lavenderHost, darkTheme = false).onPrimary,
        )
        assertEquals(
            "a picked onPrimary is the SDK's choice, not the theme's",
            setOf(ColorToken.PRIMARY),
            resolveTheme(RxTheme(colors = RxColors(primary = 0xFFFFC107.toInt())), host, darkTheme = false).customTokens,
        )
    }

    @Test
    fun themelessResolutionNeverWarns() {
        val greyHost = host.copy(primary = Color(0xFFFFC107), onPrimary = Color(0xFFFFFFFF), onSurface = Color(0xFF8A8A8A))
        val themeless = resolveTheme(RxTheme(), greyHost, darkTheme = false)
        assertEquals(emptySet<ColorToken>(), themeless.customTokens)
        assertEquals("the host's own pairs never warn", emptyList<LowContrast>(), lowContrastPairs(themeless))
        val events = mutableListOf<RxLogEvent>()
        warnOnLowContrast(themeless, debuggable = true) { events += it }
        assertEquals(emptyList<RxLogEvent>(), events)

        val themed = resolveTheme(RxTheme(colors = RxColors(primary = brand, background = 0xFFFFFFFF.toInt())), greyHost, darkTheme = false)
        assertEquals("a host text on the theme's background is measured", listOf("text/background"), lowContrastPairs(themed).map { it.pair })
    }

    @Test
    fun warnsOnLowContrastInDebug() {
        val readable = resolveTheme(RxTheme(), host, darkTheme = false)
        val grey = resolveTheme(
            RxTheme(colors = RxColors(primary = brand, text = 0xFF8A8A8A.toInt(), background = 0xFFFFFFFF.toInt(), surface = 0xFFFFFFFF.toInt())),
            host,
            darkTheme = false,
        )

        assertEquals(emptyList<LowContrast>(), lowContrastPairs(readable))
        // #8A8A8A on white: relative luminance 0.2542, (1.0 + 0.05) / (0.2542 + 0.05) = 3.45
        assertEquals(listOf("text/background", "text/surface"), lowContrastPairs(grey).map { it.pair })
        assertEquals(3.452, lowContrastPairs(grey).first().ratio, 0.001)

        val debugEvents = mutableListOf<RxLogEvent>()
        warnOnLowContrast(grey, debuggable = true) { debugEvents += it }
        assertEquals(
            listOf(
                RxLogEvent("theme_low_contrast", RxLogLevel.WARNING, mapOf("pair" to "text/background", "ratio" to "3.45")),
                RxLogEvent("theme_low_contrast", RxLogLevel.WARNING, mapOf("pair" to "text/surface", "ratio" to "3.45")),
            ),
            debugEvents,
        )

        val releaseEvents = mutableListOf<RxLogEvent>()
        warnOnLowContrast(grey, debuggable = false) { releaseEvents += it }
        assertEquals("release builds stay silent", emptyList<RxLogEvent>(), releaseEvents)

        val readableEvents = mutableListOf<RxLogEvent>()
        warnOnLowContrast(readable, debuggable = true) { readableEvents += it }
        assertEquals(emptyList<RxLogEvent>(), readableEvents)

        warnOnLowContrast(grey, debuggable = true, logger = null)

        val whiteOnAmber = resolveTheme(
            RxTheme(colors = RxColors(primary = 0xFFFFC107.toInt(), onPrimary = 0xFFFFFFFF.toInt())),
            host,
            darkTheme = false,
        )
        val amberEvents = mutableListOf<RxLogEvent>()
        warnOnLowContrast(whiteOnAmber, debuggable = true) { amberEvents += it }
        assertEquals(
            "a pair the theme set still warns",
            listOf(RxLogEvent("theme_low_contrast", RxLogLevel.WARNING, mapOf("pair" to "onPrimary/primary", "ratio" to "1.63"))),
            amberEvents,
        )
    }

    @Test
    fun measuresWcagContrastRatios() {
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        assertEquals(21.0, contrastRatio(black, white), 0.001)
        assertEquals(21.0, contrastRatio(white, black), 0.001)
        assertEquals(1.0, contrastRatio(white, white), 0.001)
        // #767676 on white is the classic 4.54:1 grey
        assertEquals(4.54, contrastRatio(0xFF767676.toInt(), white), 0.01)
        // black at alpha 0x80 on white blends to grey 127 of 255 (4.00:1)
        assertEquals(4.004, contrastRatio(0x80000000.toInt(), white), 0.001)
    }
}
