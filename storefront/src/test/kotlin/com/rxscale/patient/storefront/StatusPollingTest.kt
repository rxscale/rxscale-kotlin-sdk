@file:OptIn(ExperimentalCoroutinesApi::class)

package com.rxscale.patient.storefront

import com.rxscale.patient.core.RxError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

internal fun requestStatus(status: StorefrontStatus): StorefrontRequestStatus =
    StorefrontRequestStatus(status, Instant.ofEpochSecond(1_800_000_000), StorefrontDestination("pharmacy@example.org", canChange = true))

/** The status reads on a virtual clock: when each read happens and what the flow says. */
class StatusPollingTest {
    /** A server that answers each read with the next of [answers] (an error is thrown) and records when it was asked. */
    private class Server(answers: List<Any>, private val start: Long = 0) {
        private val queue = ArrayDeque(answers)

        /** When each read came, in virtual milliseconds after [start]. */
        val readAt = mutableListOf<Long>()

        fun reader(scope: TestScope): suspend () -> StorefrontRequestStatus = {
            readAt += scope.currentTime - start
            when (val next = queue.removeFirstOrNull() ?: StorefrontStatus.IN_REVIEW) {
                is StorefrontStatus -> requestStatus(next)
                is RxError -> throw next
                else -> error("unexpected answer $next")
            }
        }
    }

    private fun TestScope.collect(server: Server, foreground: MutableStateFlow<Boolean> = MutableStateFlow(true)): MutableList<StatusPoll> {
        val outcomes = mutableListOf<StatusPoll>()
        backgroundScope.launch {
            try {
                pollStatus(server.reader(this@collect), foreground).collect { outcomes += it }
            }
            catch (error: RxError) {
                outcomes += StatusPoll.Ended(error)
            }
        }
        runCurrent()
        return outcomes
    }

    @Test
    fun whileThePaymentIsAwaitedTheStatusIsReadAtOnceAndThenEveryFourSeconds() = runTest {
        val server = Server(List(4) { StorefrontStatus.AWAITING_PAYMENT })
        collect(server)
        advanceTimeBy(12_001)
        assertEquals(listOf(0L, 4_000L, 8_000L, 12_000L), server.readAt)
    }

    @Test
    fun aPaymentAwaitedForTwoMinutesInTheForegroundIsReadEveryThirtySeconds() = runTest {
        val server = Server(List(40) { StorefrontStatus.AWAITING_PAYMENT })
        collect(server)
        advanceTimeBy(180_001)
        val fast = (0L..120_000L step 4_000L).toList()
        assertEquals(fast + listOf(150_000L, 180_000L), server.readAt)
    }

    @Test
    fun aReturnFromThePaymentPageReadsQuicklyAgain() = runTest {
        val foreground = MutableStateFlow(true)
        val server = Server(List(60) { StorefrontStatus.AWAITING_PAYMENT })
        collect(server, foreground)
        advanceTimeBy(150_001)
        assertEquals(150_000L, server.readAt.last())
        foreground.value = false
        advanceTimeBy(60_000)
        foreground.value = true
        runCurrent()
        advanceTimeBy(8_001)
        assertEquals("every 4 seconds after the return", listOf(210_001L, 214_001L, 218_001L), server.readAt.takeLast(3))
    }

    @Test
    fun aRateLimitedReadWaitsAsLongAsTheServerSays() = runTest {
        val server = Server(listOf(StorefrontStatus.AWAITING_PAYMENT, RxError.RateLimited(90.seconds), StorefrontStatus.AWAITING_PAYMENT))
        collect(server)
        advanceTimeBy(100_001)
        assertEquals(listOf(0L, 4_000L, 94_000L, 98_000L), server.readAt)
    }

    @Test
    fun aPaidRequestIsReadEveryFifteenSecondsAndOneWithADoctorEveryMinute() = runTest {
        val server = Server(listOf(StorefrontStatus.AWAITING_PAYMENT, StorefrontStatus.AWAITING_REVIEW, StorefrontStatus.AWAITING_REVIEW, StorefrontStatus.IN_REVIEW, StorefrontStatus.NEEDS_ATTENTION, StorefrontStatus.UNKNOWN))
        collect(server)
        advanceTimeBy(4_000 + 15_000 + 15_000 + 60_000 + 60_000 + 1)
        assertEquals(listOf(0L, 4_000L, 19_000L, 34_000L, 94_000L, 154_000L), server.readAt)
    }

    @Test
    fun aFinishedRequestIsNotReadAgainUntilTheAppReturnsToTheForeground() = runTest {
        for (final in listOf(StorefrontStatus.PAYMENT_FAILED, StorefrontStatus.SIGNED, StorefrontStatus.DECLINED, StorefrontStatus.REFUNDED)) {
            val foreground = MutableStateFlow(true)
            val server = Server(listOf(final, final), start = currentTime)
            val outcomes = collect(server, foreground)
            advanceTimeBy(600_000)
            assertEquals("$final", listOf(0L), server.readAt)
            foreground.value = false
            runCurrent()
            foreground.value = true
            runCurrent()
            assertEquals("$final is read again on return", listOf(0L, 600_000L), server.readAt)
            assertEquals("$final", listOf(StatusPoll.Read(requestStatus(final)), StatusPoll.Read(requestStatus(final))), outcomes)
        }
    }

    @Test
    fun nothingIsReadInTheBackgroundAndTheReturnReadsAtOnce() = runTest {
        val foreground = MutableStateFlow(true)
        val server = Server(List(10) { StorefrontStatus.AWAITING_PAYMENT })
        collect(server, foreground)
        advanceTimeBy(1_000)
        foreground.value = false
        advanceTimeBy(120_000)
        assertEquals("no read in the background", listOf(0L), server.readAt)
        // The patient closes the payment page: the app is back.
        foreground.value = true
        runCurrent()
        assertEquals(listOf(0L, 121_000L), server.readAt)
        advanceTimeBy(4_001)
        assertEquals(listOf(0L, 121_000L, 125_000L), server.readAt)
    }

    @Test
    fun aReturnBeforeTheWaitIsOverReadsAtOnce() = runTest {
        val foreground = MutableStateFlow(true)
        val server = Server(listOf(StorefrontStatus.IN_REVIEW, StorefrontStatus.SIGNED))
        collect(server, foreground)
        advanceTimeBy(10_000)
        foreground.value = false
        advanceTimeBy(10_000)
        foreground.value = true
        runCurrent()
        assertEquals("not at the minute, at the return", listOf(0L, 20_000L), server.readAt)
    }

    @Test
    fun startingInTheBackgroundWaitsForTheForeground() = runTest {
        val foreground = MutableStateFlow(false)
        val server = Server(listOf(StorefrontStatus.AWAITING_PAYMENT))
        collect(server, foreground)
        advanceTimeBy(30_000)
        assertEquals(emptyList<Long>(), server.readAt)
        foreground.value = true
        runCurrent()
        assertEquals(listOf(30_000L), server.readAt)
    }

    @Test
    fun failedReadsBackOffAndAReadThatWorksGoesBackToTheInterval() = runTest {
        val offline = RxError.Network(IOException("offline"))
        val server = Server(
            listOf(StorefrontStatus.AWAITING_PAYMENT, offline, RxError.Timeout(), RxError.Server(503), RxError.RateLimited(null), offline, offline, StorefrontStatus.AWAITING_PAYMENT, StorefrontStatus.AWAITING_PAYMENT),
        )
        val outcomes = collect(server)
        advanceTimeBy(500_000)
        // 4 s, then twice as long after each failure in a row, at most 60 s; then 4 s again.
        assertEquals(listOf(0L, 4_000L, 8_000L, 16_000L, 32_000L, 64_000L, 124_000L, 184_000L, 188_000L), server.readAt.take(9))
        assertEquals(6, outcomes.count { it is StatusPoll.Failed })
    }

    @Test
    fun aFailedReadOfARequestWithADoctorWaitsAtLeastItsMinute() = runTest {
        val server = Server(listOf(StorefrontStatus.IN_REVIEW, RxError.Server(502), StorefrontStatus.IN_REVIEW))
        collect(server)
        advanceTimeBy(180_001)
        assertEquals(listOf(0L, 60_000L, 120_000L, 180_000L), server.readAt)
    }

    @Test
    fun theApisOwnBadRequestIsReadAgainButOtherRefusalsEndTheReads() = runTest {
        val passing = Server(listOf(RxError.Validation(emptyMap(), listOf("Bad request")), StorefrontStatus.IN_REVIEW))
        val outcomes = collect(passing)
        advanceTimeBy(4_001)
        assertEquals(listOf(0L, 4_000L), passing.readAt)
        assertTrue(outcomes.last() is StatusPoll.Read)

        for (ending in listOf(RxError.NotFound(), RxError.Validation(mapOf("tracking_token" to listOf("Invalid.")), emptyList()), RxError.Server(200), RxError.Unauthorized(null))) {
            val server = Server(listOf(ending), start = currentTime)
            val ended = collect(server)
            advanceTimeBy(600_000)
            assertEquals("$ending ends the reads", listOf(0L), server.readAt)
            assertEquals(listOf(StatusPoll.Ended(ending)), ended)
        }
    }

    @Test
    fun eachReadIsReportedInOrder() = runTest {
        val server = Server(listOf(StorefrontStatus.AWAITING_PAYMENT, RxError.Timeout(), StorefrontStatus.AWAITING_REVIEW))
        val outcomes = collect(server)
        advanceTimeBy(12_001)
        assertEquals(StatusPoll.Read(requestStatus(StorefrontStatus.AWAITING_PAYMENT)), outcomes[0])
        assertTrue(outcomes[1] is StatusPoll.Failed)
        assertEquals(StatusPoll.Read(requestStatus(StorefrontStatus.AWAITING_REVIEW)), outcomes[2])
    }

    @Test
    fun theFlowEndsWithNothingMoreWhenItsCollectorStops() = runTest {
        val server = Server(List(10) { StorefrontStatus.AWAITING_PAYMENT })
        val job = backgroundScope.launch { pollStatus(server.reader(this@runTest), MutableStateFlow(true)).toList() }
        runCurrent()
        job.cancel()
        advanceTimeBy(60_000)
        assertEquals(listOf(0L), server.readAt)
    }
}
