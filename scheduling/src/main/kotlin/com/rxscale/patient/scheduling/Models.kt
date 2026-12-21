package com.rxscale.patient.scheduling

import java.time.Instant

/** A kind of appointment a shop offers, e.g. a 15-minute video consultation. */
public data class AppointmentType(
    public val uid: String,
    public val name: String,
    public val durationMinutes: Int,
)

/**
 * A slot search: free slots of [appointmentTypeUid] in [shopUid] that start between [from] and
 * [to]. The window may be at most 31 days long.
 *
 * @property doctorUid only this doctor's slots; all doctors when `null`.
 * @property timeZone the IANA time zone the server describes the slots in, e.g. `Europe/Berlin`.
 *   The server's default when `null`. It does not change [Slot.start] and [Slot.end].
 */
public data class SlotQuery(
    public val shopUid: String,
    public val appointmentTypeUid: String,
    public val from: Instant,
    public val to: Instant,
    public val doctorUid: String? = null,
    public val timeZone: String? = null,
)

/**
 * A free slot with one doctor.
 *
 * @property doctorName the doctor's display name, when the doctor has one.
 * @property timeZone the IANA time zone of the search that found the slot.
 */
public data class Slot(
    public val doctorUid: String,
    public val doctorName: String?,
    public val appointmentTypeUid: String,
    public val start: Instant,
    public val end: Instant,
    public val durationMinutes: Int,
    public val timeZone: String?,
)

/**
 * A slot reserved for the patient until [expiresAt]. [SchedulingClient.confirm] turns it into an
 * appointment.
 *
 * @property uid the hold's uid; it becomes the appointment's uid when confirmed.
 * @property ttlSeconds the seconds left until [expiresAt] when the server answered.
 * @property status `held`.
 * @property visitReason the visit reason as the API returned it (trimmed; `null` when blank).
 *
 * [toString] leaves out [visitReason], so logging a hold does not log what the patient wrote.
 */
public data class Hold(
    public val uid: String,
    public val slot: Slot,
    public val expiresAt: Instant,
    public val ttlSeconds: Int,
    public val status: String,
    public val visitReason: String?,
) {
    override fun toString(): String =
        "Hold(uid=$uid, slot=$slot, expiresAt=$expiresAt, ttlSeconds=$ttlSeconds, status=$status, " +
            "visitReason=${redacted(visitReason)})"
}

/**
 * A booked appointment.
 *
 * @property status `confirmed` after booking; later also `cancelled`, `completed` or `no_show`.
 * @property end the end; when `null`, the appointment lasts [estimatedDurationMinutes].
 * @property expiresAt when an unconfirmed hold lapses; `null` once confirmed.
 * @property previousAppointmentUid the appointment this one was rebooked from.
 *
 * [toString] leaves out [visitReason] and [cancellationReason], so logging an appointment does not
 * log what the patient wrote.
 */
public data class Appointment(
    public val uid: String,
    public val status: String,
    public val patientProfileUid: String?,
    public val doctorUid: String,
    public val appointmentTypeUid: String?,
    public val start: Instant,
    public val end: Instant?,
    public val estimatedDurationMinutes: Int?,
    public val expiresAt: Instant?,
    public val confirmedAt: Instant?,
    public val cancelledAt: Instant?,
    public val cancellationReason: String?,
    public val visitReason: String?,
    public val previousAppointmentUid: String?,
) {
    override fun toString(): String =
        "Appointment(uid=$uid, status=$status, patientProfileUid=$patientProfileUid, doctorUid=$doctorUid, " +
            "appointmentTypeUid=$appointmentTypeUid, start=$start, end=$end, " +
            "estimatedDurationMinutes=$estimatedDurationMinutes, expiresAt=$expiresAt, confirmedAt=$confirmedAt, " +
            "cancelledAt=$cancelledAt, cancellationReason=${redacted(cancellationReason)}, " +
            "visitReason=${redacted(visitReason)}, previousAppointmentUid=$previousAppointmentUid)"
}

/** The outcome of [SchedulingClient.confirm]. */
public sealed class ConfirmResult {
    /** The hold is now [appointment]. */
    public data class Confirmed(public val appointment: Appointment) : ConfirmResult()

    /**
     * The appointment type has a price, so the hold is confirmed by its payment, not by this call.
     * This version of the SDK books unpriced appointment types only.
     */
    public data object PaymentRequired : ConfirmResult()
}

/** `<redacted>` for a text the patient wrote, `null` when there is none. */
private fun redacted(text: String?): String = if (text == null) "null" else "<redacted>"
