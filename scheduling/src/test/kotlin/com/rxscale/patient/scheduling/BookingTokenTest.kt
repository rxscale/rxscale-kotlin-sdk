package com.rxscale.patient.scheduling

import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxJoinPayloads
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class BookingTokenTest {
    @Test
    fun patientCallsNeedABookingTokenProvider() = runTest {
        MockWebServer().use { server ->
            server.start()
            val http = RxHttpClient(server.url("/").toString(), logger = null)
            val client = SchedulingClient(http, bookingAuth = null, joinPayloads = RxJoinPayloads(http, null))
            val slot = Slot("doctor-0001", null, "appointment-type-0001", Instant.ofEpochSecond(1_800_003_600), Instant.ofEpochSecond(1_800_004_500), 15, null)
            val hold = Hold("appointment-0001", slot, Instant.ofEpochSecond(1_800_000_900), 900, "held", null)
            val calls: List<suspend () -> Unit> = listOf(
                { client.hold(slot) },
                { client.confirm(hold) },
                { client.cancel("appointment-0001") },
                { client.rebook("appointment-0001", Instant.ofEpochSecond(1_800_090_000)) },
                { client.join("appointment-0001") },
            )
            for (call in calls) {
                val error = runCatching { call() }.exceptionOrNull()
                assertTrue("a missing provider is a configuration mistake: $error", error is IllegalStateException)
                assertTrue(error!!.message!!.contains("bookingTokenProvider"))
            }
            assertEquals("nothing was sent", 0, server.requestCount)
        }
    }
}
