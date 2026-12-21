package com.rxscale.patient.video.waitingroom

import androidx.lifecycle.Lifecycle
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.isForeground
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxJoinPayloads
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The status polling behind [WaitingRoomClient.updates], on the test's virtual clock: every 15 s
 * while the app is in the foreground, nothing in the background.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PollingTest {
    private val waiting = WaitingRoomStatus.Waiting(position = 3, estimatedWaitMinutes = 30, doctorsOnline = 2)

    /** Collects [poll] in the background and records the virtual time of every fetch and every event. */
    private class Polling(scope: TestScope, foreground: MutableStateFlow<Boolean>, answers: () -> WaitingRoomStatus) {
        val fetches = mutableListOf<Long>()
        val events = mutableListOf<PollEvent>()
        var failure: Throwable? = null
        val job = scope.backgroundScope.launch {
            try {
                poll(foreground, POLL_INTERVAL, scope.testScheduler.timeSource) {
                    fetches += scope.testScheduler.currentTime
                    answers()
                }.collect { events += it }
            }
            catch (error: RxError) {
                failure = error
            }
        }
    }

    @Test
    fun pollsAtOnceThenEvery15SecondsInTheForeground() = runTest {
        val polling = Polling(this, MutableStateFlow(true)) { waiting }
        runCurrent()
        assertEquals(listOf(0L), polling.fetches)

        advanceTimeBy(14_999)
        runCurrent()
        assertEquals("not before 15 s", listOf(0L), polling.fetches)

        advanceTimeBy(1)
        runCurrent()
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(listOf(0L, 15_000L, 30_000L), polling.fetches)
        assertEquals(
            listOf(PollEvent.Foreground(true), PollEvent.Status(waiting), PollEvent.Status(waiting), PollEvent.Status(waiting)),
            polling.events,
        )
    }

    @Test
    fun pollingStopsInTheBackgroundAndResumesInTheForeground() = runTest {
        val foreground = MutableStateFlow(true)
        val polling = Polling(this, foreground) { waiting }
        runCurrent()
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(listOf(0L, 15_000L), polling.fetches)

        foreground.value = false
        runCurrent()
        advanceTimeBy(80_000)
        runCurrent()
        assertEquals("no request in the background", listOf(0L, 15_000L), polling.fetches)

        foreground.value = true
        runCurrent()
        assertEquals("back in the foreground, it polls at once", listOf(0L, 15_000L, 100_000L), polling.fetches)
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(listOf(0L, 15_000L, 100_000L, 115_000L), polling.fetches)
        assertEquals(
            listOf(
                PollEvent.Foreground(true),
                PollEvent.Status(waiting),
                PollEvent.Status(waiting),
                PollEvent.Foreground(false),
                PollEvent.Foreground(true),
                PollEvent.Status(waiting),
                PollEvent.Status(waiting),
            ),
            polling.events,
        )
    }

    @Test
    fun aShortTripToTheBackgroundKeepsThe15SecondRhythm() = runTest {
        val foreground = MutableStateFlow(true)
        val polling = Polling(this, foreground) { waiting }
        runCurrent()
        advanceTimeBy(5_000)
        foreground.value = false
        runCurrent()
        advanceTimeBy(5_000)
        foreground.value = true
        runCurrent()
        assertEquals("no extra request on return", listOf(0L), polling.fetches)

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf(0L, 15_000L), polling.fetches)
    }

    @Test
    fun startingInTheBackgroundWaitsForTheForeground() = runTest {
        val foreground = MutableStateFlow(false)
        val polling = Polling(this, foreground) { waiting }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(emptyList<Long>(), polling.fetches)

        foreground.value = true
        runCurrent()
        assertEquals(listOf(60_000L), polling.fetches)
        assertEquals(listOf(PollEvent.Foreground(false), PollEvent.Foreground(true), PollEvent.Status(waiting)), polling.events)
    }

    @Test
    fun aFinalStatusEndsThePolling() = runTest {
        for (final in listOf(WaitingRoomStatus.Allocated, WaitingRoomStatus.TimedOut, WaitingRoomStatus.Cancelled)) {
            val answers = ArrayDeque(listOf(waiting, final))
            val polling = Polling(this, MutableStateFlow(true)) { answers.removeFirst() }
            runCurrent()
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals("$final: two requests, then none", listOf(0L, 15_000L), polling.fetches.map { it - polling.fetches.first() })
            assertTrue("$final: the polling ended", polling.job.isCompleted)
            assertEquals(PollEvent.Status(final), polling.events.last())
        }
    }

    @Test
    fun aPassingFailureIsReportedAndPollingGoesOn() = runTest {
        val passing = listOf(
            RxError.Network(IOException("offline")),
            RxError.Timeout(),
            RxError.Server(503),
            RxError.RateLimited(null),
            // The API's fixed answer for a failure of its own: a status read has no input that can be wrong.
            RxError.Validation(emptyMap(), listOf("Bad request")),
            // An answer the SDK cannot read: the API answered, so the entry keeps its place.
            RxError.Server(200),
        )
        for (failure in passing) {
            var first = true
            val polling = Polling(this, MutableStateFlow(true)) {
                if (first) {
                    first = false
                    throw failure
                }
                waiting
            }
            runCurrent()
            advanceTimeBy(15_000)
            runCurrent()
            assertEquals("$failure: tried again after 15 s", 2, polling.fetches.size)
            assertEquals(PollEvent.Failed(failure), polling.events[1])
            assertEquals(PollEvent.Status(waiting), polling.events[2])
            polling.job.cancel()
        }
    }

    @Test
    fun aLastingFailureEndsThePollingWithTheError() = runTest {
        val lasting = listOf(
            RxError.NotFound(),
            RxError.Validation(emptyMap(), listOf("Invalid queue")),
            RxError.Validation(mapOf("queue_uid" to listOf("Bad request")), emptyList()),
            RxError.Unauthorized(null),
        )
        for (failure in lasting) {
            val polling = Polling(this, MutableStateFlow(true)) { throw failure }
            runCurrent()
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals("$failure: one read", 1, polling.fetches.size)
            assertEquals(failure, polling.failure)
        }
    }
}

/** [WaitingRoomClient.updates] against a server: the statuses in order, and the end after a final one. */
class UpdatesTest {
    @Test
    fun updatesPollTheStatusWithTheQueueCredentialUntilAFinalStatus() = runBlocking {
        val bodies = ArrayDeque(
            listOf(
                """{"queue_uid":"queue-0001","status":"WAITING","position":2,"estimated_wait_minutes":15,"any_doctors_online":true,"online_doctor_count":1,"video_room_id":null,"allocated_at":null}""",
                """{"queue_uid":"queue-0001","status":"WAITING","position":1,"estimated_wait_minutes":0,"any_doctors_online":true,"online_doctor_count":1,"video_room_id":null,"allocated_at":null}""",
                """{"queue_uid":"queue-0001","status":"ALLOCATED","position":0,"estimated_wait_minutes":0,"any_doctors_online":true,"online_doctor_count":1,"video_room_id":"wr-0123456789abcdef","allocated_at":1800000600}""",
            ),
        )
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse.Builder().code(200).setHeader("Content-Type", "application/json")
                        .body(synchronized(bodies) { bodies.removeFirst() }).build()
            }
            server.start()
            val http = RxHttpClient(server.url("/").toString(), logger = null)
            // A plain JVM test has no Android clock: the JVM's own monotonic clock.
            val client = WaitingRoomClient(http, RxJoinPayloads(http, logger = null), MutableStateFlow(true), pollInterval = 50.milliseconds, timeSource = TimeSource.Monotonic)

            val statuses = withTimeout(10.seconds) { client.updates(WaitingRoomEntry("queue-0001")).toList() }

            assertEquals(
                listOf(
                    WaitingRoomStatus.Waiting(position = 2, estimatedWaitMinutes = 15, doctorsOnline = 1),
                    WaitingRoomStatus.Waiting(position = 1, estimatedWaitMinutes = 0, doctorsOnline = 1),
                    WaitingRoomStatus.Allocated,
                ),
                statuses,
            )
            assertEquals(3, server.requestCount)
            repeat(3) {
                val request = server.takeRequest(1, TimeUnit.SECONDS)!!
                assertEquals("GET /v1/patient/waiting-room/queue-0001/status", "${request.method} ${request.url.encodedPath}")
                assertEquals("Queue queue-0001", request.headers["Authorization"])
            }
        }
    }
}

/** The app's foreground, as the process lifecycle reports it. */
class AppForegroundTest {
    @Test
    fun startedAndResumedAreTheForegroundCreatedAndDestroyedTheBackground() {
        val foreground = Lifecycle.State.entries.filter(::isForeground)
        assertEquals(listOf(Lifecycle.State.INITIALIZED, Lifecycle.State.STARTED, Lifecycle.State.RESUMED), foreground)
    }
}

/** The polling that the screen restarts after a call that could not be loaded: no read at once. */
@OptIn(ExperimentalCoroutinesApi::class)
class DelayedFirstReadTest {
    @Test
    fun withoutReadAtOnceTheFirstReadWaitsForTheInterval() = runTest {
        val fetches = mutableListOf<Long>()
        val job = backgroundScope.launch {
            poll(MutableStateFlow(true), POLL_INTERVAL, testScheduler.timeSource, readAtOnce = false) {
                fetches += testScheduler.currentTime
                WaitingRoomStatus.Waiting(position = 1, estimatedWaitMinutes = 0, doctorsOnline = 1)
            }.collect {}
        }
        runCurrent()
        advanceTimeBy(14_999)
        runCurrent()
        assertEquals(emptyList<Long>(), fetches)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(15_000L), fetches)
        job.cancel()
    }
}
