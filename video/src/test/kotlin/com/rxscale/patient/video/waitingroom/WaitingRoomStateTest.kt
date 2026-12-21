package com.rxscale.patient.video.waitingroom

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The waiting-room screen's state machine, without a screen. Times are elapsed real time in ms. */
class WaitingRoomStateTest {
    private val third = WaitingRoomStatus.Waiting(position = 3, estimatedWaitMinutes = 30, doctorsOnline = 2)
    private val waiting = WaitingRoomState().received(third)

    @Test
    fun backgroundingWhileWaitingTurnsOnTheWarning() {
        val away = waiting.backgrounded(elapsed = 1_000)
        assertTrue(away.leftApp)
        assertEquals(1_000L, away.awaySince)
        assertTrue("the warning stays after the return", away.foregrounded(2_000).leftApp)
    }

    @Test
    fun backAfterMoreThan120SecondsTheOldPositionIsNotShownAndTheFirstStatusDecides() {
        val back = waiting.backgrounded(elapsed = 1_000).foregrounded(elapsed = 1_000 + 120_001)
        assertEquals(WaitingPhase.CHECKING, back.phase)
        assertNull("the stale position is dropped", back.waiting)

        assertEquals(WaitingPhase.TIMED_OUT, back.received(WaitingRoomStatus.TimedOut).phase)
        assertEquals(WaitingPhase.CONNECTING, back.received(WaitingRoomStatus.Allocated).phase)
        val stillWaiting = back.received(WaitingRoomStatus.Waiting(5, 60, 1))
        assertEquals(WaitingPhase.WAITING, stillWaiting.phase)
        assertEquals(5, stillWaiting.waiting?.position)
    }

    @Test
    fun backWithin120SecondsKeepsThePositionUntilTheNextStatus() {
        val back = waiting.backgrounded(elapsed = 1_000).foregrounded(elapsed = 1_000 + 120_000)
        assertEquals(WaitingPhase.WAITING, back.phase)
        assertEquals(third, back.waiting)
        assertNull(back.awaySince)
    }

    @Test
    fun theStatusesThatEndTheEntryLeadToTheirPhase() {
        assertEquals(WaitingPhase.TIMED_OUT, waiting.received(WaitingRoomStatus.TimedOut).phase)
        assertEquals(WaitingPhase.CANCELLED, waiting.received(WaitingRoomStatus.Cancelled).phase)
        assertEquals(WaitingPhase.UNAVAILABLE, waiting.unavailable().phase)
        assertTrue(listOf(WaitingPhase.TIMED_OUT, WaitingPhase.CANCELLED, WaitingPhase.LEFT, WaitingPhase.UNAVAILABLE).all { it.ended })
        assertFalse("an ended entry is not polled", WaitingPhase.entries.any { it.ended && it.polls })
    }

    @Test
    fun aFailedReadShowsTheConnectionProblemUntilTheNextStatus() {
        val failed = waiting.readFailed()
        assertTrue(failed.reconnecting)
        assertEquals(third, failed.waiting)
        assertFalse(failed.received(third).reconnecting)
    }

    @Test
    fun whileThePatientLeavesOnlyAPositionCounts() {
        val leaving = waiting.leaveStarted()
        assertEquals("the leave's own cancellation", leaving, leaving.received(WaitingRoomStatus.Cancelled))
        assertEquals("a doctor's accept the leave cancels", leaving, leaving.received(WaitingRoomStatus.Allocated))
        assertEquals(WaitingPhase.LEFT, leaving.leaveSucceeded().phase)
        val failed = leaving.leaveFailedNow()
        assertTrue(failed.leaveFailed)
        assertFalse(failed.leaving)
        assertEquals("after a failed leave the next status decides", WaitingPhase.CONNECTING, failed.received(WaitingRoomStatus.Allocated).phase)
    }

    @Test
    fun aStatusAfterTheEntryEndedChangesNothing() {
        val ended = waiting.received(WaitingRoomStatus.TimedOut)
        assertEquals(ended, ended.received(third))
        val connecting = waiting.received(WaitingRoomStatus.Allocated)
        assertEquals(connecting, connecting.received(WaitingRoomStatus.Cancelled))
    }

    @Test
    fun aFailedLoadOfTheCallKeepsItsReasonUntilTheNextAttempt() {
        val connecting = waiting.received(WaitingRoomStatus.Allocated)
        for (reason in ConnectFailure.entries) {
            val failed = connecting.connectFailed(reason)
            assertEquals(WaitingPhase.CONNECT_FAILED, failed.phase)
            assertEquals(reason, failed.connectFailure)
            val again = failed.retryConnect()
            assertEquals(WaitingPhase.CONNECTING, again.phase)
            assertNull(again.connectFailure)
        }
        assertEquals("an unknown entry ends while its call loads", WaitingPhase.UNAVAILABLE, connecting.unavailable().phase)
        assertEquals("a link that expired in the call loads a new one", WaitingPhase.CONNECTING, connecting.connected().retryConnect().phase)
    }

    @Test
    fun aCallThatIsNotThereAnyMoreGoesBackToCheckingAndAllocatedIsReportedOnce() {
        val connecting = waiting.received(WaitingRoomStatus.Allocated)
        assertTrue(connecting.allocationReported)

        val checking = connecting.recheck()
        assertEquals(WaitingPhase.CHECKING, checking.phase)
        assertTrue("the next read waits for the interval", checking.readLater)
        assertTrue("Allocated was reported for this entry", checking.allocationReported)
        assertFalse("a status ends the wait", checking.received(third).readLater)
    }

    @Test
    fun aRecreatedScreenKeepsItsPhaseAndWarningButChecksThePositionAgain() {
        val scope = SaverScope { true }
        fun roundTrip(state: WaitingRoomState): WaitingRoomState =
            WaitingRoomState.Saver.restore(with(WaitingRoomState.Saver) { scope.save(state) }!!)!!

        val restored = roundTrip(waiting.backgrounded(elapsed = 5_000))
        assertEquals(WaitingPhase.CHECKING, restored.phase)
        assertNull("no position in the saved state", restored.waiting)
        assertTrue(restored.leftApp)
        assertEquals(5_000L, restored.awaySince)
        assertEquals(WaitingPhase.TIMED_OUT, roundTrip(waiting.received(WaitingRoomStatus.TimedOut)).phase)
        assertEquals(WaitingPhase.CALL, roundTrip(waiting.received(WaitingRoomStatus.Allocated).connected()).phase)
        assertEquals(
            "a failed load is tried again",
            WaitingPhase.CONNECTING,
            roundTrip(waiting.received(WaitingRoomStatus.Allocated).connectFailed(ConnectFailure.NETWORK)).phase,
        )
        assertNull(roundTrip(waiting).awaySince)
        assertTrue("whether Allocated was reported is kept", roundTrip(waiting.received(WaitingRoomStatus.Allocated).recheck()).allocationReported)
    }
}
