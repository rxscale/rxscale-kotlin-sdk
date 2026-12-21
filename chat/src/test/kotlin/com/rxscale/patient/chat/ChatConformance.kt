package com.rxscale.patient.chat

import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@Serializable
internal data class ChatFixture(
    val scenario: String,
    val kind: String,
    val jwts: Map<String, JsonObject> = emptyMap(),
    val invites: List<Invite> = emptyList(),
    val steps: List<Step>,
    val routes: Map<String, List<FixtureResponse>>,
    val expected: Expected,
)

/** What the chat token provider returns for one call: an invite [token], or it throws ([fails]). */
@Serializable
internal data class Invite(val token: String? = null, val fails: Boolean = false)

@Serializable
internal data class Step(val call: String, val args: JsonObject, val result: JsonObject)

@Serializable
internal data class FixtureResponse(
    val status: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val json: JsonElement? = null,
    val text: String? = null,
    val transport: String? = null,
)

@Serializable
internal data class Expected(
    val requests: List<ExpectedRequest>,
    val chatTokenProviderCalls: List<String>,
    val events: List<ExpectedEvent> = emptyList(),
)

@Serializable
internal data class ExpectedRequest(
    val route: String,
    val bookingToken: Boolean,
    val query: Map<String, String>? = null,
    val headers: Map<String, String?> = emptyMap(),
    val json: JsonElement? = null,
    val text: String? = null,
)

@Serializable
internal data class ExpectedEvent(val name: String, val level: String, val attributes: Map<String, String> = emptyMap())

private val strict = Json { ignoreUnknownKeys = false }

/** Every fixture of the chat area, as raw JSON, read from the copy in the test resources. */
internal fun loadChatFixtures(): Map<String, JsonObject> {
    val url = requireNotNull(ChatFixture::class.java.classLoader?.getResource("conformance/chat")) {
        "no chat conformance fixtures in the test resources"
    }
    return File(url.toURI()).listFiles { file -> file.extension == "json" }.orEmpty()
        .sortedBy { it.name }
        .associate { it.nameWithoutExtension to strict.parseToJsonElement(it.readText()).jsonObject }
}

internal fun JsonObject.kind(): String = getValue("kind").jsonPrimitive.content

/** Runs the fixture [name]; the chat area has client fixtures only. */
internal fun runChatFixture(name: String, fixture: JsonObject) {
    when (val kind = fixture.kind()) {
        "client" -> runClientFixture(name, strict.decodeFromJsonElement(ChatFixture.serializer(), fixture))
        else -> error("$name: unknown fixture kind $kind")
    }
}

internal fun runChatFixtures(vararg names: String) {
    val all = loadChatFixtures()
    for (name in names) {
        runChatFixture(name, requireNotNull(all[name]) { "fixture $name is missing" })
    }
}

internal class RecordingLogger : RxLogger {
    val events = mutableListOf<RxLogEvent>()

    override fun log(event: RxLogEvent) {
        synchronized(events) { events += event }
    }

    fun snapshot(): List<RxLogEvent> = synchronized(events) { events.toList() }
}

private val encoder = Base64.getUrlEncoder().withoutPadding()

/** A JWT with [claims] and a placeholder signature: the tests only need its claims. */
internal fun testJwt(claims: JsonObject): String =
    "${encoder.encodeToString("""{"alg":"HS256","typ":"JWT"}""".encodeToByteArray())}." +
        "${encoder.encodeToString(claims.toString().encodeToByteArray())}.c2lnbmF0dXJl"

private val JWT_REFERENCE = Regex("\\\$jwt:([a-z]+)")

/** [text] with every `$jwt:<name>` replaced by that JWT. */
private fun String.withJwts(jwts: Map<String, String>): String =
    JWT_REFERENCE.replace(this) { requireNotNull(jwts[it.groupValues[1]]) { "no jwt named ${it.value}" } }

private fun JsonElement.substitute(jwts: Map<String, String>): JsonElement = when (this) {
    is JsonObject -> JsonObject(mapValues { it.value.substitute(jwts) })
    is JsonArray -> JsonArray(map { it.substitute(jwts) })
    is JsonPrimitive -> if (isString) JsonPrimitive(content.withJwts(jwts)) else this
}

private const val REQUEST_FIELD = "\$request:"

/** [this] with every string `$request:<field>` replaced by that string field of the request's JSON body. */
private fun JsonElement.echo(request: JsonObject?): JsonElement = when (this) {
    is JsonObject -> JsonObject(mapValues { it.value.echo(request) })
    is JsonArray -> JsonArray(map { it.echo(request) })
    is JsonPrimitive -> if (isString && content.startsWith(REQUEST_FIELD)) {
        requireNotNull(request?.get(content.removePrefix(REQUEST_FIELD))) { "the request has no field for $content" }
    }
    else {
        this
    }
}

private fun FixtureResponse.toMockResponse(jwts: Map<String, String>, request: RecordedRequest): MockResponse {
    val builder = MockResponse.Builder()
    when (transport) {
        null -> Unit
        "disconnect" -> return builder.onResponseStart(SocketEffect.CloseSocket()).build()
        else -> error("unsupported transport $transport")
    }
    builder.code(requireNotNull(status) { "a response needs a status or a transport" })
    headers.forEach { (name, value) -> builder.setHeader(name, value) }
    when {
        json != null -> {
            if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                builder.setHeader("Content-Type", "application/json")
            }
            val sent = runCatching { Json.parseToJsonElement(request.body?.utf8().orEmpty()) as? JsonObject }.getOrNull()
            builder.body(json.substitute(jwts).echo(sent).toString())
        }
        text != null -> builder.body(text)
    }
    return builder.build()
}

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun String?.toJson(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull

internal fun ChatSession.toFixtureJson(): JsonObject = buildJsonObject {
    put("conversationUid", conversationUid)
    put("expiresAt", expiresAt.epochSecond)
}

internal fun ChatMessage.toFixtureJson(): JsonObject = buildJsonObject {
    put("uid", uid.toJson())
    put("sequenceNumber", sequenceNumber?.let(::JsonPrimitive) ?: JsonNull)
    put("sender", sender.name.lowercase())
    put("body", body)
    put("isDeleted", isDeleted)
    put("createdAt", createdAt.epochSecond)
    put("clientMessageUuid", clientMessageUuid.toJson())
    put("delivery", delivery.name.lowercase())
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

private suspend fun ChatClient.call(step: Step): JsonElement {
    val args = step.args
    val conversation = args.string("conversationUid")!!
    return withTimeout(20.seconds) {
        when (step.call) {
            "open" -> open(conversation).toFixtureJson()
            "messages" -> JsonArray(messages(conversation).first().map { it.toFixtureJson() })
            "send" -> send(conversation, args.string("text")!!).toFixtureJson()
            "retry" -> {
                val failed = requireNotNull(pendingMessages(conversation).lastOrNull { it.delivery == ChatDelivery.FAILED }) {
                    "retry: no failed send to retry"
                }
                retry(conversation, failed).toFixtureJson()
            }
            "markRead" -> {
                markRead(conversation, args.getValue("upTo").jsonPrimitive.long)
                JsonNull
            }
            "typing" -> {
                typing(conversation)
                JsonNull
            }
            "typingStatus" -> JsonPrimitive(typingStatus(conversation).first())
            else -> error("unknown call ${step.call}")
        }
    }
}

private fun JsonElement.strings(): List<String> = when (this) {
    is JsonObject -> values.flatMap { it.strings() }
    is JsonArray -> flatMap { it.strings() }
    is JsonPrimitive -> if (isString) listOf(content) else emptyList()
}

/** The message texts in [json]: the `body` fields of the server's messages and the `text` of the steps. */
private fun JsonElement.texts(): List<String> = when (this) {
    is JsonObject -> entries.flatMap { (key, value) ->
        if ((key == "body" || key == "text") && value is JsonPrimitive && value.isString) listOf(value.content) else value.texts()
    }
    is JsonArray -> flatMap { it.texts() }
    is JsonPrimitive -> emptyList()
}

private val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
private val UUID_PLACEHOLDER = Regex("^<uuid:([a-z0-9]+)>$")
private val ALLOWED_EVENT_ATTRIBUTES = setOf("method", "status", "attempt", "error")
private const val BOOKING_HEADER = "X-RxScale-Booking-Token"

/**
 * Checks that [actual] is [expected], where a string `<uuid:x>` stands for a lower-case UUID v4:
 * the same label is the same value everywhere in the fixture, different labels are different values.
 */
private fun assertMatches(where: String, expected: JsonElement, actual: JsonElement, labels: MutableMap<String, String>) {
    val placeholder = (expected as? JsonPrimitive)?.takeIf { it.isString }?.let { UUID_PLACEHOLDER.matchEntire(it.content) }
    when {
        placeholder != null -> assertUuid(where, placeholder.groupValues[1], (actual as? JsonPrimitive)?.takeIf { it.isString }?.content, labels)
        expected is JsonObject && actual is JsonObject -> {
            assertEquals("$where: keys", expected.keys, actual.keys)
            expected.forEach { (key, value) -> assertMatches("$where.$key", value, actual.getValue(key), labels) }
        }
        expected is JsonArray && actual is JsonArray -> {
            assertEquals("$where: size", expected.size, actual.size)
            expected.zip(actual).forEachIndexed { index, (e, a) -> assertMatches("$where[$index]", e, a, labels) }
        }
        else -> assertEquals(where, expected, actual)
    }
}

private fun assertUuid(where: String, label: String, actual: String?, labels: MutableMap<String, String>) {
    assertTrue("$where: a lower-case UUID v4: $actual", actual != null && UUID_V4.matches(actual))
    val known = labels.getOrPut(label) { actual!! }
    assertEquals("$where: the uuid labelled $label", known, actual)
    assertEquals("$where: each label is its own uuid", 1, labels.count { it.value == actual })
}

private fun RecordedRequest.route(): String = "$method ${url.encodedPath}"

/** The text of [error] and of every cause: what a crash report or a log line would show. */
internal fun errorTexts(error: Throwable): String = generateSequence(error) { it.cause }
    .joinToString("\n") { "${it.message} | $it" }

/**
 * Runs [fixture] against a mock server through a real [ChatClient] whose chat token provider
 * returns the fixture's invites, and checks every expected value.
 */
internal fun runClientFixture(name: String, fixture: ChatFixture): Unit = runBlocking {
    val context = "$name: ${fixture.scenario}"
    val jwts = fixture.jwts.mapValues { testJwt(it.value) }
    val queues = fixture.routes.mapValues { ArrayDeque(it.value) }
    val invites = ArrayDeque(fixture.invites)
    val providerCalls = mutableListOf<String>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    MockWebServer().use { server ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val queue = queues[request.route()]
                return synchronized(queues) { queue?.removeFirstOrNull() }?.toMockResponse(jwts, request)
                    ?: MockResponse.Builder().code(599).body("no response left for ${request.route()}").build()
            }
        }
        server.start()
        val logger = RecordingLogger()
        val http = RxHttpClient(server.url("/").toString(), logger)
        val provider: suspend (String) -> String = { conversationUid ->
            val next = synchronized(providerCalls) {
                providerCalls += conversationUid
                invites.removeFirstOrNull()
            }
            when {
                next == null -> fail("$context: the provider was asked more often than the fixture has invites")
                next.fails -> throw IOException("The app's backend did not answer")
            }
            next!!.token!!
        }
        val client = ChatClient(http, provider, logger, foreground = flowOf(true), timeSource = TimeSource.Monotonic, scope = scope)

        val secrets = (
            fixture.invites.mapNotNull { it.token } + jwts.values +
                fixture.steps.flatMap { it.args.texts() + listOfNotNull(it.args.string("conversationUid")) } +
                fixture.routes.values.flatten().flatMap { it.json?.texts().orEmpty() }
            ).filter { it.length >= 4 }.toSet()
        val labels = mutableMapOf<String, String>()
        try {
            fixture.steps.forEachIndexed { index, step ->
                val expected = step.result.substitute(jwts)
                val actual = try {
                    buildJsonObject { put("value", client.call(step)) }
                }
                catch (error: RxError) {
                    val text = errorTexts(error)
                    secrets.forEach { assertFalse("$context: step $index: the error's text holds \"$it\": $text", it in text) }
                    buildJsonObject { put("error", error.toFixtureJson()) }
                }
                assertMatches("$context: step $index (${step.call}) result", expected, actual, labels)
            }
        }
        finally {
            scope.cancel()
        }

        assertEquals("$context: chat token provider calls", fixture.expected.chatTokenProviderCalls, synchronized(providerCalls) { providerCalls.toList() })
        val recorded = List(server.requestCount) { requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
        val actualByRoute = recorded.groupBy { it.route() }
        val expectedByRoute = fixture.expected.requests.groupBy { it.route }
        assertEquals(
            "$context: requests per route",
            expectedByRoute.mapValues { it.value.size },
            actualByRoute.mapValues { it.value.size },
        )
        for ((route, expectedRequests) in expectedByRoute) {
            expectedRequests.zip(actualByRoute.getValue(route)).forEachIndexed { index, (expected, actual) ->
                val where = "$context: $route #$index"
                assertFalse("$where: the chat never sends a booking token", expected.bookingToken)
                assertEquals("$where: booking token", null, actual.headers[BOOKING_HEADER])
                val query = (0 until actual.url.querySize).associate { actual.url.queryParameterName(it) to actual.url.queryParameterValue(it) }
                assertEquals("$where: query", expected.query ?: emptyMap<String, String>(), query)
                for ((header, value) in expected.headers) {
                    val sent = actual.headers[header]
                    val placeholder = value?.let { UUID_PLACEHOLDER.matchEntire(it) }
                    when {
                        value == null -> assertEquals("$where: $header must not be sent", null, sent)
                        placeholder != null -> assertUuid("$where: $header", placeholder.groupValues[1], sent, labels)
                        else -> assertEquals("$where: $header", value.withJwts(jwts), sent)
                    }
                }
                val body = actual.body?.utf8() ?: ""
                expected.json?.let { assertMatches("$where: body", it, Json.parseToJsonElement(body), labels) }
                expected.text?.let { assertEquals("$where: body", it, body) }
            }
        }

        val events = logger.snapshot()
        val sdkEvents = events.filterNot { it.name.startsWith("http_") }
            .map { ExpectedEvent(it.name, it.level.name.lowercase(), it.attributes) }
        assertEquals("$context: events", fixture.expected.events, sdkEvents)
        val sensitive = (
            secrets + fixture.steps.flatMap { it.args.strings() } +
                fixture.jwts.values.flatMap { it.strings() } +
                fixture.routes.values.flatten().flatMap { it.json?.strings().orEmpty() }
            )
            // The feature name of the 403 is the area's own word, also in the chat events' names.
            .filter { it.length >= 4 && it != "chat" }.toSet()
        for (event in events) {
            assertTrue("$context: attributes of ${event.name}", ALLOWED_EVENT_ATTRIBUTES.containsAll(event.attributes.keys))
            val text = event.attributes.values.joinToString(" ")
            assertFalse("$context: ${event.name} leaks a path: $text", "/v1/" in text)
            sensitive.forEach { assertFalse("$context: ${event.name} leaks \"$it\"", it in text || it in event.name) }
        }
    }
}
