package com.rxscale.patient.chat

import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.rxscale.patient.core.RxColors
import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleConfiguration
import com.rxscale.patient.core.RxTheme
import com.rxscale.patient.ui.RxResolvedColors
import com.rxscale.patient.ui.RxScaleTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The SDK's screens take light or dark mode from the host's colour scheme, not from the system. */
@RunWith(RobolectricTestRunner::class)
class ThemeModeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val theme = RxTheme(
        colors = RxColors(primary = 0xFF0B5FFF.toInt(), background = 0xFFF4F7FB.toInt()),
        darkColors = RxColors(primary = 0xFF8AB4FF.toInt(), background = 0xFF0E1726.toInt()),
    )

    private fun resolvedIn(host: ColorScheme): RxResolvedColors {
        val rx = RxScale(
            RuntimeEnvironment.getApplication(),
            RxScaleConfiguration(environment = RxEnvironment.custom("https://api.example.com"), theme = theme),
        )
        var seen: RxResolvedColors? = null
        compose.setContent {
            MaterialTheme(colorScheme = host) {
                RxScaleTheme(rx) {
                    seen = RxScaleTheme.colors
                }
            }
        }
        compose.waitForIdle()
        return checkNotNull(seen)
    }

    @Test
    @Config(qualifiers = "night")
    fun lightHostOnADarkSystemStaysLight() {
        val colors = resolvedIn(lightColorScheme(onSurface = Color(0xFF1C1B1F)))
        assertEquals("the light background of the app's theme", Color(0xFFF4F7FB), colors.background)
        assertEquals("the light host's text colour", Color(0xFF1C1B1F), colors.text)
    }

    @Test
    @Config(qualifiers = "notnight")
    fun darkHostOnALightSystemIsDark() {
        val colors = resolvedIn(darkColorScheme(onSurface = Color(0xFFE6E1E5)))
        assertEquals("the dark background of the app's theme", Color(0xFF0E1726), colors.background)
        assertEquals("the dark host's text colour", Color(0xFFE6E1E5), colors.text)
    }
}
