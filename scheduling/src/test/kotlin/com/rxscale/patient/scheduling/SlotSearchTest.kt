package com.rxscale.patient.scheduling

import org.junit.Test

class SlotSearchTest {
    @Test
    fun sendsTheQueryAndDecodesSlots() = runSchedulingFixtures("slots-search", "slots-search-optional-fields-omitted")

    @Test
    fun rejectsAWindowOver31DaysBeforeTheRequest() =
        runSchedulingFixtures("slots-search-window-over-31-days", "slots-search-window-of-31-days")

    @Test
    fun rejectsAWindowThatDoesNotEndAfterItStarts() = runSchedulingFixtures("slots-search-window-must-end-after-start")

    @Test
    fun keepsTheServerFieldErrors() = runSchedulingFixtures("slots-search-unknown-time-zone")
}
