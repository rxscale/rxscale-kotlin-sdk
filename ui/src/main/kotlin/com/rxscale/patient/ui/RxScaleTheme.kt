package com.rxscale.patient.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.rxscale.patient.core.RxFont
import com.rxscale.patient.core.RxLogo
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleInternalApi

private val LocalRxColors = staticCompositionLocalOf<RxResolvedColors> {
    error("RxScaleTheme.colors is only available inside RxScaleTheme { }")
}
private val LocalRxLogo = staticCompositionLocalOf<RxLogo?> { null }

/**
 * What the SDK's screens read inside [RxScaleTheme].
 *
 * @suppress
 */
@RxScaleInternalApi
public object RxScaleTheme {
    public val colors: RxResolvedColors
        @Composable @ReadOnlyComposable
        get() = LocalRxColors.current

    public val logo: RxLogo?
        @Composable @ReadOnlyComposable
        get() = LocalRxLogo.current
}

/**
 * Applies the app's [com.rxscale.patient.core.RxTheme] on top of the surrounding [MaterialTheme]:
 * unset colours and the font fall back to the host theme, and [content] sees the result both in
 * [RxScaleTheme] and in [MaterialTheme]. Dark mode follows the host's colour scheme, not the
 * system setting, so the SDK's colours and the host's never mix light and dark. In a debuggable app, text/background pairs below 4.5:1
 * contrast are reported to the configured logger when at least one of their colours comes from the
 * app's theme; the host's colours never warn.
 *
 * @suppress
 */
@RxScaleInternalApi
@Composable
public fun RxScaleTheme(
    rx: RxScale,
    darkTheme: Boolean = isDarkScheme(MaterialTheme.colorScheme),
    content: @Composable () -> Unit,
) {
    val theme = rx.configuration.theme
    val host = MaterialTheme.colorScheme
    val resolution = remember(theme, host, darkTheme) { resolveTheme(theme, host, darkTheme) }
    val colors = resolution.colors
    val debuggable = LocalContext.current.isDebuggable()
    LaunchedEffect(resolution, debuggable) {
        warnOnLowContrast(resolution, debuggable, rx.configuration.logger)
    }
    val hostTypography = MaterialTheme.typography
    val typography = remember(theme.font, hostTypography) {
        theme.font?.let { hostTypography.withFontFamily(it.toFontFamily()) } ?: hostTypography
    }
    MaterialTheme(
        colorScheme = host.copy(
            primary = colors.primary,
            onPrimary = colors.onPrimary,
            background = colors.background,
            onBackground = colors.text,
            surface = colors.surface,
            onSurface = colors.text,
            onSurfaceVariant = colors.textSecondary,
            outline = colors.border,
            error = colors.error,
        ),
        typography = typography,
    ) {
        CompositionLocalProvider(LocalRxColors provides colors, LocalRxLogo provides theme.logo) {
            content()
        }
    }
}

private fun Context.isDebuggable(): Boolean = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

private fun RxFont.toFontFamily(): FontFamily = FontFamily(
    Font(regular, FontWeight.Normal),
    Font(medium, FontWeight.Medium),
    Font(bold, FontWeight.Bold),
)

private fun Typography.withFontFamily(family: FontFamily): Typography = Typography(
    displayLarge = displayLarge.copy(fontFamily = family),
    displayMedium = displayMedium.copy(fontFamily = family),
    displaySmall = displaySmall.copy(fontFamily = family),
    headlineLarge = headlineLarge.copy(fontFamily = family),
    headlineMedium = headlineMedium.copy(fontFamily = family),
    headlineSmall = headlineSmall.copy(fontFamily = family),
    titleLarge = titleLarge.copy(fontFamily = family),
    titleMedium = titleMedium.copy(fontFamily = family),
    titleSmall = titleSmall.copy(fontFamily = family),
    bodyLarge = bodyLarge.copy(fontFamily = family),
    bodyMedium = bodyMedium.copy(fontFamily = family),
    bodySmall = bodySmall.copy(fontFamily = family),
    labelLarge = labelLarge.copy(fontFamily = family),
    labelMedium = labelMedium.copy(fontFamily = family),
    labelSmall = labelSmall.copy(fontFamily = family),
)
