package com.rxscale.patient.scheduling

import org.junit.Test

class AppointmentTypesTest {
    @Test
    fun listsAppointmentTypesOfAShop() = runSchedulingFixtures("appointment-types-list")

    @Test
    fun anUndecodableBodyIsAServerFailure() = runSchedulingFixtures("appointment-types-undecodable")
}
