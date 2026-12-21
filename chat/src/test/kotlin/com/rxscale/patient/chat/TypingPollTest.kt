package com.rxscale.patient.chat

import com.rxscale.patient.core.RxError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

/** The typing status behind [ChatClient.typingStatus], on the test's virtual clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class TypingPollTest {
    private class Poll(scope: TestScope, val foreground: MutableStateFlow<Boolean> = MutableStateFlow(true), var answer: () -> TypingWire) {
        val reads = mutableListOf<Long>()
        val values = mutableListOf<Boolean>()
        var failure: Throwable? = null
        val job = scope.backgroundScope.launch {
            try {
                typingPoll(foreground, 60.seconds) {
                    reads += scope.testScheduler.currentTime
                    answer()
                }.collect { values += it }
            }
            catch (error: RxError) {
                failure = error
            }
        }
    }

    private fun TestScope.advance(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    @Test
    fun readsAtOnceAndThenAfterTheIntervalEachAnswerNames() = runTest {
        var typing = true
        val poll = Poll(this, answer = { TypingWire(typing, if (typing) 1_500 else 5_000) })
        runCurrent()
        assertEquals(listOf(0L), poll.reads)
        advance(1_499)
        assertEquals(listOf(0L), poll.reads)
        advance(1)
        assertEquals(listOf(0L, 1_500L), poll.reads)
        typing = false
        advance(1_500)
        advance(5_000)
        assertEquals(listOf(0L, 1_500L, 3_000L, 8_000L), poll.reads)
        assertEquals(listOf(true, true, false, false), poll.values)
    }

    @Test
    fun theIntervalIsKeptBetweenOneAnd30Seconds() = runTest {
        var interval = 0L
        val poll = Poll(this, answer = { TypingWire(false, interval) })
        advance(999)
        assertEquals("an interval of 0 waits 1 s", listOf(0L), poll.reads)
        interval = 120_000
        advance(1)
        advance(29_999)
        assertEquals("an interval of 2 minutes waits 30 s", listOf(0L, 1_000L), poll.reads)
        advance(1)
        assertEquals(listOf(0L, 1_000L, 31_000L), poll.reads)
    }

    @Test
    fun nothingIsReadInTheBackgroundAndBackInTheForegroundItReadsAtOnce() = runTest {
        val poll = Poll(this, answer = { TypingWire(false, 5_000) })
        advance(1_000)
        poll.foreground.value = false
        advance(60_000)
        assertEquals(listOf(0L), poll.reads)
        poll.foreground.value = true
        runCurrent()
        assertEquals(listOf(0L, 61_000L), poll.reads)
    }

    @Test
    fun aFailureThatCanPassIsSkippedAndTheNextReadWaitsAtLeast5Seconds() = runTest {
        var fail = false
        val poll = Poll(this, answer = { if (fail) throw RxError.Network(IOException("offline")) else TypingWire(true, 1_500) })
        runCurrent()
        fail = true
        advance(1_500)
        fail = false
        advance(5_000)
        advance(1_500)
        assertEquals(listOf(0L, 1_500L, 6_500L, 8_000L), poll.reads)
        assertEquals(listOf(true, true, true), poll.values)
        assertEquals(null, poll.failure)
    }

    @Test
    fun repeatedFailuresWaitTwiceAsLongEachTimeUpToAMinute() = runTest {
        var fail = false
        val poll = Poll(this, answer = { if (fail) throw RxError.Validation(emptyMap(), listOf("Bad request")) else TypingWire(false, 5_000) })
        runCurrent()
        fail = true
        advance(195_000)
        assertEquals(listOf(0L, 5_000L, 10_000L, 20_000L, 40_000L, 80_000L, 140_000L), poll.reads)
        fail = false
        advance(5_000)
        advance(5_000)
        assertEquals("a read that works goes back to the API's interval", listOf(200_000L, 205_000L), poll.reads.takeLast(2))
        assertEquals(null, poll.failure)
    }

    @Test
    fun backInTheForegroundAfterFailuresItReadsAtOnceAndWaits5SecondsAgain() = runTest {
        val poll = Poll(this, answer = { throw RxError.Server(503) })
        advance(35_000)
        assertEquals(listOf(0L, 5_000L, 15_000L, 35_000L), poll.reads)
        poll.foreground.value = false
        advance(1_000)
        poll.foreground.value = true
        advance(5_000)
        assertEquals(listOf(36_000L, 41_000L), poll.reads.takeLast(2))
    }

    @Test
    fun aFirstReadThatFailsIsFollowedFiveSecondsLater() = runTest {
        var fail = true
        val poll = Poll(this, answer = { if (fail) throw RxError.Server(503) else TypingWire(false, 5_000) })
        runCurrent()
        fail = false
        advance(4_999)
        assertEquals(listOf(0L), poll.reads)
        advance(1)
        assertEquals(listOf(0L, 5_000L), poll.reads)
    }

    @Test
    fun aForegroundFlowThatEndsKeepsTheLastStateItSaid() = runTest {
        val reads = mutableListOf<Long>()
        val job = backgroundScope.launch {
            typingPoll(flowOf(true), 60.seconds) {
                reads += testScheduler.currentTime
                TypingWire(false, 5_000)
            }.collect {}
        }
        advance(10_000)
        assertEquals(listOf(0L, 5_000L, 10_000L), reads)
        job.cancel()
    }

    @Test
    fun aValidationOtherThanTheApisFixedBadRequestEndsTheFlow() = runTest {
        val poll = Poll(this, answer = { throw RxError.Validation(emptyMap(), listOf("Method not allowed")) })
        advance(30_000)
        assertEquals(listOf(0L), poll.reads)
        assertEquals(RxError.Validation::class, poll.failure!!::class)
    }

    @Test
    fun anyOtherFailureEndsTheFlow() = runTest {
        val poll = Poll(this, answer = { throw RxError.FeatureUnavailable("chat") })
        advance(30_000)
        assertEquals(listOf(0L), poll.reads)
        assertEquals(RxError.FeatureUnavailable::class, poll.failure!!::class)
    }
}
