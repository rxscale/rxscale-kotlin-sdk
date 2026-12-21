package com.rxscale.patient.scheduling

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class RedactionTest {
    private val slot = Slot(
        doctorUid = "doctor-0001",
        doctorName = "Dr. Jane Doe",
        appointmentTypeUid = "appointment-type-0001",
        start = Instant.ofEpochSecond(1_800_003_600),
        end = Instant.ofEpochSecond(1_800_004_500),
        durationMinutes = 15,
        timeZone = "Europe/Berlin",
    )

    private fun appointment(visitReason: String?, cancellationReason: String?) = Appointment(
        uid = "appointment-0001",
        status = "cancelled",
        patientProfileUid = "patient-0001",
        doctorUid = "doctor-0001",
        appointmentTypeUid = "appointment-type-0001",
        start = Instant.ofEpochSecond(1_800_003_600),
        end = Instant.ofEpochSecond(1_800_004_500),
        estimatedDurationMinutes = 15,
        expiresAt = null,
        confirmedAt = Instant.ofEpochSecond(1_800_000_120),
        cancelledAt = Instant.ofEpochSecond(1_800_000_500),
        cancellationReason = cancellationReason,
        visitReason = visitReason,
        previousAppointmentUid = null,
    )

    @Test
    fun holdLeavesOutTheVisitReason() {
        val hold = Hold("appointment-0001", slot, Instant.ofEpochSecond(1_800_000_900), 900, "held", "Medication review")
        val text = hold.toString()
        assertFalse(text, "Medication review" in text)
        assertTrue(text, "visitReason=<redacted>" in text)
        assertTrue("the other fields stay readable: $text", "uid=appointment-0001" in text && "doctorUid=doctor-0001" in text)
        assertTrue("an unset reason reads as null", "visitReason=null" in hold.copy(visitReason = null).toString())
    }

    @Test
    fun appointmentLeavesOutTheVisitAndCancellationReasons() {
        val text = appointment("Repeat prescription", "Cannot make it").toString()
        assertFalse(text, "Repeat prescription" in text)
        assertFalse(text, "Cannot make it" in text)
        assertTrue(text, "visitReason=<redacted>" in text && "cancellationReason=<redacted>" in text)
        assertTrue("the other fields stay readable: $text", "uid=appointment-0001" in text && "status=cancelled" in text)
        val unset = appointment(null, null).toString()
        assertTrue(unset, "visitReason=null" in unset && "cancellationReason=null" in unset)

        val confirmed = ConfirmResult.Confirmed(appointment("Repeat prescription", "Cannot make it")).toString()
        assertFalse("a confirm result prints the redacted appointment: $confirmed", "Repeat prescription" in confirmed)
    }
}
