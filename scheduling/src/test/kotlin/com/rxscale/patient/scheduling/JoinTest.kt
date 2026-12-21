package com.rxscale.patient.scheduling

import com.rxscale.patient.core.RxError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class JoinTest {
    @Test
    fun usesServerUrlFromConfig() = runSchedulingFixtures("join-uses-server-url-from-config")

    @Test
    fun refetchesConfigOnHostMismatch() = runSchedulingFixtures("join-refetches-config-on-host-mismatch")

    @Test
    fun usesTokenHostWhenStillMismatched() = runSchedulingFixtures("join-uses-token-host-when-still-mismatched")

    @Test
    fun fallsBackToTokenHostWhenConfigUnreachable() = runSchedulingFixtures(
        "join-falls-back-to-token-host-when-config-unreachable",
        "join-falls-back-to-token-host-when-config-not-found",
        "join-falls-back-to-token-host-when-config-malformed",
        "join-ignores-config-without-https",
    )

    @Test
    fun logsTheMismatchWhenTheSecondReadIsUnreachable() = runSchedulingFixtures("join-logs-mismatch-when-second-read-unreachable")

    @Test
    fun acceptsTheConfiguredHostInAnotherCase() = runSchedulingFixtures("join-accepts-config-host-in-another-case")

    @Test
    fun softReadsGiveUpAfterFiveSeconds() {
        val started = System.nanoTime()
        runSchedulingFixtures("join-falls-back-when-soft-reads-time-out")
        val elapsed = (System.nanoTime() - started).nanoseconds
        assertTrue("the join waited for the 5 s timeout of both reads: $elapsed", elapsed >= 4500.milliseconds)
        assertTrue("not for the HTTP stack's 30 s read timeout: $elapsed", elapsed < 10.seconds)
    }

    @Test
    fun aMissingRoomTitleDoesNotFailTheJoin() = runSchedulingFixtures("join-without-display-title")

    @Test
    fun aTokenWithoutVideoHostIsAServerFailure() = runSchedulingFixtures("join-token-without-host")

    @Test
    fun outsideTheJoinWindowIsAValidationErrorFlaggedAsSuch() {
        runSchedulingFixtures("join-outside-window")
        assertTrue(RxError.Validation(emptyMap(), listOf("Appointment is outside the join window")).isOutsideJoinWindow)
        assertFalse(RxError.Validation(emptyMap(), listOf("Appointment is too close to start time to be cancelled")).isOutsideJoinWindow)
        assertFalse(RxError.Validation(mapOf("to" to listOf("Appointment is outside the join window")), emptyList()).isOutsideJoinWindow)
        assertFalse(RxError.Conflict("Appointment is outside the join window").isOutsideJoinWindow)
        assertFalse(RxError.NotFound().isOutsideJoinWindow)
    }

    @Test
    fun canJoinFrom600SecondsBeforeStartUntil3600SecondsAfterEnd() = runSchedulingFixtures("join-window")
}
