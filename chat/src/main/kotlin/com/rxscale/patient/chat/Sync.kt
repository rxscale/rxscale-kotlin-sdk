package com.rxscale.patient.chat

import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.awaitForeground
import com.rxscale.patient.core.isPassing
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** How many messages one read asks for: the latest window, or the next page after a sequence number. */
internal const val PAGE_SIZE: Int = 100

/** At most this many pages are read in a row to catch up with the newest message. */
internal const val MAX_CATCH_UP_READS: Int = 10

/** What the message sync sees, in order. */
internal sealed interface SyncEvent {
    /** The app came to the foreground ([inForeground]) or went to the background; the first event says which. */
    data class Foreground(val inForeground: Boolean) : SyncEvent

    /** The latest [PAGE_SIZE] messages, oldest first. */
    data class Window(val messages: List<ChatMessage>) : SyncEvent

    /** Messages after the newest one read before, oldest first. */
    data class After(val messages: List<ChatMessage>) : SyncEvent

    /** A read failed with an error that can pass ([isPassing]); the next read follows after [backoff]. */
    data class Failed(val error: RxError) : SyncEvent
}

/**
 * Keeps a conversation's messages up to date while the app is in the foreground.
 *
 * - It reads the latest window ([readWindow]) at once, and again every [ChatTimings.resync], so a
 *   message deleted meanwhile arrives as its placeholder.
 * - In between, every [ChatTimings.poll], it reads the messages after the newest one read so far
 *   ([newest], [readAfter]), page after page while a page is full.
 * - When a window starts after the newest message read before, the pages in between are read too.
 * - In the background it reads nothing; back in the foreground it reads at once. A [wakes] signal
 *   also reads at once.
 * - A failure that can pass is reported. After failures in a row, the next read waits
 *   [ChatTimings.poll], then twice as long after each further failure, at most
 *   [ChatTimings.maxBackoff]. A read that works, the return to the foreground and a wake go back to
 *   [ChatTimings.poll]. Any other failure ends the flow with that error.
 *
 * The intervals are counted on [timeSource], which in the app goes on while the device sleeps.
 */
internal fun sync(
    foreground: Flow<Boolean>,
    wakes: Flow<Unit>,
    timeSource: TimeSource,
    timings: ChatTimings,
    newest: () -> Long?,
    readWindow: suspend () -> List<ChatMessage>,
    readAfter: suspend (after: Long) -> List<ChatMessage>,
): Flow<SyncEvent> = flow {
    /** Reads the pages after [from] until one is not full, or one reaches [until]. */
    suspend fun catchUp(from: Long, until: Long?) {
        var after = from
        repeat(MAX_CATCH_UP_READS) {
            val page = readAfter(after)
            emit(SyncEvent.After(page))
            val last = page.lastOrNull()?.sequenceNumber ?: return
            if (page.size < PAGE_SIZE || until != null && last >= until - 1) {
                return
            }
            after = last
        }
    }

    var reported: Boolean? = null
    var lastRead: TimeMark? = null
    var lastWindow: TimeMark? = null
    var readNow = true
    var failures = 0
    while (true) {
        val inForeground = foreground.first()
        if (inForeground != reported) {
            reported = inForeground
            emit(SyncEvent.Foreground(inForeground))
        }
        if (!inForeground) {
            foreground.awaitForeground(true)
            readNow = true
            failures = 0
            continue
        }
        val wait = if (readNow || lastRead == null) {
            Duration.ZERO
        }
        else if (failures > 0) {
            // While reads fail, the window waits for the next read like any other.
            backoff(timings.poll, failures, timings.maxBackoff) - lastRead.elapsedNow()
        }
        else {
            val untilRead = timings.poll - lastRead.elapsedNow()
            val untilWindow = lastWindow?.let { timings.resync - it.elapsedNow() }?.takeIf { it.isPositive() } ?: untilRead
            minOf(untilRead, untilWindow)
        }
        if (wait.isPositive()) {
            // Until the next read is due, until the app goes to the background (false), or until a wake (true).
            val interrupted = withTimeoutOrNull(wait) {
                merge(foreground.filter { !it }.map { false }, wakes.map { true }).first()
            }
            if (interrupted == false) {
                continue
            }
            if (interrupted == true) {
                failures = 0
            }
        }
        readNow = false
        val before = newest()
        val windowDue = lastWindow == null || lastWindow.elapsedNow() >= timings.resync
        val mark = timeSource.markNow()
        lastRead = mark
        try {
            if (before == null || windowDue) {
                val window = readWindow()
                lastWindow = mark
                emit(SyncEvent.Window(window))
                val first = window.firstOrNull()?.sequenceNumber
                if (before != null && first != null && first > before + 1) {
                    catchUp(before, until = first)
                }
            }
            else {
                catchUp(before, until = null)
            }
            failures = 0
        }
        catch (error: RxError) {
            if (!error.isPassing) {
                throw error
            }
            failures++
            emit(SyncEvent.Failed(error))
        }
    }
}

/**
 * The wait before the next try after [failures] failed tries in a row: [base] after none or one,
 * then twice as long after each further failure, at most [max].
 */
internal fun backoff(base: Duration, failures: Int, max: Duration): Duration {
    var wait = base.coerceAtMost(max)
    repeat((failures - 1).coerceIn(0, MAX_DOUBLINGS)) { wait = (wait * 2).coerceAtMost(max) }
    return wait
}

/** More doublings than any wait needs to reach its maximum; keeps [backoff] short after a long outage. */
private const val MAX_DOUBLINGS = 32

/** How long typingStatus waits at least after a failed read, and between reads before the server said. */
internal val TYPING_FALLBACK_INTERVAL: Duration = 5.seconds

/** The server's `poll_interval_ms` is kept within this range: never a busy loop, never a stale indicator. */
internal val TYPING_INTERVAL_MIN: Duration = 1.seconds
internal val TYPING_INTERVAL_MAX: Duration = 30.seconds

/**
 * Whether the doctor is typing, read with [fetch] at once and then after the interval each answer
 * names, while [foreground] is `true`, and at once on return to the foreground. A failure that can
 * pass is skipped. After failures in a row, the next read waits the last interval but at least
 * [TYPING_FALLBACK_INTERVAL], then twice as long after each further failure, at most [maxBackoff];
 * a read that works and the return to the foreground end that. Any other failure ends the flow with
 * that error.
 */
internal fun typingPoll(foreground: Flow<Boolean>, maxBackoff: Duration, fetch: suspend () -> TypingWire): Flow<Boolean> = flow {
    var interval = TYPING_FALLBACK_INTERVAL
    var failures = 0
    while (true) {
        if (!foreground.first()) {
            foreground.awaitForeground(true)
            failures = 0
            continue
        }
        try {
            val status = fetch()
            interval = status.pollIntervalMs.milliseconds.coerceIn(TYPING_INTERVAL_MIN, TYPING_INTERVAL_MAX)
            failures = 0
            emit(status.typing)
        }
        catch (error: RxError) {
            if (!error.isPassing) {
                throw error
            }
            failures++
        }
        val wait = if (failures == 0) interval else backoff(maxOf(interval, TYPING_FALLBACK_INTERVAL), failures, maxBackoff)
        withTimeoutOrNull(wait) { foreground.awaitForeground(false) }
    }
}

/**
 * Waits until a chat that could not be loaded starts over by itself, after [failures] failures in a
 * row: [backoff] from [ChatTimings.poll] to [ChatTimings.maxBackoff] while the app is in the
 * foreground, and at once when the app comes back to the foreground. Time in the background does
 * not count. Returns `true` when it ends on the return to the foreground, so the count starts again.
 */
internal suspend fun awaitRestart(foreground: Flow<Boolean>, timings: ChatTimings, failures: Int): Boolean {
    if (!foreground.first()) {
        foreground.awaitForeground(true)
        return true
    }
    withTimeoutOrNull(backoff(timings.poll, failures, timings.maxBackoff)) { foreground.awaitForeground(false) } ?: return false
    foreground.awaitForeground(true)
    return true
}
