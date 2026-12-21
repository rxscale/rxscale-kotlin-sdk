package com.rxscale.patient.scheduling

import com.rxscale.patient.core.RxError
import java.time.Instant

/**
 * Whether [now] is inside the join window of [appointment]: from 10 minutes before its start
 * until 60 minutes after its end, both included, the window the server applies. Use it to enable
 * a join button or show a countdown.
 *
 * It checks the time only, not the appointment's status: inside the window it is `true` also for
 * an appointment that was cancelled (`rebook` cancels the old one), and [SchedulingClient.join]
 * then fails with [RxError.NotFound].
 */
public fun canJoin(appointment: Appointment, now: Instant = Instant.now()): Boolean {
    val start = appointment.start.epochSecond
    val end = appointment.end?.epochSecond ?: (start + (appointment.estimatedDurationMinutes ?: 0) * 60L)
    val at = now.epochSecond
    return at >= start - JOIN_OPENS_BEFORE_START_SECONDS && at <= end + JOIN_CLOSES_AFTER_END_SECONDS
}

/** `true` when [SchedulingClient.join] failed because the appointment is outside its join window. */
public val RxError.isOutsideJoinWindow: Boolean
    get() = this is RxError.Validation && OUTSIDE_JOIN_WINDOW in messages

private const val JOIN_OPENS_BEFORE_START_SECONDS = 600L
private const val JOIN_CLOSES_AFTER_END_SECONDS = 3600L
private const val OUTSIDE_JOIN_WINDOW = "Appointment is outside the join window"
