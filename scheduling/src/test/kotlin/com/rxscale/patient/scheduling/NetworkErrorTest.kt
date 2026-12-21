package com.rxscale.patient.scheduling

import com.rxscale.patient.core.RxAuth
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxJoinPayloads
import com.rxscale.patient.core.RxTokenCache
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * A failed call's [RxError.Network] names the route with its placeholders, never the uid it was
 * called with: an error can end up in a crash report.
 */
class NetworkErrorTest {
    private val uid = "appointment-7c1e"

    @Test
    fun aNetworkFailureNamesTheRouteButNotTheUid() = runTest {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
            }
            server.start()
            val http = RxHttpClient(server.url("/").toString(), logger = null)
            val token = testJwt(buildJsonObject { put("exp", System.currentTimeMillis() / 1000 + 600) })
            val auth = RxAuth.Token(headerName = "X-RxScale-Booking-Token", scheme = null, tokens = RxTokenCache { token })
            val client = SchedulingClient(http, auth, RxJoinPayloads(http, logger = null))
            val slot = Slot("doctor-0001", null, "appointment-type-0001", Instant.ofEpochSecond(1_800_003_600), Instant.ofEpochSecond(1_800_004_500), 15, null)
            val hold = Hold(uid, slot, Instant.ofEpochSecond(1_800_000_900), 900, "held", null)
            val calls: Map<String, suspend () -> Unit> = mapOf(
                "POST /v1/scheduling/holds/{uid}/confirm" to { client.confirm(hold) },
                "POST /v1/scheduling/appointments/{uid}/cancel" to { client.cancel(uid) },
                "POST /v1/scheduling/appointments/{uid}/rebook" to { client.rebook(uid, Instant.ofEpochSecond(1_800_090_000)) },
                "POST /v1/scheduling/appointments/{uid}/join" to { client.join(uid) },
            )
            for ((route, call) in calls) {
                val error = runCatching { call() }.exceptionOrNull()
                assertTrue("$route: a broken connection is Network: $error", error is RxError.Network)
                assertEquals("The network request failed: $route", error!!.message)
                assertFalse("$route: the uid stays out of the error", uid in error.stackTraceToString())
            }
            assertTrue("the uid did go to the server, in the path", server.takeRequest().url.encodedPath.contains("/$uid/"))
        }
    }
}
