package com.rxscale.patient.scheduling

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

// The JSON the scheduling API answers with. Fields the SDK does not use are ignored.

@Serializable
internal class AppointmentTypesWire(val data: List<AppointmentTypeWire>)

@Serializable
internal class AppointmentTypeWire(
    val uid: String,
    val name: String,
    @SerialName("duration_minutes") val durationMinutes: Int,
) {
    fun toModel(): AppointmentType = AppointmentType(uid, name, durationMinutes)
}

@Serializable
internal class SlotsWire(val slots: List<SlotWire>)

@Serializable
internal class SlotWire(
    @SerialName("doctor_uid") val doctorUid: String,
    @SerialName("doctor_name") val doctorName: String? = null,
    @SerialName("appointment_type_uid") val appointmentTypeUid: String,
    @SerialName("start_date") val startDate: Long,
    @SerialName("end_date") val endDate: Long,
    @SerialName("duration_minutes") val durationMinutes: Int,
    val timezone: String? = null,
) {
    fun toModel(): Slot = Slot(
        doctorUid = doctorUid,
        doctorName = doctorName,
        appointmentTypeUid = appointmentTypeUid,
        start = Instant.ofEpochSecond(startDate),
        end = Instant.ofEpochSecond(endDate),
        durationMinutes = durationMinutes,
        timeZone = timezone,
    )
}

@Serializable
internal class HoldWire(
    @SerialName("hold_uid") val holdUid: String,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("ttl_seconds") val ttlSeconds: Int,
    val status: String,
    @SerialName("visit_reason") val visitReason: String? = null,
) {
    fun toModel(slot: Slot): Hold = Hold(
        uid = holdUid,
        slot = slot,
        expiresAt = Instant.ofEpochSecond(expiresAt),
        ttlSeconds = ttlSeconds,
        status = status,
        visitReason = visitReason,
    )
}

@Serializable
internal class AppointmentWire(
    val uid: String,
    val status: String,
    @SerialName("patient_profile_uid") val patientProfileUid: String? = null,
    @SerialName("doctor_uid") val doctorUid: String,
    @SerialName("appointment_type_uid") val appointmentTypeUid: String? = null,
    @SerialName("start_date") val startDate: Long,
    @SerialName("end_date") val endDate: Long? = null,
    @SerialName("estimated_duration_minutes") val estimatedDurationMinutes: Int? = null,
    @SerialName("expires_at") val expiresAt: Long? = null,
    @SerialName("confirmed_at") val confirmedAt: Long? = null,
    @SerialName("cancelled_at") val cancelledAt: Long? = null,
    @SerialName("cancellation_reason") val cancellationReason: String? = null,
    @SerialName("visit_reason") val visitReason: String? = null,
    @SerialName("previous_meeting_uid") val previousMeetingUid: String? = null,
) {
    fun toModel(): Appointment = Appointment(
        uid = uid,
        status = status,
        patientProfileUid = patientProfileUid,
        doctorUid = doctorUid,
        appointmentTypeUid = appointmentTypeUid,
        start = Instant.ofEpochSecond(startDate),
        end = endDate?.let(Instant::ofEpochSecond),
        estimatedDurationMinutes = estimatedDurationMinutes,
        expiresAt = expiresAt?.let(Instant::ofEpochSecond),
        confirmedAt = confirmedAt?.let(Instant::ofEpochSecond),
        cancelledAt = cancelledAt?.let(Instant::ofEpochSecond),
        cancellationReason = cancellationReason,
        visitReason = visitReason,
        previousAppointmentUid = previousMeetingUid,
    )
}

@Serializable
internal class RebookWire(@SerialName("appointment_uid") val appointmentUid: String)

@Serializable
internal class JoinWire(
    @SerialName("room_name") val roomName: String,
    val token: String,
    @SerialName("expires_at") val expiresAt: Long,
)
