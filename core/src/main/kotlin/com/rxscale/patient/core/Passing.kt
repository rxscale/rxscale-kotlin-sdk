package com.rxscale.patient.core

/**
 * Whether a failed read may work the next time, for reads whose inputs cannot be wrong: no
 * connection, a timeout, too many requests, the server's own failure, and the API's fixed
 * `400 {"error": "Bad request"}`, which it answers for some failures of its own. Any other
 * [RxError.Validation] does not pass. Nor does an answer the SDK cannot read ([RxError.Server] with
 * a `2xx` status): the next read would bring the same.
 *
 * @suppress
 */
@RxScaleInternalApi
public val RxError.isPassing: Boolean
    get() = when (this) {
        is RxError.Network, is RxError.Timeout, is RxError.RateLimited -> true
        is RxError.Server -> status !in 200..299
        is RxError.Validation -> fields.isEmpty() && messages == listOf("Bad request")
        else -> false
    }
