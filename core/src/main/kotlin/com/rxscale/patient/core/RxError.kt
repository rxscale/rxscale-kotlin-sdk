package com.rxscale.patient.core

import kotlin.time.Duration

/** Every failure of an SDK call. */
public sealed class RxError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /**
     * The request did not reach the server or the connection broke. The SDK's message names the
     * method and the route of the request with placeholders for its values, such as
     * `POST /v1/scheduling/appointments/{uid}/join`, never the values or the query string.
     */
    public class Network internal constructor(cause: Throwable, request: String?) :
        RxError(if (request == null) "The network request failed" else "The network request failed: $request", cause) {
        public constructor(cause: Throwable) : this(cause, null)
    }

    /** The server did not answer in time. */
    public class Timeout(cause: Throwable? = null) : RxError("The request timed out", cause)

    /** Too many requests; try again after [retryAfter] when the server named it. */
    public class RateLimited(public val retryAfter: Duration?) : RxError("Too many requests")

    /** The resource does not exist, or the token does not grant access to it. */
    public class NotFound : RxError("Not found")

    /**
     * The request was refused as invalid: [fields] maps a field (nested fields joined with dots)
     * to its messages, [messages] holds messages that belong to no field.
     */
    public class Validation(
        public val fields: Map<String, List<String>>,
        public val messages: List<String>,
    ) : RxError("The request is invalid")

    /** The request conflicts with the current state, for example a time slot already taken. */
    public class Conflict(override val message: String) : RxError(message)

    /** Payment is required before this request can succeed. */
    public class PaymentRequired : RxError("Payment required")

    /** The server failed with [status]. */
    public class Server(public val status: Int) : RxError("The server failed with status $status")

    /** The token was refused; [code] is the server's reason when it named one. */
    public class Unauthorized(public val code: String?) : RxError("Unauthorized")

    /**
     * The feature [feature] cannot be used: it is not enabled for the organisation, or it is not
     * available on this device or in this app.
     */
    public class FeatureUnavailable(public val feature: String) : RxError("Feature not available: $feature")

    /**
     * The request needs a token and your token provider, for example
     * [RxScaleConfiguration.bookingTokenProvider], did not give a usable one: it threw an
     * exception, which is [cause] as thrown, or it returned a token that an HTTP header cannot
     * carry (a line break or another control or non-ASCII character). The request was not sent
     * with that token, and this error never contains a token your provider returned. A
     * [java.lang.Error] the provider throws is not caught.
     */
    public class TokenProvider(cause: Throwable) : RxError("The token provider failed", cause)
}
