package com.rxscale.patient.core

/**
 * Everything [RxScale] needs. Only [environment] has to be set for a start; each feature names
 * the provider it needs.
 *
 * @property bookingTokenProvider returns a booking token for the signed-in patient. Your backend
 *   signs it; the SDK never holds a signing secret. The SDK caches the token in memory and asks
 *   again shortly before it expires. When it throws an exception, the SDK call that needed the
 *   token fails with [RxError.TokenProvider].
 * @property chatTokenProvider returns a chat invite token for the given conversation uid.
 * @property storefront the storefront the patient orders from.
 * @property theme colours, logo and font of the SDK's screens.
 * @property logger receives the SDK's events. Events carry names and status codes only, never
 *   request or response bodies, names or answers.
 */
public data class RxScaleConfiguration(
    public val environment: RxEnvironment = RxEnvironment.Production,
    public val bookingTokenProvider: (suspend () -> String)? = null,
    public val chatTokenProvider: (suspend (conversationUid: String) -> String)? = null,
    public val storefront: RxStorefrontAddress? = null,
    public val theme: RxTheme = RxTheme(),
    public val logger: RxLogger? = null,
)

/**
 * A storefront: its [slug] and the [publishableKey] shown for it in the RxScale admin. The
 * publishable key identifies the storefront and may be shipped in an app.
 */
public data class RxStorefrontAddress(
    public val slug: String,
    public val publishableKey: String,
)
