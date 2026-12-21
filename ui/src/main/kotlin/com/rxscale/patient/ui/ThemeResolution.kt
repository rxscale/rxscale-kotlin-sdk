package com.rxscale.patient.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.rxscale.patient.core.RxColors
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogLevel
import com.rxscale.patient.core.RxLogger
import com.rxscale.patient.core.RxTheme
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Material 3 has no success colour; these are the SDK's own. */
internal val SUCCESS_LIGHT = Color(0xFF2E7D32)
internal val SUCCESS_DARK = Color(0xFF81C995)

/** WCAG AA for normal text. */
internal const val MIN_TEXT_CONTRAST: Double = 4.5

/** Black and white, the only colours the SDK picks for text on a customer's `primary`. */
internal val ON_COLOR_BLACK = Color(0xFF000000)
internal val ON_COLOR_WHITE = Color(0xFFFFFFFF)

/** A colour token of [RxResolvedColors], named as in the contrast pairs. */
internal enum class ColorToken(val key: String) {
    PRIMARY("primary"),
    ON_PRIMARY("onPrimary"),
    BACKGROUND("background"),
    SURFACE("surface"),
    TEXT("text"),
    TEXT_SECONDARY("textSecondary"),
    BORDER("border"),
    ERROR("error"),
    SUCCESS("success"),
}

/**
 * Whether [scheme] is a dark scheme: its background is darker than mid-grey. The SDK's screens
 * take dark mode from the host's scheme, as the tokens the app's theme leaves unset come from it.
 */
internal fun isDarkScheme(scheme: ColorScheme): Boolean = scheme.background.luminance() < 0.5f

/** The resolved colours, and the tokens whose colour comes from the app's [RxTheme]. */
internal data class ThemeResolution(val colors: RxResolvedColors, val customTokens: Set<ColorToken>)

/**
 * Resolves [theme] for light or dark mode. A token the theme leaves unset comes from [host], the
 * app's Material colour scheme. Without dark colours, dark mode keeps the brand's `primary` and
 * `onPrimary` and takes everything else from [host]. An unset `onPrimary` on a `primary` from the
 * theme is black or white, whichever has the higher contrast with it; the host's `onPrimary` was
 * chosen for the host's `primary`.
 */
internal fun resolveTheme(theme: RxTheme, host: ColorScheme, darkTheme: Boolean): ThemeResolution {
    val set: RxColors? = if (darkTheme) theme.darkColors else theme.colors
    val brand: RxColors? = if (darkTheme && theme.darkColors == null) theme.colors else null
    val custom = mutableSetOf<ColorToken>()
    fun pick(token: ColorToken, value: Int?, fallback: Color): Color {
        if (value == null) {
            return fallback
        }
        custom += token
        return Color(value)
    }
    val themePrimary = set?.primary ?: brand?.primary
    val primary = pick(ColorToken.PRIMARY, themePrimary, host.primary)
    val themeOnPrimary = set?.onPrimary ?: brand?.onPrimary
    val onPrimary = when {
        themeOnPrimary != null -> pick(ColorToken.ON_PRIMARY, themeOnPrimary, host.onPrimary)
        themePrimary != null -> readableOn(primary)
        else -> host.onPrimary
    }
    val colors = RxResolvedColors(
        primary = primary,
        onPrimary = onPrimary,
        background = pick(ColorToken.BACKGROUND, set?.background, host.background),
        surface = pick(ColorToken.SURFACE, set?.surface, host.surface),
        text = pick(ColorToken.TEXT, set?.text, host.onSurface),
        textSecondary = pick(ColorToken.TEXT_SECONDARY, set?.textSecondary, host.onSurfaceVariant),
        border = pick(ColorToken.BORDER, set?.border, host.outline),
        error = pick(ColorToken.ERROR, set?.error, host.error),
        success = pick(ColorToken.SUCCESS, set?.success, if (darkTheme) SUCCESS_DARK else SUCCESS_LIGHT),
    )
    return ThemeResolution(colors, custom.toSet())
}

/** The colours of [resolveTheme]. */
internal fun resolveColors(theme: RxTheme, host: ColorScheme, darkTheme: Boolean): RxResolvedColors =
    resolveTheme(theme, host, darkTheme).colors

/** Black or white, whichever has the higher contrast on [background]. */
internal fun readableOn(background: Color): Color {
    val behind = background.toArgb()
    val black = contrastRatio(ON_COLOR_BLACK.toArgb(), behind)
    val white = contrastRatio(ON_COLOR_WHITE.toArgb(), behind)
    return if (black > white) ON_COLOR_BLACK else ON_COLOR_WHITE
}

internal fun RxResolvedColors.color(token: ColorToken): Color = when (token) {
    ColorToken.PRIMARY -> primary
    ColorToken.ON_PRIMARY -> onPrimary
    ColorToken.BACKGROUND -> background
    ColorToken.SURFACE -> surface
    ColorToken.TEXT -> text
    ColorToken.TEXT_SECONDARY -> textSecondary
    ColorToken.BORDER -> border
    ColorToken.ERROR -> error
    ColorToken.SUCCESS -> success
}

/** A text colour on a background colour whose WCAG contrast ratio is below 4.5:1. */
internal data class LowContrast(val pair: String, val ratio: Double)

/** The text/background pairs the SDK's screens draw, as (text token, background token). */
internal val TEXT_PAIRS: List<Pair<ColorToken, ColorToken>> = listOf(
    ColorToken.TEXT to ColorToken.BACKGROUND,
    ColorToken.TEXT to ColorToken.SURFACE,
    ColorToken.TEXT_SECONDARY to ColorToken.BACKGROUND,
    ColorToken.TEXT_SECONDARY to ColorToken.SURFACE,
    ColorToken.ON_PRIMARY to ColorToken.PRIMARY,
    ColorToken.ERROR to ColorToken.BACKGROUND,
)

/**
 * The pairs below 4.5:1, as `"<text token>/<background token>"`. Only pairs with at least one
 * colour from the app's theme are measured: the host's and the SDK's own colours never warn.
 */
internal fun lowContrastPairs(resolution: ThemeResolution): List<LowContrast> =
    TEXT_PAIRS
        .filter { (text, background) -> text in resolution.customTokens || background in resolution.customTokens }
        .mapNotNull { (text, background) ->
            val ratio = contrastRatio(resolution.colors.color(text).toArgb(), resolution.colors.color(background).toArgb())
            if (ratio < MIN_TEXT_CONTRAST) LowContrast("${text.key}/${background.key}", ratio) else null
        }

/**
 * Logs one `theme_low_contrast` warning per pair of [lowContrastPairs], with the pair and its
 * ratio, only when the app is debuggable.
 */
internal fun warnOnLowContrast(resolution: ThemeResolution, debuggable: Boolean, logger: RxLogger?) {
    if (!debuggable || logger == null) {
        return
    }
    for (finding in lowContrastPairs(resolution)) {
        val ratio = String.format(Locale.ROOT, "%.2f", finding.ratio)
        logger.log(RxLogEvent("theme_low_contrast", RxLogLevel.WARNING, mapOf("pair" to finding.pair, "ratio" to ratio)))
    }
}

/**
 * WCAG 2 contrast ratio of [foreground] drawn over [background] (ARGB ints). A translucent
 * foreground is blended over the background first; the background is taken as opaque.
 */
internal fun contrastRatio(foreground: Int, background: Int): Double {
    val alpha = (foreground ushr 24 and 0xFF) / 255.0
    fun channel(shift: Int): Double {
        val front = (foreground ushr shift and 0xFF) / 255.0
        val back = (background ushr shift and 0xFF) / 255.0
        return front * alpha + back * (1 - alpha)
    }
    val text = relativeLuminance(channel(16), channel(8), channel(0))
    val behind = relativeLuminance(
        (background ushr 16 and 0xFF) / 255.0,
        (background ushr 8 and 0xFF) / 255.0,
        (background and 0xFF) / 255.0,
    )
    return (max(text, behind) + 0.05) / (min(text, behind) + 0.05)
}

private fun relativeLuminance(red: Double, green: Double, blue: Double): Double {
    fun linear(value: Double) = if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
    return 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)
}
