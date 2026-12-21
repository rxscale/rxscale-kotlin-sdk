package com.rxscale.patient.core

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Base64

class JoinPayloadTest {
    private fun token(claims: String): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        return "${encoder.encodeToString("""{"alg":"HS256"}""".encodeToByteArray())}.${encoder.encodeToString(claims.encodeToByteArray())}.c2ln"
    }

    @Test
    fun readsTheVideoHostFromSub() {
        assertEquals("meet.example.com", jwtVideoHost(token("""{"sub":"meet.example.com"}""")))
        assertEquals("meet.example.com:8443", jwtVideoHost(token("""{"sub":"meet.example.com:8443"}""")))
        assertNull("a scheme is not a host", jwtVideoHost(token("""{"sub":"https://meet.example.com"}""")))
        assertNull("a path is not a host", jwtVideoHost(token("""{"sub":"meet.example.com/room"}""")))
        assertNull("user info is not a host", jwtVideoHost(token("""{"sub":"user@meet.example.com"}""")))
        assertNull(jwtVideoHost(token("""{"sub":""}""")))
        assertNull(jwtVideoHost(token("""{"sub":42}""")))
        assertNull(jwtVideoHost(token("""{"room":"room-0001"}""")))
        assertNull(jwtVideoHost("opaque-token"))
    }

    @Test
    fun acceptsOnlyAnHttpsServerUrlWithoutPath() {
        assertEquals("meet.example.com", serverUrlAuthority("https://meet.example.com"))
        assertEquals("meet.example.com", serverUrlAuthority("https://meet.example.com/"))
        assertEquals("meet.example.com:8443", serverUrlAuthority("https://meet.example.com:8443"))
        assertEquals("Meet.Example.com", serverUrlAuthority("HTTPS://Meet.Example.com"))
        assertNull(serverUrlAuthority("http://meet.example.com"))
        assertNull(serverUrlAuthority("https://meet.example.com/jitsi"))
        assertNull(serverUrlAuthority("https://user@meet.example.com"))
        assertNull(serverUrlAuthority("https://"))
        assertNull(serverUrlAuthority("meet.example.com"))
    }

    @Test
    fun comparesHostsWithoutCase() = runTest {
        MockWebServer().use { server ->
            val paths = mutableListOf<String>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath.also { synchronized(paths) { paths += it } }) {
                    "/v1/patient/sdk-config" -> MockResponse.Builder().code(200)
                        .body("""{"video":{"provider":"jitsi","server_url":"https://MEET.example.com"}}""").build()
                    else -> MockResponse.Builder().code(404).body("""{"error":"Resource not found"}""").build()
                }
            }
            server.start()
            val logger = RecordingLogger()
            val resolver = RxJoinPayloads(testClient(server, logger = logger), logger)
            val payload = resolver.resolve("room-0001", token("""{"sub":"meet.example.com"}"""), Instant.ofEpochSecond(NOW_EPOCH_SECONDS))

            assertEquals("https://MEET.example.com", payload?.serverUrl)
            assertNull(payload?.displayTitle)
            assertEquals("one read of the configuration", 1, paths.count { it == "/v1/patient/sdk-config" })
            assertTrue(logger.events.none { it.name == "video_host_mismatch" })
        }
    }

    @Test
    fun skipsTheTitleOfARoomThatIsNoPathSegment() = runTest {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(200)
                    .body("""{"video":{"provider":"jitsi","server_url":"https://meet.example.com"}}""").build()
            }
            server.start()
            val resolver = RxJoinPayloads(testClient(server), null)
            val payload = resolver.resolve("../holds", token("""{"sub":"meet.example.com"}"""), Instant.ofEpochSecond(NOW_EPOCH_SECONDS))

            assertNull(payload?.displayTitle)
            assertEquals("only the configuration is read", 1, server.requestCount)
        }
    }

    @Test
    fun theTitleReadPassesTheRoomAsAnArgumentSoNoErrorNamesIt() {
        val request = RxJoinPayloads.displayTitleRequest("room-0001")
        assertEquals("/v1/patient/meeting-rooms/{room}/display-title", request.path)
        assertEquals(mapOf("room" to "room-0001"), request.pathArguments)
    }

    @Test
    fun toStringLeavesOutTheRoomAndTheToken() {
        val joinToken = token("""{"sub":"meet.example.com","room":"room-0001"}""")
        val payload = JoinPayload("room-0001", joinToken, Instant.ofEpochSecond(NOW_EPOCH_SECONDS), "https://meet.example.com", "Example Clinic")
        val text = payload.toString()
        assertFalse(text, joinToken in text)
        assertFalse("no part of the token either: $text", joinToken.substringBefore('.') in text)
        assertTrue(text, "token=<redacted>" in text)
        // The room name opens the consultation room on the video server, like the token.
        assertFalse(text, "room-0001" in text)
        assertTrue(text, "roomName=<redacted>" in text)
        assertTrue("the other fields stay readable: $text", "serverUrl=https://meet.example.com" in text && "displayTitle=Example Clinic" in text)
        assertEquals("equality still compares the room and the token", payload, payload.copy())
        assertFalse(payload == payload.copy(token = "another-token"))
        assertFalse(payload == payload.copy(roomName = "room-0002"))
    }

    @Serializable
    private class Named(val name: String)

    @Test
    fun aBodyThatDoesNotDecodeIsAServerFailure() {
        val error = runCatching { RxResponse(200, emptyMap(), """{"other":1}""".encodeToByteArray()).decode(Named.serializer()) }
            .exceptionOrNull()
        assertEquals(200, (error as RxError.Server).status)
        val notJson = runCatching { RxResponse(201, emptyMap(), "<html>".encodeToByteArray()).decode(Named.serializer()) }
            .exceptionOrNull()
        assertEquals(201, (notJson as RxError.Server).status)
        assertEquals("Jane", RxResponse(200, emptyMap(), """{"name":"Jane","extra":true}""".encodeToByteArray()).decode(Named.serializer()).name)
    }

    @Test
    fun aClientWithoutAnAppNamesItUnknown() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(204).build())
            server.start()
            RxHttpClient(server.url("/").toString(), logger = null).send(RxRequest("GET", "/v1/x"))
            val request = server.takeRequest()
            assertEquals("RxScaleSDK/${RxScale.sdkVersion} (android unknown; unknown/unknown)", request.headers["User-Agent"])
            assertEquals("android/${RxScale.sdkVersion}", request.headers["X-RxScale-SDK"])
            assertEquals("/v1/x", request.url.encodedPath)
        }
    }
}
