package com.rxscale.patient.questionnaire

import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogger
import kotlinx.coroutines.test.runTest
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
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
internal data class ClientFixture(
    val scenario: String,
    val kind: String,
    val steps: List<Step>,
    val routes: Map<String, List<FixtureResponse>>,
    val expected: Expected,
)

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
internal data class Expected(val requests: List<ExpectedRequest>, val events: List<ExpectedEvent> = emptyList())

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

/** Every fixture of the anamnesis area, as raw JSON, read from the copy in the test resources. */
internal fun loadAnamnesisFixtures(): Map<String, JsonObject> {
    val url = requireNotNull(ClientFixture::class.java.classLoader?.getResource("conformance/anamnesis")) {
        "no anamnesis conformance fixtures in the test resources"
    }
    return File(url.toURI()).listFiles { file -> file.extension == "json" }.orEmpty()
        .sortedBy { it.name }
        .associate { it.nameWithoutExtension to strict.parseToJsonElement(it.readText()).jsonObject }
}

internal fun JsonObject.kind(): String = getValue("kind").jsonPrimitive.content

/** Runs the fixture [name]; the anamnesis area has client fixtures only. */
internal fun runAnamnesisFixture(name: String, fixture: JsonObject) {
    when (val kind = fixture.kind()) {
        "client" -> runClientFixture(name, strict.decodeFromJsonElement(ClientFixture.serializer(), fixture))
        else -> error("$name: unknown fixture kind $kind")
    }
}

internal fun runAnamnesisFixtures(vararg names: String) {
    val all = loadAnamnesisFixtures()
    for (name in names) {
        runAnamnesisFixture(name, requireNotNull(all[name]) { "fixture $name is missing" })
    }
}

internal class RecordingLogger : RxLogger {
    val events = mutableListOf<RxLogEvent>()

    override fun log(event: RxLogEvent) {
        synchronized(events) { events += event }
    }
}

private fun FixtureResponse.toMockResponse(): MockResponse {
    val builder = MockResponse.Builder()
    when (transport) {
        null -> Unit
        "disconnect" -> return builder.onResponseStart(SocketEffect.CloseSocket()).build()
        "timeout" -> return builder.onResponseStart(SocketEffect.Stall).build()
        else -> error("unsupported transport $transport")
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

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun Questionnaire.toFixtureJson(): JsonObject = buildJsonObject {
    put("model", model)
    put("theme", theme ?: JsonNull)
    put("type", type)
    put("identifier", identifier)
    put("version", version)
}

internal fun QuestionnaireProduct.toFixtureJson(): JsonObject = buildJsonObject {
    put("uid", uid)
    put("displayName", displayName)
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

private suspend fun QuestionnaireClient.call(step: Step): JsonElement {
    val args = step.args
    return when (step.call) {
        "questionnaire" -> questionnaire(args.string("id")!!).toFixtureJson()
        "products" -> JsonArray(products(args.string("questionnaireId")!!).map { it.toFixtureJson() })
        "submit" -> JsonPrimitive(submit(args.string("questionnaireId")!!, args.getValue("data").jsonObject))
        else -> error("unknown call ${step.call}")
    }
}

internal fun JsonElement.strings(): List<String> = when (this) {
    is JsonObject -> values.flatMap { it.strings() }
    is JsonArray -> flatMap { it.strings() }
    is JsonPrimitive -> if (isString) listOf(content) else emptyList()
}

private val ALLOWED_EVENT_ATTRIBUTES = setOf("method", "status", "attempt", "error")
private const val BOOKING_HEADER = "X-RxScale-Booking-Token"

private fun RecordedRequest.route(): String = "$method ${url.encodedPath}"

/** Runs [fixture] against a mock server through a real [QuestionnaireClient] and checks every expected value. */
internal fun runClientFixture(name: String, fixture: ClientFixture): Unit = runTest {
    val context = "$name: ${fixture.scenario}"
    val queues = fixture.routes.mapValues { ArrayDeque(it.value) }
    MockWebServer().use { server ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val queue = queues[request.route()]
                return synchronized(queues) { queue?.removeFirstOrNull() }?.toMockResponse()
                    ?: MockResponse.Builder().code(599).body("no response left for ${request.route()}").build()
            }
        }
        server.start()
        val logger = RecordingLogger()
        val client = QuestionnaireClient(RxHttpClient(server.url("/").toString(), logger))

        fixture.steps.forEachIndexed { index, step ->
            val actual = try {
                buildJsonObject { put("value", client.call(step)) }
            }
            catch (error: RxError) {
                buildJsonObject { put("error", error.toFixtureJson()) }
            }
            assertEquals("$context: step $index (${step.call}) result", step.result, actual)
        }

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
                assertFalse("$where: the questionnaire routes never take a booking token", expected.bookingToken)
                assertEquals("$where: booking token", null, actual.headers[BOOKING_HEADER])
                val query = (0 until actual.url.querySize).associate { actual.url.queryParameterName(it) to actual.url.queryParameterValue(it) }
                assertEquals("$where: query", expected.query ?: emptyMap<String, String>(), query)
                for ((header, value) in expected.headers) {
                    assertEquals("$where: $header", value, actual.headers[header])
                }
                val body = actual.body?.utf8() ?: ""
                expected.json?.let { assertEquals("$where: body", it, Json.parseToJsonElement(body)) }
                expected.text?.let { assertEquals("$where: body", it, body) }
            }
        }

        val sdkEvents = logger.events.filterNot { it.name.startsWith("http_") }
            .map { ExpectedEvent(it.name, it.level.name.lowercase(), it.attributes) }
        assertEquals("$context: events", fixture.expected.events, sdkEvents)
        // The arguments hold the answers; the response bodies the model. No event carries either.
        val sensitive = (
            fixture.steps.flatMap { it.args.strings() } +
                fixture.routes.values.flatten().flatMap { it.json?.strings().orEmpty() }
            ).filter { it.length >= 4 }.toSet()
        for (event in logger.events) {
            assertTrue("$context: attributes of ${event.name}", ALLOWED_EVENT_ATTRIBUTES.containsAll(event.attributes.keys))
            val text = event.attributes.values.joinToString(" ")
            assertFalse("$context: ${event.name} leaks a path: $text", "/v4/" in text)
            sensitive.forEach { assertFalse("$context: ${event.name} leaks \"$it\"", it in text || it in event.name) }
        }
    }
}
