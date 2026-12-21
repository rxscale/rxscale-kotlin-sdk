package com.rxscale.patient.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class TokenProviderTest {
    /** What a request with a token from [provider] throws, and how many requests reached the server. */
    private fun failureOf(logger: RxLogger? = null, provider: suspend () -> String): Pair<Throwable?, Int> = MockWebServer().use { server ->
        server.enqueue(MockResponse.Builder().code(200).body("{}").build())
        server.start()
        var failure: Throwable? = null
        runTest {
            val auth = RxAuth.Token(headerName = "X-RxScale-Booking-Token", scheme = null, tokens = RxTokenCache(provider))
            failure = runCatching { testClient(server, logger = logger).send(RxRequest("GET", "/v1/conformance", auth = auth)) }.exceptionOrNull()
        }
        failure to server.requestCount
    }

    @Test
    fun aProviderFailureIsLoggedLikeEveryOtherFailedRequest() {
        val failures = listOf<suspend () -> String>(
            { throw IOException("the backend for tok-7f3a9c answered 500") },
            { "tok-7f3a9c\nX-Injected: 1" },
        )
        for (provider in failures) {
            val logger = RecordingLogger()
            failureOf(logger, provider)
            assertEquals(
                "one http_error with the case name, no message and no token",
                listOf(RxLogEvent("http_error", RxLogLevel.WARNING, mapOf("method" to "GET", "status" to "token_provider", "error" to "tokenProvider"))),
                logger.events,
            )
        }
    }

    @Test
    fun aProviderThatThrowsFailsTheCallWithTokenProvider() {
        val thrown = listOf(
            IOException("the backend answered 500"),
            IllegalStateException("no signed-in patient"),
            RxError.NotFound(),
        )
        for (exception in thrown) {
            val (failure, requests) = failureOf { throw exception }
            assertTrue("$exception becomes RxError.TokenProvider: $failure", failure is RxError.TokenProvider)
            assertEquals("the provider's exception is the cause", exception.javaClass, failure!!.cause?.javaClass)
            assertEquals(exception.message, failure.cause?.message)
            assertEquals("nothing is sent without a token", 0, requests)
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aCancelledCallIsNotLoggedAsAFailure() = runTest {
        MockWebServer().use { server ->
            server.start()
            val logger = RecordingLogger()
            val auth = RxAuth.Token(headerName = "X-RxScale-Booking-Token", scheme = null, tokens = RxTokenCache { awaitCancellation() })
            val call = async { testClient(server, logger = logger).send(RxRequest("GET", "/v1/conformance", auth = auth)) }
            runCurrent()
            call.cancel()
            val failure = runCatching { call.await() }.exceptionOrNull()

            assertTrue("the caller's own cancellation stays a cancellation: $failure", failure is CancellationException)
            assertEquals("and no http_error is logged for it", emptyList<RxLogEvent>(), logger.events)
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun aTimeoutInsideTheProviderIsTokenProviderNotACancellation() {
        val (failure, requests) = failureOf { withTimeout(1) { awaitCancellation() } }
        assertTrue("the caller was not cancelled, so it gets an RxError: $failure", failure is RxError.TokenProvider)
        assertEquals(0, requests)
    }

    @Test
    fun aTokenAnHttpHeaderCannotCarryIsRefusedWithoutItsText() {
        val secret = "tok-7f3a9c"
        val tokens = listOf("$secret\nX-Injected: 1", "$secret\r", "$secret\u0000", "$secret-é", "$secret\u007f")
        for (token in tokens) {
            val (failure, requests) = failureOf { token }
            assertTrue("an unusable token is the provider's failure: $failure", failure is RxError.TokenProvider)
            val texts = listOf(failure!!.message.orEmpty(), failure.toString(), failure.stackTraceToString())
            texts.forEach { assertFalse("the token stays out of the error: $it", secret in it) }
            assertEquals("nothing is sent with the token", 0, requests)
        }
    }

    @Test
    fun aTokenWithSpacesOrTabsIsSent() {
        val (failure, requests) = failureOf { "opaque token\twith spaces" }
        assertEquals(null, failure)
        assertEquals(1, requests)
    }
}
