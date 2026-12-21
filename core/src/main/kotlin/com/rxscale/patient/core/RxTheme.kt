package com.rxscale.patient.core

import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.annotation.FontRes

/**
 * Colours, logo and font of the SDK's screens. Everything is optional: what is not set comes
 * from your app's Material theme.
 *
 * @property colors colours in light mode, and in dark mode when [darkColors] is not set. In
 *   that case dark mode keeps [RxColors.primary] and [RxColors.onPrimary] and takes the other
 *   colours from your app's dark theme.
 * @property darkColors colours in dark mode.
 */
public data class RxTheme(
    public val colors: RxColors? = null,
    public val darkColors: RxColors? = null,
    public val logo: RxLogo? = null,
    public val font: RxFont? = null,
)

/**
 * Colour tokens as ARGB colour ints. Only [primary] is required. An unset [onPrimary] is black or
 * white, whichever has the higher contrast with [primary]; every other token left `null` comes
 * from your app's Material theme.
 *
 * In debug builds the SDK logs a `theme_low_contrast` event when a text colour has less than
 * 4.5:1 contrast with the colour behind it and at least one of the two is set here.
 */
public data class RxColors(
    @param:ColorInt public val primary: Int,
    @param:ColorInt public val onPrimary: Int? = null,
    @param:ColorInt public val background: Int? = null,
    @param:ColorInt public val surface: Int? = null,
    @param:ColorInt public val text: Int? = null,
    @param:ColorInt public val textSecondary: Int? = null,
    @param:ColorInt public val border: Int? = null,
    @param:ColorInt public val error: Int? = null,
    @param:ColorInt public val success: Int? = null,
)

/** Your logo as a drawable resource, with the description screen readers announce. */
public data class RxLogo(
    @param:DrawableRes public val drawableRes: Int,
    public val contentDescription: String,
)

/** One font family in three weights, as font resources your app bundles. */
public data class RxFont(
    @param:FontRes public val regular: Int,
    @param:FontRes public val medium: Int,
    @param:FontRes public val bold: Int,
)
