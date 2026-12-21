package com.rxscale.patient.core

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ErrorMappingTest {
    @Test
    fun decodesEveryErrorShape() {
        val fixtures = loadFixtures("core").filterValues { it.kind == "error" }
        fixtures.forEach { (name, fixture) -> runFixture(name, fixture) }

        val cases = fixtures.values.mapNotNull { it.expected.result["error"]?.jsonObject?.get("case")?.jsonPrimitive?.content }.toSet()
        assertEquals(
            "every RxError case a response can produce has an error fixture",
            setOf(
                "network", "timeout", "rateLimited", "notFound", "validation",
                "conflict", "paymentRequired", "server", "unauthorized", "featureUnavailable",
            ),
            cases,
        )
        val shapes = setOf(
            "error-400-field-map", "error-400-message-list", "error-400-message-string",
            "error-401-code-description", "error-403-feature", "error-429-html-retry-after",
        )
        assertEquals("the five body shapes plus an HTML 429 are covered", shapes, shapes.intersect(fixtures.keys))
    }

    /** The [RxError.Network] a request fails with when every attempt meets a closed connection. */
    private fun networkErrorOf(request: RxRequest): Pair<RxError.Network, String> = MockWebServer().use { server ->
        repeat(3) { server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()) }
        server.start()
        var error: Throwable? = null
        runTest { error = runCatching { testClient(server).send(request) }.exceptionOrNull() }
        assertTrue("a broken connection is Network: $error", error is RxError.Network)
        error as RxError.Network to server.takeRequest().url.encodedPath
    }

    @Test
    fun aNetworkFailureNamesTheMethodAndPathButNotTheQuery() {
        val (error, _) = networkErrorOf(RxRequest("GET", "/v1/scheduling/appointment-types", query = mapOf("shop_uid" to "shop-7c1e")))

        assertEquals("The network request failed: GET /v1/scheduling/appointment-types", error.message)
        listOf(error.toString(), error.stackTraceToString()).forEach {
            assertFalse("the query stays out of the error: $it", "shop-7c1e" in it || "shop_uid" in it)
        }
        assertEquals("an app can still build one for its own tests", "The network request failed", RxError.Network(IOException()).message)
    }

    @Test
    fun aNetworkFailureNamesThePathTemplateNotItsArguments() {
        val request = RxRequest("GET", "/v1/patient/meeting-rooms/{room}/display-title", pathArguments = mapOf("room" to "room-7c1e"))
        val (error, sentPath) = networkErrorOf(request)

        assertEquals("The network request failed: GET /v1/patient/meeting-rooms/{room}/display-title", error.message)
        listOf(error.toString(), error.stackTraceToString()).forEach {
            assertFalse("the room name stays out of the error: $it", "room-7c1e" in it)
        }
        assertEquals("the server still gets the room in the path", "/v1/patient/meeting-rooms/room-7c1e/display-title", sentPath)
    }

    @Test
    fun keepsTheServerMessageOfAConflict() {
        val error = mapHttpError(409, null, """{"error": "This time slot is already taken."}""".encodeToByteArray())
        assertEquals("This time slot is already taken.", (error as RxError.Conflict).message)
    }
}
