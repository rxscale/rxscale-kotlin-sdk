package com.rxscale.patient.core

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.time.Duration

@Serializable
internal data class Fixture(
    val scenario: String,
    val kind: String,
    val request: FixtureRequest = FixtureRequest(),
    val calls: Int = 1,
    val tokens: List<FixtureToken> = emptyList(),
    val responses: List<FixtureResponse>,
    val expected: FixtureExpected,
)

@Serializable
internal data class FixtureRequest(val method: String = "GET", val headers: Map<String, String> = emptyMap())

@Serializable
internal data class FixtureToken(val expiresIn: Long?)

@Serializable
internal data class FixtureResponse(
    val status: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val json: JsonElement? = null,
    val text: String? = null,
    val transport: String? = null,
)

@Serializable
internal data class FixtureExpected(
    val requests: Int,
    val backoff: List<Double>? = null,
    val providerCalls: Int? = null,
    val sentTokens: List<Int>? = null,
    val result: JsonObject,
)

private val strict = Json { ignoreUnknownKeys = false }

/** Every fixture of [area], read from the copy in the test resources. */
internal fun loadFixtures(area: String): Map<String, Fixture> {
    val url = requireNotNull(Fixture::class.java.classLoader?.getResource("conformance/$area")) {
        "no conformance fixtures for $area in the test resources"
    }
    return File(url.toURI()).listFiles { file -> file.extension == "json" }.orEmpty()
        .sortedBy { it.name }
        .associate { it.nameWithoutExtension to strict.decodeFromString(Fixture.serializer(), it.readText()) }
}

/** The fake clock of every test: tokens expire relative to it, and it never moves. */
internal const val NOW_EPOCH_SECONDS: Long = 1_800_000_000

/** A JWT with a placeholder signature; [id] keeps tokens with the same [exp] apart. */
internal fun jwt(exp: Long?, id: Int = 0): String {
    val encoder = Base64.getUrlEncoder().withoutPadding()
    val header = encoder.encodeToString("""{"alg":"HS256","typ":"JWT"}""".encodeToByteArray())
    val claims = if (exp == null) """{"sub":"patient","jti":"$id"}""" else """{"sub":"patient","jti":"$id","exp":$exp}"""
    return "$header.${encoder.encodeToString(claims.encodeToByteArray())}.c2lnbmF0dXJl"
}

internal class FakeClientInfo(
    override val appId: String = "com.example.app",
    override val appVersion: String = "1.0.0",
    override val osVersion: String = "14",
    override val languageTag: String = "en-US",
) : ClientInfo

internal class RecordingLogger : RxLogger {
    val events = mutableListOf<RxLogEvent>()

    override fun log(event: RxLogEvent) {
        synchronized(events) { events += event }
    }
}

internal fun testOkHttp(): OkHttpClient = RxHttpClient.defaultOkHttp().newBuilder()
    .readTimeout(300, TimeUnit.MILLISECONDS)
    .build()

internal fun testClient(
    server: MockWebServer,
    info: ClientInfo = FakeClientInfo(),
    logger: RxLogger? = null,
    sleeps: MutableList<Duration> = mutableListOf(),
): RxHttpClient = RxHttpClient(
    baseUrl = server.url("/"),
    okHttp = testOkHttp(),
    sdkVersion = BuildConfig.SDK_VERSION,
    clientInfo = info,
    logger = logger,
    sleep = { sleeps += it },
)

private fun FixtureResponse.toMockResponse(): MockResponse {
    val builder = MockResponse.Builder()
    when (transport) {
        null -> Unit
        "disconnect" -> return builder.onResponseStart(SocketEffect.CloseSocket()).build()
        "timeout" -> return builder.onResponseStart(SocketEffect.Stall).build()
        else -> error("unknown transport $transport")
    }
    builder.code(requireNotNull(status) { "a response needs a status or a transport" })
    headers.forEach { (name, value) -> builder.setHeader(name, value) }
    when {
        json != null -> {
            if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                builder.setHeader("Content-Type", "application/json")
            }
            builder.body(json.toString())
        }
        text != null -> builder.body(text)
    }
    return builder.build()
}

/** An [RxError] in the fixtures' notation, e.g. `{"case": "server", "status": 502}`. */
internal fun RxError.toFixtureJson(): JsonObject = buildJsonObject {
    when (val error = this@toFixtureJson) {
        is RxError.Network -> put("case", "network")
        is RxError.Timeout -> put("case", "timeout")
        is RxError.RateLimited -> {
            put("case", "rateLimited")
            put("retryAfter", error.retryAfter?.inWholeSeconds?.let(::JsonPrimitive) ?: JsonNull)
        }
        is RxError.NotFound -> put("case", "notFound")
        is RxError.Validation -> {
            put("case", "validation")
            putJsonObject("fields") {
                error.fields.forEach { (field, messages) ->
                    putJsonArray(field) { messages.forEach { add(JsonPrimitive(it)) } }
                }
            }
            putJsonArray("messages") { error.messages.forEach { add(JsonPrimitive(it)) } }
        }
        is RxError.Conflict -> {
            put("case", "conflict")
            put("message", error.message)
        }
        is RxError.PaymentRequired -> put("case", "paymentRequired")
        is RxError.Server -> {
            put("case", "server")
            put("status", error.status)
        }
        is RxError.Unauthorized -> {
            put("case", "unauthorized")
            put("code", error.code?.let(::JsonPrimitive) ?: JsonNull)
        }
        is RxError.FeatureUnavailable -> {
            put("case", "featureUnavailable")
            put("feature", error.feature)
        }
        is RxError.TokenProvider -> put("case", "tokenProvider")
    }
}

private val ALLOWED_EVENT_ATTRIBUTES = setOf("method", "status", "attempt", "error")

/**
 * Runs [fixture] against a mock server through a real [RxHttpClient] and checks every expected
 * value: the result, the request count, the backoff, the provider calls, the token each request
 * carried, the method and body of every attempt, and that no log event carries a path or token.
 */
internal fun runFixture(name: String, fixture: Fixture): Unit = runTest {
    val context = "$name: ${fixture.scenario}"
    val queue = ArrayDeque(fixture.responses)
    MockWebServer().use { server ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                synchronized(queue) { queue.removeFirstOrNull() }?.toMockResponse()
                    ?: MockResponse.Builder().code(599).body("no response left in the fixture").build()
        }
        server.start()
        val sleeps = mutableListOf<Duration>()
        val logger = RecordingLogger()
        val client = testClient(server, logger = logger, sleeps = sleeps)

        val tokens = fixture.tokens.mapIndexed { index, token ->
            token.expiresIn?.let { jwt(NOW_EPOCH_SECONDS + it, id = index) } ?: "opaque-token-$index"
        }
        var providerCalls = 0
        val auth = if (fixture.kind == "token") {
            val cache = RxTokenCache(provider = { tokens[providerCalls++] }, nowEpochSeconds = { NOW_EPOCH_SECONDS })
            RxAuth.Token(headerName = "X-RxScale-Booking-Token", scheme = null, tokens = cache)
        }
        else {
            RxAuth.None
        }
        val method = fixture.request.method
        val body = if (method in setOf("POST", "PUT", "PATCH")) RxRequestBody.json("{}") else null

        var result: JsonObject = JsonObject(emptyMap())
        repeat(fixture.calls) {
            result = try {
                val response = client.send(
                    RxRequest(method, "/v1/conformance", headers = fixture.request.headers, body = body, auth = auth),
                )
                buildJsonObject { put("status", response.status) }
            }
            catch (error: RxError) {
                buildJsonObject { put("error", error.toFixtureJson()) }
            }
        }

        assertEquals("$context: result", fixture.expected.result, result)
        assertEquals("$context: requests", fixture.expected.requests, server.requestCount)
        fixture.expected.backoff?.let { expected ->
            assertEquals("$context: backoff", expected, sleeps.map { it.inWholeMilliseconds / 1000.0 })
        }
        fixture.expected.providerCalls?.let { assertEquals("$context: provider calls", it, providerCalls) }
        val recorded = List(server.requestCount) { server.takeRequest(1, TimeUnit.SECONDS) }
        fixture.expected.sentTokens?.let { expected ->
            val sent = recorded.map { tokens.indexOf(it?.headers?.get("X-RxScale-Booking-Token")) }
            assertEquals("$context: sent tokens", expected, sent)
        }
        recorded.forEach { assertEquals("$context: method", method, it?.method) }
        if (body != null) {
            recorded.forEach { assertEquals("$context: every attempt sends the body", "{}", it?.body?.utf8()) }
        }
        for (event in logger.events) {
            assertEquals("$context: event attributes of ${event.name}", true, ALLOWED_EVENT_ATTRIBUTES.containsAll(event.attributes.keys))
            val values = event.attributes.values.joinToString(" ")
            assertEquals("$context: event leaks a path or token: $values", false, "/v1/" in values || tokens.any { it in values })
        }
    }
}
