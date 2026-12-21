package com.rxscale.patient.video.waitingroom

import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxJoinPayloads
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The queue uid is the patient's credential for the waiting room, and the visit reason and the
 * phone number are what the patient wrote: none of them may reach a log line, an error or a
 * crash report.
 */
class WaitingRoomPrivacyTest {
    private val queueUid = "queue-7c1e"

    @Test
    fun printingAnEntryLeavesOutTheQueueUidAndTheVisitReason() {
        val text = WaitingRoomEntry(queueUid, visitReason = "Medication review").toString()
        assertFalse(text, queueUid in text)
        assertFalse(text, "Medication review" in text)
        assertEquals("WaitingRoomEntry(queueUid=<redacted>, visitReason=<redacted>)", text)
        assertEquals("WaitingRoomEntry(queueUid=<redacted>, visitReason=null)", WaitingRoomEntry(queueUid).toString())
        assertEquals("equality still compares the uid", WaitingRoomEntry(queueUid), WaitingRoomEntry(queueUid))
    }

    @Test
    fun printingThePhoneLeavesOutTheMaskedNumber() {
        val text = WaitingRoomPhone(hasPhone = true, maskedNumber = "***0100").toString()
        assertFalse(text, "0100" in text)
        assertEquals("WaitingRoomPhone(hasPhone=true, maskedNumber=<redacted>)", text)
        assertEquals("WaitingRoomPhone(hasPhone=false, maskedNumber=null)", WaitingRoomPhone(false, null).toString())
    }

    @Test
    fun aNetworkFailureNamesTheRouteButNeverTheQueueUidOrTheNumber() = runTest {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
            }
            server.start()
            val http = RxHttpClient(server.url("/").toString(), logger = null)
            val client = WaitingRoomClient(http, RxJoinPayloads(http, logger = null), foreground = flowOf(true))
            val entry = WaitingRoomEntry(queueUid, visitReason = "Medication review")
            val calls: Map<String, suspend () -> Unit> = mapOf(
                "GET /v1/patient/waiting-room/{queue_uid}/status" to { client.status(entry) },
                "GET /v1/patient/waiting-room/{queue_uid}/video-token" to { client.joinPayload(entry) },
                "DELETE /v1/patient/waiting-room/{queue_uid}" to { client.leave(entry) },
                "GET /v1/patient/waiting-room/{queue_uid}/phone" to { client.phone(entry) },
                "PUT /v1/patient/waiting-room/{queue_uid}/phone" to { client.setPhone(entry, "555-0100") },
            )
            for ((route, call) in calls) {
                val error = runCatching { call() }.exceptionOrNull()
                assertTrue("$route: a broken connection is Network: $error", error is RxError.Network)
                assertEquals("The network request failed: $route", error!!.message)
                val trace = error.stackTraceToString()
                assertFalse("$route: the queue uid stays out of the error", queueUid in trace)
                assertFalse("$route: the number stays out of the error", "555-0100" in trace)
            }
            val sent = server.takeRequest()
            assertTrue("the uid did go to the server, in the path", sent.url.encodedPath.contains("/$queueUid/"))
            assertEquals("and as the credential", "Queue $queueUid", sent.headers["Authorization"])
        }
    }
}
