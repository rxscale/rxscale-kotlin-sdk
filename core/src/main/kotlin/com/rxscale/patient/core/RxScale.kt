package com.rxscale.patient.core

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.reflect.KClass

/**
 * The entry point of the SDK. Create one instance per signed-in patient and drop it when the
 * patient signs out: the tokens and sessions it fetched for that patient live in the instance, so
 * the next patient on the device must not use it. The SDK has no sign-out call.
 *
 * @param context any context; the SDK keeps only the application context.
 */
public class RxScale(context: Context, public val configuration: RxScaleConfiguration) {
    /**
     * The application context.
     *
     * @suppress
     */
    @RxScaleInternalApi
    public val applicationContext: Context = context.applicationContext

    /**
     * @suppress
     */
    @RxScaleInternalApi
    public val http: RxHttpClient = RxHttpClient(
        baseUrl = configuration.environment.baseUrl.toHttpUrl(),
        okHttp = RxHttpClient.defaultOkHttp(),
        sdkVersion = sdkVersion,
        clientInfo = AndroidClientInfo(applicationContext),
        logger = configuration.logger,
    )

    /**
     * The booking token of [RxScaleConfiguration.bookingTokenProvider]; `null` without one.
     *
     * @suppress
     */
    @RxScaleInternalApi
    public val bookingAuth: RxAuth? = configuration.bookingTokenProvider?.let {
        RxAuth.Token(headerName = BOOKING_TOKEN_HEADER, scheme = null, tokens = RxTokenCache(it))
    }

    /**
     * Completes the join tokens of every module into a [JoinPayload].
     *
     * @suppress
     */
    @RxScaleInternalApi
    public val joinPayloads: RxJoinPayloads = RxJoinPayloads(http, configuration.logger)

    private val clients = ClientRegistry()

    /**
     * The one client of [type] for this instance, created by [create] on first use.
     *
     * @suppress
     */
    @RxScaleInternalApi
    public fun <T : Any> client(type: KClass<T>, create: (RxScale) -> T): T = clients.get(type) { create(this) }

    public companion object {
        /** The version of the SDK, e.g. `0.1.0`. */
        public val sdkVersion: String = BuildConfig.SDK_VERSION

        internal const val BOOKING_TOKEN_HEADER: String = "X-RxScale-Booking-Token"
    }
}
