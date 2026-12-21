package com.rxscale.patient.scheduling

import org.junit.Test

class CancelRebookTest {
    @Test
    fun cancelSendsTheReason() = runSchedulingFixtures("cancel-with-reason", "cancel-without-reason", "cancel-too-close-to-start")

    @Test
    fun aUidThatIsNoPathSegmentIsNotSent() = runSchedulingFixtures("cancel-uid-not-a-path-segment")

    @Test
    fun rebookReturnsTheNewAppointment() = runSchedulingFixtures("rebook-to-new-time", "rebook-with-new-doctor")

    @Test
    fun rebookReplaysItsKeyUntilItSucceedsOrConflicts() = runSchedulingFixtures("rebook-replay-reuses-key", "rebook-409-then-new-key")
}
