package com.rxscale.patient.scheduling

import com.rxscale.patient.core.JoinPayload
import com.rxscale.patient.core.RxAuth
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxJoinPayloads
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogger
import com.rxscale.patient.core.RxTokenCache
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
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
import java.io.File
import java.time.Instant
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

@Serializable
internal data class JoinWindowFixture(val scenario: String, val kind: String, val cases: List<JoinWindowCase>)

@Serializable
internal data class JoinWindowCase(
    val name: String,
    val start: Long,
    val end: Long?,
    val estimatedDurationMinutes: Int?,
    val now: Long,
    val canJoin: Boolean,
)

private val strict = Json { ignoreUnknownKeys = false }

/** Every fixture of the scheduling area, as raw JSON, read from the copy in the test resources. */
internal fun loadSchedulingFixtures(): Map<String, JsonObject> {
    val url = requireNotNull(ClientFixture::class.java.classLoader?.getResource("conformance/scheduling")) {
        "no scheduling conformance fixtures in the test resources"
    }
    return File(url.toURI()).listFiles { file -> file.extension == "json" }.orEmpty()
        .sortedBy { it.name }
        .associate { it.nameWithoutExtension to strict.parseToJsonElement(it.readText()).jsonObject }
}

internal fun JsonObject.kind(): String = getValue("kind").jsonPrimitive.content

/** Runs the fixture [name] whatever its kind. */
internal fun runSchedulingFixture(name: String, fixture: JsonObject) {
    when (val kind = fixture.kind()) {
        "client" -> runClientFixture(name, strict.decodeFromJsonElement(ClientFixture.serializer(), fixture))
        "join-window" -> runJoinWindowFixture(name, strict.decodeFromJsonElement(JoinWindowFixture.serializer(), fixture))
        else -> error("$name: unknown fixture kind $kind")
    }
}

internal fun runSchedulingFixtures(vararg names: String) {
    val all = loadSchedulingFixtures()
    for (name in names) {
        runSchedulingFixture(name, requireNotNull(all[name]) { "fixture $name is missing" })
    }
}

private class RecordingLogger : RxLogger {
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
        // Never answers: the request's own timeout ends it (5 s for the join's two soft reads).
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

private fun JsonObject.long(key: String): Long? = (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.long

private fun JsonObject.int(key: String): Int? = (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.int

private fun JsonObject.instant(key: String): Instant? = long(key)?.let(Instant::ofEpochSecond)

internal fun slotFrom(json: JsonObject): Slot = Slot(
    doctorUid = json.string("doctorUid")!!,
    doctorName = json.string("doctorName"),
    appointmentTypeUid = json.string("appointmentTypeUid")!!,
    start = json.instant("start")!!,
    end = json.instant("end")!!,
    durationMinutes = json.int("durationMinutes")!!,
    timeZone = json.string("timeZone"),
)

internal fun holdFrom(json: JsonObject): Hold = Hold(
    uid = json.string("uid")!!,
    slot = slotFrom(json.getValue("slot").jsonObject),
    expiresAt = json.instant("expiresAt")!!,
    ttlSeconds = json.int("ttlSeconds")!!,
    status = json.string("status")!!,
    visitReason = json.string("visitReason"),
)

private fun queryFrom(json: JsonObject): SlotQuery = SlotQuery(
    shopUid = json.string("shopUid")!!,
    appointmentTypeUid = json.string("appointmentTypeUid")!!,
    from = json.instant("from")!!,
    to = json.instant("to")!!,
    doctorUid = json.string("doctorUid"),
    timeZone = json.string("timeZone"),
)

private fun Instant?.toJson(): JsonElement = this?.epochSecond?.let(::JsonPrimitive) ?: JsonNull

private fun String?.toJson(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull

private fun Int?.toJson(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull

internal fun AppointmentType.toFixtureJson(): JsonObject = buildJsonObject {
    put("uid", uid)
    put("name", name)
    put("durationMinutes", durationMinutes)
}

internal fun Slot.toFixtureJson(): JsonObject = buildJsonObject {
    put("doctorUid", doctorUid)
    put("doctorName", doctorName.toJson())
    put("appointmentTypeUid", appointmentTypeUid)
    put("start", start.toJson())
    put("end", end.toJson())
    put("durationMinutes", durationMinutes)
    put("timeZone", timeZone.toJson())
}

internal fun Hold.toFixtureJson(): JsonObject = buildJsonObject {
    put("uid", uid)
    put("slot", slot.toFixtureJson())
    put("expiresAt", expiresAt.toJson())
    put("ttlSeconds", ttlSeconds)
    put("status", status)
    put("visitReason", visitReason.toJson())
}

internal fun Appointment.toFixtureJson(): JsonObject = buildJsonObject {
    put("uid", uid)
    put("status", status)
    put("patientProfileUid", patientProfileUid.toJson())
    put("doctorUid", doctorUid)
    put("appointmentTypeUid", appointmentTypeUid.toJson())
    put("start", start.toJson())
    put("end", end.toJson())
    put("estimatedDurationMinutes", estimatedDurationMinutes.toJson())
    put("expiresAt", expiresAt.toJson())
    put("confirmedAt", confirmedAt.toJson())
    put("cancelledAt", cancelledAt.toJson())
    put("cancellationReason", cancellationReason.toJson())
    put("visitReason", visitReason.toJson())
    put("previousAppointmentUid", previousAppointmentUid.toJson())
}

internal fun ConfirmResult.toFixtureJson(): JsonObject = when (this) {
    is ConfirmResult.Confirmed -> buildJsonObject {
        put("case", "confirmed")
        put("appointment", appointment.toFixtureJson())
    }
    ConfirmResult.PaymentRequired -> buildJsonObject { put("case", "paymentRequired") }
}

internal fun JoinPayload.toFixtureJson(): JsonObject = buildJsonObject {
    put("roomName", roomName)
    put("token", token)
    put("expiresAt", expiresAt.toJson())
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

private suspend fun SchedulingClient.call(step: Step): JsonElement {
    val args = step.args
    return when (step.call) {
        "appointmentTypes" -> JsonArray(appointmentTypes(args.string("shopUid")!!).map { it.toFixtureJson() })
        "searchSlots" -> JsonArray(searchSlots(queryFrom(args.getValue("query").jsonObject)).map { it.toFixtureJson() })
        "hold" -> hold(slotFrom(args.getValue("slot").jsonObject), args.string("visitReason")).toFixtureJson()
        "confirm" -> confirm(holdFrom(args.getValue("hold").jsonObject)).toFixtureJson()
        "cancel" -> {
            cancel(args.string("appointmentUid")!!, args.string("reason"))
            JsonNull
        }
        "rebook" -> JsonPrimitive(rebook(args.string("appointmentUid")!!, args.instant("newStartDate")!!, args.string("newDoctorUid")))
        "join" -> join(args.string("appointmentUid")!!).toFixtureJson()
        else -> error("unknown call ${step.call}")
    }
}

private fun JsonElement.strings(): List<String> = when (this) {
    is JsonObject -> values.flatMap { it.strings() }
    is JsonArray -> flatMap { it.strings() }
    is JsonPrimitive -> if (isString) listOf(content) else emptyList()
}

private val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
private val UUID_PLACEHOLDER = Regex("^<uuid:([a-z0-9]+)>$")
private val ALLOWED_EVENT_ATTRIBUTES = setOf("method", "status", "attempt", "error")
private const val BOOKING_HEADER = "X-RxScale-Booking-Token"

private fun RecordedRequest.route(): String = "$method ${url.encodedPath}"

/** Runs [fixture] against a mock server through a real [SchedulingClient] and checks every expected value. */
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
        val bookingToken = testJwt(
            buildJsonObject {
                put("aud", "rxscale-scheduling")
                put("exp", System.currentTimeMillis() / 1000 + 600)
            },
        )
        val auth = RxAuth.Token(headerName = BOOKING_HEADER, scheme = null, tokens = RxTokenCache { bookingToken })
        val client = SchedulingClient(http, auth, RxJoinPayloads(http, logger))

        fixture.steps.forEachIndexed { index, step ->
            val expected = step.result.substitute(jwts)
            val actual = try {
                buildJsonObject { put("value", client.call(step)) }
            }
            catch (error: RxError) {
                buildJsonObject {
                    put("error", error.toFixtureJson())
                    if ("isOutsideJoinWindow" in step.result) {
                        put("isOutsideJoinWindow", error.isOutsideJoinWindow)
                    }
                }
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
        val uuids = mutableMapOf<String, String>()
        for ((route, expectedRequests) in expectedByRoute) {
            expectedRequests.zip(actualByRoute.getValue(route)).forEachIndexed { index, (expected, actual) ->
                val where = "$context: $route #$index"
                assertEquals("$where: booking token", if (expected.bookingToken) bookingToken else null, actual.headers[BOOKING_HEADER])
                val query = (0 until actual.url.querySize).associate { actual.url.queryParameterName(it) to actual.url.queryParameterValue(it) }
                assertEquals("$where: query", expected.query ?: emptyMap<String, String>(), query)
                for ((header, value) in expected.headers) {
                    val sent = actual.headers[header]
                    val placeholder = value?.let { UUID_PLACEHOLDER.matchEntire(it) }
                    when {
                        value == null -> assertEquals("$where: $header must not be sent", null, sent)
                        placeholder != null -> {
                            assertTrue("$where: $header is a UUID v4: $sent", sent != null && UUID_V4.matches(sent))
                            val label = placeholder.groupValues[1]
                            val known = uuids.getOrPut(label) { sent!! }
                            assertEquals("$where: $header is the key labelled $label", known, sent)
                            assertEquals("$where: each label is its own key", 1, uuids.count { it.value == sent })
                        }
                        else -> assertEquals("$where: $header", value, sent)
                    }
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
                jwts.values + bookingToken +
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

internal fun runJoinWindowFixture(name: String, fixture: JoinWindowFixture) {
    for (case in fixture.cases) {
        val appointment = Appointment(
            uid = "appointment-0001",
            status = "confirmed",
            patientProfileUid = null,
            doctorUid = "doctor-0001",
            appointmentTypeUid = null,
            start = Instant.ofEpochSecond(case.start),
            end = case.end?.let(Instant::ofEpochSecond),
            estimatedDurationMinutes = case.estimatedDurationMinutes,
            expiresAt = null,
            confirmedAt = null,
            cancelledAt = null,
            cancellationReason = null,
            visitReason = null,
            previousAppointmentUid = null,
        )
        assertEquals("$name: ${case.name}", case.canJoin, canJoin(appointment, Instant.ofEpochSecond(case.now)))
    }
}
