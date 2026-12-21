package com.rxscale.patient.scheduling

import com.rxscale.patient.core.RxAuth
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxJoinPayloads
import com.rxscale.patient.core.RxTokenCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Cancelling a call: the coroutine that waits for it ends with [CancellationException], not an
 * [com.rxscale.patient.core.RxError], and the call does nothing more once it is cancelled.
 *
 * The waits suspend on a real dispatcher instead of blocking the test's thread: a call that went
 * on after the cancel would need that thread to send its next request.
 */
class CancellationTest {
    private val slot = Slot("doctor-0001", "Dr. Jane Doe", "appointment-type-0001", Instant.ofEpochSecond(1_800_003_600), Instant.ofEpochSecond(1_800_004_500), 15, "Europe/Berlin")

    /**
     * Holds each request of a [held] route until [release], then answers from [answer]. Records
     * every request's route and `Idempotency-Key` as it arrives.
     */
    private class HoldingServer(private val held: Set<String>, private val answer: (route: String) -> MockResponse) : Dispatcher() {
        val arrived = ConcurrentLinkedQueue<Pair<String, String?>>()
        private val heldArrived = CountDownLatch(held.size)
        private val released = CountDownLatch(1)

        override fun dispatch(request: RecordedRequest): MockResponse {
            val route = "${request.method} ${request.url.encodedPath}"
            arrived += route to request.headers["Idempotency-Key"]
            if (route in held) {
                heldArrived.countDown()
                released.await(10, TimeUnit.SECONDS)
            }
            return answer(route)
        }

        /** Until a request of every held route has arrived. */
        suspend fun awaitHeld() {
            val all = withContext(Dispatchers.IO) { heldArrived.await(5, TimeUnit.SECONDS) }
            assertTrue("the held requests arrived", all)
        }

        /** Answers the held requests, and gives a call that went on time to send more. */
        suspend fun releaseAndWait(): List<String> {
            released.countDown()
            withContext(Dispatchers.Default) { delay(300) }
            return arrived.map { it.first }
        }
    }

    private fun client(server: MockWebServer): SchedulingClient {
        val http = RxHttpClient(server.url("/").toString(), logger = null)
        val bookingToken = testJwt(buildJsonObject { put("exp", System.currentTimeMillis() / 1000 + 600) })
        val auth = RxAuth.Token(headerName = "X-RxScale-Booking-Token", scheme = null, tokens = RxTokenCache { bookingToken })
        return SchedulingClient(http, auth, RxJoinPayloads(http, logger = null))
    }

    private fun json(body: String): MockResponse =
        MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body(body).build()

    private val joinRoute = "POST /v1/scheduling/appointments/appointment-0001/join"
    private val joinToken = testJwt(
        buildJsonObject {
            put("sub", "meet.example.com")
            put("exp", 1_800_010_800)
        },
    )
    private val joinAnswer = json("""{"room_name": "room-0001", "token": "$joinToken", "expires_at": 1800010800}""")

    @Test
    fun aJoinCancelledWhileItWaitsForTheServerRequestsNothingMore() = runTest {
        val server = HoldingServer(held = setOf(joinRoute)) { joinAnswer }
        MockWebServer().use { mock ->
            mock.dispatcher = server
            mock.start()
            val join = async { client(mock).join("appointment-0001") }
            server.awaitHeld()

            join.cancel()
            val failure = runCatching { join.await() }.exceptionOrNull()

            assertTrue("a cancelled join throws CancellationException: $failure", failure is CancellationException)
            assertEquals(
                "the answer that comes after the cancel starts neither the configuration nor the title read",
                listOf(joinRoute),
                server.releaseAndWait(),
            )
        }
    }

    @Test
    fun aJoinCancelledDuringItsTwoReadsStopsThemBoth() = runTest {
        val config = "GET /v1/patient/sdk-config"
        val title = "GET /v1/patient/meeting-rooms/room-0001/display-title"
        val server = HoldingServer(held = setOf(config, title)) { route ->
            when (route) {
                // Another host than the token's: a join that went on would read the configuration again.
                config -> json("""{"video": {"provider": "jitsi", "server_url": "https://other.example.com"}}""")
                title -> json("""{"display_title": "Example Clinic"}""")
                else -> joinAnswer
            }
        }
        MockWebServer().use { mock ->
            mock.dispatcher = server
            mock.start()
            val join = async { client(mock).join("appointment-0001") }
            server.awaitHeld()

            join.cancel()
            val failure = runCatching { join.await() }.exceptionOrNull()

            assertTrue("a cancelled join throws CancellationException: $failure", failure is CancellationException)
            val routes = server.releaseAndWait()
            assertEquals("no second configuration read after the cancel", 3, routes.size)
            assertEquals(setOf(joinRoute, config, title), routes.toSet())
        }
    }

    @Test
    fun aCancelledHoldKeepsItsIdempotencyKeyForTheNextTry() = runTest {
        val holdRoute = "POST /v1/scheduling/holds"
        val server = HoldingServer(held = setOf(holdRoute)) {
            json("""{"hold_uid": "appointment-0001", "expires_at": 1800000900, "ttl_seconds": 900, "status": "held", "visit_reason": "Medication review"}""")
        }
        MockWebServer().use { mock ->
            mock.dispatcher = server
            mock.start()
            val scheduling = client(mock)
            val first = async { scheduling.hold(slot, visitReason = "Medication review") }
            server.awaitHeld()

            first.cancel()
            val failure = runCatching { first.await() }.exceptionOrNull()
            assertTrue("a cancelled hold throws CancellationException: $failure", failure is CancellationException)
            assertEquals("the cancelled hold is not retried", listOf(holdRoute), server.releaseAndWait())

            val hold = scheduling.hold(slot, visitReason = "Medication review")

            assertEquals("appointment-0001", hold.uid)
            val keys = server.arrived.map { it.second }
            assertEquals(2, keys.size)
            assertTrue("each try sends a UUID: $keys", keys.all { it != null && UUID_V4.matches(it) })
            assertEquals("the try after the cancel sends the cancelled try's key", keys[0], keys[1])
        }
    }

    private companion object {
        val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
    }
}
