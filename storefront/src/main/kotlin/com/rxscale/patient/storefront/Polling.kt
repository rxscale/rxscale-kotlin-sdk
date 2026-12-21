package com.rxscale.patient.storefront

import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.awaitForeground
import com.rxscale.patient.core.isPassing
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** How often the status is read in each state; tests shorten them. */
internal data class StatusTimings(
    /** While the payment is awaited: the patient comes back from paying any moment. */
    val awaitingPayment: Duration = 4.seconds,
    /** While the payment is awaited and the app has been in the foreground this long, the patient is not paying now. */
    val awaitingPaymentSlowAfter: Duration = 2.minutes,
    /** How often such a payment is read: the patient may still pay, but the API is not asked 900 times an hour. */
    val awaitingPaymentSlow: Duration = 30.seconds,
    /** Paid, on the way to a doctor: seconds to minutes. */
    val awaitingReview: Duration = 15.seconds,
    /** With a doctor, needing a person, or a state this SDK version does not know: hours. */
    val later: Duration = 60.seconds,
    val maxBackoff: Duration = 60.seconds,
)

/** One outcome of the status reads. */
internal sealed interface StatusPoll {
    /** A read that worked. */
    data class Read(val status: StorefrontRequestStatus) : StatusPoll

    /** A read that failed for a while (the connection, the server); the reads go on. */
    data class Failed(val error: RxError) : StatusPoll

    /** A read that failed for good (the tracking token is unknown, say); the reads end. */
    data class Ended(val error: RxError) : StatusPoll
}

/**
 * When the next read of a request in [status] follows; `null` for a request that is finished,
 * which is read again only when the app returns to the foreground.
 */
internal fun StatusTimings.interval(status: StorefrontStatus): Duration? = when (status) {
    StorefrontStatus.AWAITING_PAYMENT -> awaitingPayment
    StorefrontStatus.AWAITING_REVIEW -> awaitingReview
    StorefrontStatus.IN_REVIEW, StorefrontStatus.NEEDS_ATTENTION, StorefrontStatus.UNKNOWN -> later
    StorefrontStatus.PAYMENT_FAILED, StorefrontStatus.SIGNED, StorefrontStatus.DECLINED, StorefrontStatus.REFUNDED -> null
}

/**
 * The status reads of one request, only while the app is in the [foreground]: at once, and then
 * after each state's interval ([StatusTimings.interval]). A payment awaited for two minutes in the
 * foreground is read every 30 seconds instead of every 4; the next return to the foreground reads
 * every 4 seconds again, as the patient may come back from paying. Nothing is read in the
 * background; back in the foreground the status is read at once, also that of a finished request.
 * After a failed read the next one waits the state's interval, but at least 4 seconds, twice as
 * long after each further failure in a row, at most 60 seconds, and never less than a
 * [RxError.RateLimited]'s `retryAfter`; a read that works ends that. Only a failure that
 * passes ([isPassing]) is tried again: a status read's one input is the tracking token, which the
 * API answers with a `404` when it is wrong. Anything else ends the reads.
 */
internal fun pollStatus(
    read: suspend () -> StorefrontRequestStatus,
    foreground: Flow<Boolean>,
    timings: StatusTimings = StatusTimings(),
): Flow<StatusPoll> = flow {
    var interval: Duration? = timings.awaitingPayment
    var failures = 0
    // How long the payment has been awaited in the foreground since the app last came back to it,
    // counted over the waits after reads that said so; failed reads do not count.
    var awaited = Duration.ZERO
    var awaiting = false
    while (true) {
        foreground.awaitForeground(true)
        val wait = try {
            val status = read()
            emit(StatusPoll.Read(status))
            failures = 0
            awaiting = status.status == StorefrontStatus.AWAITING_PAYMENT
            if (!awaiting) {
                awaited = Duration.ZERO
            }
            interval = if (awaiting && awaited >= timings.awaitingPaymentSlowAfter) {
                timings.awaitingPaymentSlow
            }
            else {
                timings.interval(status.status)
            }
            interval
        }
        catch (error: RxError) {
            if (!error.isPassing) {
                emit(StatusPoll.Ended(error))
                return@flow
            }
            emit(StatusPoll.Failed(error))
            awaiting = false
            failures++
            val backoff = timings.awaitingPayment * (1 shl (failures - 1).coerceAtMost(MAX_DOUBLINGS))
            val retryAfter = (error as? RxError.RateLimited)?.retryAfter ?: Duration.ZERO
            maxOf(retryAfter, minOf(timings.maxBackoff, maxOf(interval ?: timings.awaitingPayment, backoff)))
        }
        if (wait == null) {
            // Finished: read again when the app comes back to the foreground.
            foreground.awaitForeground(false)
            awaited = Duration.ZERO
        }
        else {
            // The next read after the wait; leaving the foreground ends the wait, and the return reads at once.
            val left = withTimeoutOrNull(wait) { foreground.awaitForeground(false) }
            awaited = when {
                left != null -> Duration.ZERO
                awaiting -> awaited + wait
                else -> awaited
            }
        }
    }
}

/** More doublings than this pass the most any wait can be. */
private const val MAX_DOUBLINGS = 10
