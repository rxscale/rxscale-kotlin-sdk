package com.rxscale.patient.scheduling

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ConfirmTest {
    @Test
    fun paymentRequiredIsAResult() = runSchedulingFixtures("confirm-payment-required")

    @Test
    fun decodesEveryFieldOfTheConfirmResponse() {
        runSchedulingFixtures("confirm-confirmed", "confirm-decodes-every-field")
        val appointment = loadSchedulingFixtures().getValue("confirm-decodes-every-field")
            .getValue("steps").jsonArray[0].jsonObject
            .getValue("result").jsonObject.getValue("value").jsonObject
            .getValue("appointment").jsonObject
        assertEquals(
            "the fixture expects every field of Appointment",
            setOf(
                "uid", "status", "patientProfileUid", "doctorUid", "appointmentTypeUid", "start", "end",
                "estimatedDurationMinutes", "expiresAt", "confirmedAt", "cancelledAt", "cancellationReason",
                "visitReason", "previousAppointmentUid",
            ),
            appointment.keys,
        )
        assertEquals("and sets every one of them", emptyList<String>(), appointment.filterValues { it is JsonNull }.keys.toList())
    }

    @Test
    fun aTakenSlotIsAConflict() = runSchedulingFixtures("confirm-slot-taken")

    @Test
    fun aReplayOfTheSameHoldSendsTheSameKeyAndBooksOnce() = runSchedulingFixtures("confirm-replay-reuses-key")
}
