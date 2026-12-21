package com.rxscale.patient.video.waitingroom

import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.isPassing
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * How often the status is read while the app is in the foreground. Each read is also the entry's
 * heartbeat: the server stops offering an entry to doctors 120 s after its last one.
 */
internal val POLL_INTERVAL: Duration = 15.seconds

/** What the status polling sees, in order. */
internal sealed interface PollEvent {
    /** The app came to the foreground ([inForeground]) or went to the background; the first event says which. */
    data class Foreground(val inForeground: Boolean) : PollEvent

    data class Status(val status: WaitingRoomStatus) : PollEvent

    /**
     * A read failed with an error that can pass: one of the reads' rule ([isPassing]), or an answer
     * the SDK cannot read ([RxError.Server] with a `2xx` status). The next read follows after the
     * interval.
     */
    data class Failed(val error: RxError) : PollEvent
}

/**
 * Reads the status with [fetch] at once (after [interval] when [readAtOnce] is `false`) and then
 * every [interval] while [foreground] is `true`, and not at all while it is `false`. Back in the foreground it reads at once when [interval] has
 * passed since the last read, else when it has. It ends after a final status. A failure that can
 * pass is reported and the next read follows after [interval]; any other failure ends the flow
 * with that error.
 */
internal fun poll(
    foreground: Flow<Boolean>,
    interval: Duration,
    timeSource: TimeSource,
    readAtOnce: Boolean = true,
    fetch: suspend () -> WaitingRoomStatus,
): Flow<PollEvent> = flow {
    var reported: Boolean? = null
    var lastRead: TimeMark? = if (readAtOnce) null else timeSource.markNow()
    while (true) {
        val inForeground = foreground.first()
        if (inForeground != reported) {
            reported = inForeground
            emit(PollEvent.Foreground(inForeground))
        }
        if (!inForeground) {
            foreground.first { it }
            continue
        }
        val wait = lastRead?.let { interval - it.elapsedNow() }
        if (wait != null && wait.isPositive()) {
            // Until the next read is due, or until the app goes to the background.
            val backgrounded = withTimeoutOrNull(wait) { foreground.first { !it } } != null
            if (backgrounded) {
                continue
            }
        }
        lastRead = timeSource.markNow()
        val status = try {
            fetch()
        }
        catch (error: RxError) {
            // The reads' rule, and an answer the SDK cannot read too: the API answered that read,
            // so the entry keeps its place, and the wait goes on.
            if (!error.isPassing && error !is RxError.Server) {
                throw error
            }
            emit(PollEvent.Failed(error))
            continue
        }
        emit(PollEvent.Status(status))
        if (status.isFinal) {
            return@flow
        }
    }
}
