package com.rxscale.patient.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.rxscale.patient.core.RxScaleInternalApi

/**
 * The colours the SDK's screens draw with: the app's [com.rxscale.patient.core.RxTheme] resolved against its Material theme.
 *
 * @suppress
 */
@RxScaleInternalApi
@Immutable
public data class RxResolvedColors(
    public val primary: Color,
    public val onPrimary: Color,
    public val background: Color,
    public val surface: Color,
    public val text: Color,
    public val textSecondary: Color,
    public val border: Color,
    public val error: Color,
    public val success: Color,
)
