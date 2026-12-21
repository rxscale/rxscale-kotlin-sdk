package com.rxscale.patient.video.waitingroom

import com.rxscale.patient.core.JoinPayload
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxJoinPayloads
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import java.util.Base64
import java.util.concurrent.TimeUnit

@Serializable
internal data class ClientFixture(
    val scenario: String,
    val kind: String,
    val jwts: Map<String, JsonObject> = emptyMap(),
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

/** Every fixture of the waiting-room area, as raw JSON, read from the copy in the test resources. */
internal fun loadWaitingRoomFixtures(): Map<String, JsonObject> {
    val url = requireNotNull(ClientFixture::class.java.classLoader?.getResource("conformance/waiting-room")) {
        "no waiting-room conformance fixtures in the test resources"
    }
    return File(url.toURI()).listFiles { file -> file.extension == "json" }.orEmpty()
        .sortedBy { it.name }
        .associate { it.nameWithoutExtension to strict.parseToJsonElement(it.readText()).jsonObject }
}

internal fun JsonObject.kind(): String = getValue("kind").jsonPrimitive.content

/** Runs the fixture [name]; the waiting-room area has client fixtures only. */
internal fun runWaitingRoomFixture(name: String, fixture: JsonObject) {
    when (val kind = fixture.kind()) {
        "client" -> runClientFixture(name, strict.decodeFromJsonElement(ClientFixture.serializer(), fixture))
        else -> error("$name: unknown fixture kind $kind")
    }
}

internal fun runWaitingRoomFixtures(vararg names: String) {
    val all = loadWaitingRoomFixtures()
    for (name in names) {
        runWaitingRoomFixture(name, requireNotNull(all[name]) { "fixture $name is missing" })
    }
}

internal class RecordingLogger : RxLogger {
    val events = mutableListOf<RxLogEvent>()

    override fun log(event: RxLogEvent) {
        synchronized(events) { events += event }
    }
}

private val encoder = Base64.getUrlEncoder().withoutPadding()

/** A JWT with [claims] and a placeholder signature: the tests only need its claims. */
internal fun testJwt(claims: JsonObject): String =
    "${encoder.encodeToString("""{"alg":"HS256","typ":"JWT"}""".encodeToByteArray())}." +
        "${encoder.encodeToString(claims.toString().encodeToByteArray())}.c2lnbmF0dXJl"

private fun JsonElement.substitute(jwts: Map<String, String>): JsonElement = when (this) {
    is JsonObject -> JsonObject(mapValues { it.value.substitute(jwts) })
    is JsonArray -> JsonArray(map { it.substitute(jwts) })
    is JsonPrimitive -> if (isString && content.startsWith("\$jwt:")) {
        JsonPrimitive(requireNotNull(jwts[content.removePrefix("\$jwt:")]) { "no jwt named $content" })
    }
    else {
        this
    }
}

private fun FixtureResponse.toMockResponse(jwts: Map<String, String>): MockResponse {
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
            builder.body(json.substitute(jwts).toString())
        }
        text != null -> builder.body(text)
    }
    return builder.build()
}

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun String?.toJson(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull

internal fun entryFrom(json: JsonObject): WaitingRoomEntry =
    WaitingRoomEntry(queueUid = json.string("queueUid")!!, visitReason = json.string("visitReason"))

internal fun WaitingRoomEntry.toFixtureJson(): JsonObject = buildJsonObject {
    put("queueUid", queueUid)
    put("visitReason", visitReason.toJson())
}

internal fun WaitingRoomStatus.toFixtureJson(): JsonObject = buildJsonObject {
    when (val status = this@toFixtureJson) {
        is WaitingRoomStatus.Waiting -> {
            put("case", "waiting")
            put("position", status.position)
            put("estimatedWaitMinutes", status.estimatedWaitMinutes)
            put("doctorsOnline", status.doctorsOnline)
        }
        WaitingRoomStatus.Allocated -> put("case", "allocated")
        WaitingRoomStatus.TimedOut -> put("case", "timedOut")
        WaitingRoomStatus.Cancelled -> put("case", "cancelled")
    }
}

internal fun WaitingRoomPhone.toFixtureJson(): JsonObject = buildJsonObject {
    put("hasPhone", hasPhone)
    put("maskedNumber", maskedNumber.toJson())
}

internal fun OnlineDoctor.toFixtureJson(): JsonObject = buildJsonObject {
    put("uid", uid)
    put("displayName", displayName.toJson())
}

internal fun JoinPayload.toFixtureJson(): JsonObject = buildJsonObject {
    put("roomName", roomName)
    put("token", token)
    put("expiresAt", expiresAt.epochSecond)
    put("serverUrl", serverUrl)
    put("displayTitle", displayTitle.toJson())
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

private suspend fun WaitingRoomClient.call(step: Step): JsonElement {
    val args = step.args
    return when (step.call) {
        "register" -> register(
            shopUid = args.string("shopUid")!!,
            patientProfileUid = args.string("patientProfileUid")!!,
            preferredDoctorUid = args.string("preferredDoctorUid"),
            visitReason = args.string("visitReason"),
        ).toFixtureJson()
        "status" -> status(entryFrom(args.getValue("entry").jsonObject)).toFixtureJson()
        // A flow: the step's result is its first status. A read that fails with an error that can
        // pass is not a result; the flow goes on.
        "updates" -> updates(entryFrom(args.getValue("entry").jsonObject)).first().toFixtureJson()
        "joinPayload" -> joinPayload(entryFrom(args.getValue("entry").jsonObject)).toFixtureJson()
        "leave" -> {
            leave(entryFrom(args.getValue("entry").jsonObject))
            JsonNull
        }
        "phone" -> phone(entryFrom(args.getValue("entry").jsonObject)).toFixtureJson()
        "setPhone" -> {
            setPhone(entryFrom(args.getValue("entry").jsonObject), args.string("phoneNumber")!!)
            JsonNull
        }
        "onlineDoctors" -> JsonArray(onlineDoctors(args.string("shopUid")!!).map { it.toFixtureJson() })
        else -> error("unknown call ${step.call}")
    }
}

private fun JsonElement.strings(): List<String> = when (this) {
    is JsonObject -> values.flatMap { it.strings() }
    is JsonArray -> flatMap { it.strings() }
    is JsonPrimitive -> if (isString) listOf(content) else emptyList()
}

private val ALLOWED_EVENT_ATTRIBUTES = setOf("method", "status", "attempt", "error")
private const val BOOKING_HEADER = "X-RxScale-Booking-Token"

private fun RecordedRequest.route(): String = "$method ${url.encodedPath}"

/** Runs [fixture] against a mock server through a real [WaitingRoomClient] and checks every expected value. */
internal fun runClientFixture(name: String, fixture: ClientFixture): Unit = runTest {
    val context = "$name: ${fixture.scenario}"
    val jwts = fixture.jwts.mapValues { testJwt(it.value) }
    val queues = fixture.routes.mapValues { ArrayDeque(it.value) }
    MockWebServer().use { server ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val queue = queues[request.route()]
                return synchronized(queues) { queue?.removeFirstOrNull() }?.toMockResponse(jwts)
                    ?: MockResponse.Builder().code(599).body("no response left for ${request.route()}").build()
            }
        }
        server.start()
        val logger = RecordingLogger()
        val http = RxHttpClient(server.url("/").toString(), logger)
        // In the foreground, with the polling's 15 s on the test's virtual clock.
        val client = WaitingRoomClient(
            http,
            RxJoinPayloads(http, logger),
            foreground = MutableStateFlow(true),
            timeSource = testScheduler.timeSource,
        )

        fixture.steps.forEachIndexed { index, step ->
            val expected = step.result.substitute(jwts)
            val actual = try {
                buildJsonObject { put("value", client.call(step)) }
            }
            catch (error: RxError) {
                buildJsonObject { put("error", error.toFixtureJson()) }
            }
            assertEquals("$context: step $index (${step.call}) result", expected, actual)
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
                assertFalse("$where: the waiting room never sends a booking token", expected.bookingToken)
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
        val sensitive = (
            fixture.steps.flatMap { it.args.strings() } +
                fixture.jwts.values.flatMap { it.strings() } +
                jwts.values +
                fixture.routes.values.flatten().flatMap { it.json?.strings().orEmpty() }
            ).filter { it.length >= 4 }.toSet()
        for (event in logger.events) {
            assertTrue("$context: attributes of ${event.name}", ALLOWED_EVENT_ATTRIBUTES.containsAll(event.attributes.keys))
            val text = event.attributes.values.joinToString(" ")
            assertFalse("$context: ${event.name} leaks a path: $text", "/v1/" in text)
            sensitive.forEach { assertFalse("$context: ${event.name} leaks \"$it\"", it in text || it in event.name) }
        }
    }
}
