package com.rxscale.patient.core

import kotlinx.serialization.json.Json

/**
 * The JSON settings every SDK module decodes API responses with.
 *
 * @suppress
 */
@RxScaleInternalApi
public val RxJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}
