package com.rxscale.patient.core

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RxRequestTest {
    @Test
    fun timeoutIsAWholeNumberOfMillisecondsOkHttpCanTake() {
        assertNull(RxRequest("GET", "/v1/x").timeout)
        assertEquals(1.milliseconds, RxRequest("GET", "/v1/x", timeout = 1.milliseconds).timeout)
        assertEquals(5.seconds, RxRequest("GET", "/v1/x", timeout = 5.seconds).timeout)
        assertEquals(Int.MAX_VALUE.milliseconds, RxRequest("GET", "/v1/x", timeout = Int.MAX_VALUE.milliseconds).timeout)

        // OkHttp reads 0 ms as "no timeout" and refuses more than Int.MAX_VALUE ms outside RxError.
        val refused = listOf(
            Duration.ZERO,
            500.microseconds,
            (-1).seconds,
            (Int.MAX_VALUE.toLong() + 1).milliseconds,
            Duration.INFINITE,
        )
        for (timeout in refused) {
            val error = assertThrows(IllegalArgumentException::class.java) { RxRequest("GET", "/v1/x", timeout = timeout) }
            assertEquals("RxRequest.timeout must be between 1 ms and ${Int.MAX_VALUE} ms, was $timeout", error.message)
        }
    }

    @Test
    fun pathArgumentsNameExactlyThePlaceholders() {
        RxRequest("POST", "/v1/scheduling/appointments/{uid}/join", pathArguments = mapOf("uid" to "appointment-0001"))
        val mismatches = listOf(
            "/v1/scheduling/appointments/{uid}/join" to emptyMap(),
            "/v1/scheduling/holds" to mapOf("uid" to "appointment-0001"),
            "/v1/scheduling/appointments/{uid}/join" to mapOf("appointment" to "appointment-0001"),
        )
        for ((path, arguments) in mismatches) {
            val error = assertThrows(IllegalArgumentException::class.java) { RxRequest("POST", path, pathArguments = arguments) }
            assertEquals(true, error.message!!.startsWith("RxRequest.pathArguments must name exactly the placeholders of $path"))
        }
    }

    @Test
    fun aPathArgumentIsSentAsOneEncodedSegment() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(204).build())
            server.start()
            testClient(server).send(RxRequest("GET", "/v1/x/{uid}/y", pathArguments = mapOf("uid" to "a b?c#d")))
            assertEquals("/v1/x/a%20b%3Fc%23d/y", server.takeRequest().url.encodedPath)
        }
    }

    @Test
    fun aPathArgumentMustBeOneRealSegment() {
        // OkHttp drops an empty or "." segment and resolves ".." against the one before it, so
        // `appointments/{uid}/cancel` would go to another route; a server can decode %2F or %5C
        // into a separator before it routes.
        for (value in listOf("", ".", "..", "a/b", "a\\b")) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                RxRequest("POST", "/v1/scheduling/appointments/{uid}/cancel", pathArguments = mapOf("uid" to value))
            }
            assertEquals("RxRequest.pathArguments[uid] is not one path segment", error.message)
        }
    }
}
