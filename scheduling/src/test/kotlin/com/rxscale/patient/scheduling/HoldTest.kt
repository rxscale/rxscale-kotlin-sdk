package com.rxscale.patient.scheduling

import org.junit.Test

class HoldTest {
    @Test
    fun sendsAnIdempotencyKeyAndTheBookingToken() = runSchedulingFixtures("hold-created", "hold-without-visit-reason")

    @Test
    fun aReplayOfTheSameIntentSendsTheSameKeyAndGetsTheSameHold() = runSchedulingFixtures("hold-replay-reuses-key")

    @Test
    fun a409IsAConflictAndTheNextHoldUsesANewKey() = runSchedulingFixtures("hold-409-expired-key-then-new-key")

    @Test
    fun anotherIntentUsesANewKey() = runSchedulingFixtures("hold-new-key-after-success", "hold-other-reason-new-key")
}
