package com.rxscale.patient.storefront

import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogger
import com.rxscale.patient.core.RxStorefrontAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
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
internal data class StorefrontFixture(
    val scenario: String,
    val kind: String,
    val storefront: FixtureStorefront?,
    val steps: List<Step>,
    val routes: Map<String, List<FixtureResponse>>,
    val expected: Expected,
)

@Serializable
internal data class FixtureStorefront(val slug: String, val publishableKey: String)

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

/** Every fixture of the storefront area, as raw JSON, read from the copy in the test resources. */
internal fun loadStorefrontFixtures(): Map<String, JsonObject> {
    val url = requireNotNull(StorefrontFixture::class.java.classLoader?.getResource("conformance/storefront")) {
        "no storefront conformance fixtures in the test resources"
    }
    return File(url.toURI()).listFiles { file -> file.extension == "json" }.orEmpty()
        .sortedBy { it.name }
        .associate { it.nameWithoutExtension to strict.parseToJsonElement(it.readText()).jsonObject }
}

internal fun JsonObject.kind(): String = getValue("kind").jsonPrimitive.content

/** Runs the fixture [name]; the storefront area has client fixtures only. */
internal fun runStorefrontFixture(name: String, fixture: JsonObject) {
    when (val kind = fixture.kind()) {
        "client" -> runClientFixture(name, strict.decodeFromJsonElement(StorefrontFixture.serializer(), fixture))
        else -> error("$name: unknown fixture kind $kind")
    }
}

internal class RecordingLogger : RxLogger {
    private val events = mutableListOf<RxLogEvent>()

    override fun log(event: RxLogEvent) {
        synchronized(events) { events += event }
    }

    fun snapshot(): List<RxLogEvent> = synchronized(events) { events.toList() }
}

/** Kept requests in memory, for the fixtures. */
internal class MemoryTrackingTokens : TrackingTokenStore {
    val requests = HashMap<String, KeptRequest>()

    override fun read(slug: String): KeptRequest? = synchronized(requests) { requests[slug] }

    override fun write(slug: String, request: KeptRequest) {
        synchronized(requests) { requests[slug] = request }
    }

    override fun dropCheckout(slug: String) {
        synchronized(requests) { requests.computeIfPresent(slug) { _, kept -> kept.copy(checkoutUrl = null) } }
    }

    override fun remove(slug: String) {
        synchronized(requests) { requests.remove(slug) }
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

private fun JsonElement?.nullableString(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun StorefrontConfigurator.toFixtureJson(): JsonObject = buildJsonObject {
    put("slug", slug)
    put("displayName", displayName)
    put("supportEmail", supportEmail)
    put("continueUrl", continueUrl)
    put("isTestMode", isTestMode)
    putJsonObject("reviewFee") {
        put("amount", reviewFee.amount)
        put("currency", reviewFee.currency)
    }
    putJsonObject("questionnaire") {
        put("model", questionnaire.model)
        put("theme", questionnaire.theme ?: JsonNull)
    }
    putJsonArray("acknowledgments") {
        for (it in acknowledgments) {
            add(
                buildJsonObject {
                    put("key", it.key)
                    put("isRequired", it.isRequired)
                    put("textUid", it.textUid)
                    put("version", it.version)
                    put("body", it.body)
                },
            )
        }
    }
    putJsonArray("profileFields") {
        for (it in profileFields) {
            add(
                buildJsonObject {
                    put("key", it.key)
                    put("name", it.name)
                    put("type", it.type)
                },
            )
        }
    }
}

internal fun StorefrontStatus.fixtureName(): String = when (this) {
    StorefrontStatus.AWAITING_PAYMENT -> "awaitingPayment"
    StorefrontStatus.PAYMENT_FAILED -> "paymentFailed"
    StorefrontStatus.AWAITING_REVIEW -> "awaitingReview"
    StorefrontStatus.IN_REVIEW -> "inReview"
    StorefrontStatus.SIGNED -> "signed"
    StorefrontStatus.DECLINED -> "declined"
    StorefrontStatus.REFUNDED -> "refunded"
    StorefrontStatus.NEEDS_ATTENTION -> "needsAttention"
    StorefrontStatus.UNKNOWN -> "unknown"
}

internal fun StorefrontDestination.toFixtureJson(): JsonObject = buildJsonObject {
    put("pharmacyEmail", pharmacyEmail)
    put("canChange", canChange)
}

internal fun StorefrontRequestStatus.toFixtureJson(): JsonObject = buildJsonObject {
    put("status", status.fixtureName())
    put("submittedAt", submittedAt.epochSecond)
    put("destination", destination.toFixtureJson())
}

internal fun storefrontRequestOf(json: JsonObject): StorefrontRequest {
    val address = json.getValue("deliveryAddress").jsonObject
    return StorefrontRequest(
        verificationToken = json.string("verificationToken")!!,
        questionnaireAnswers = json.getValue("questionnaireAnswers").jsonObject,
        pharmacyEmail = json.string("pharmacyEmail")!!,
        deliveryAddress = StorefrontAddress(
            firstName = address.string("firstName")!!,
            lastName = address.string("lastName")!!,
            street = address.string("street")!!,
            houseNumber = address.string("houseNumber")!!,
            zipCode = address.string("zipCode")!!,
            city = address.string("city")!!,
            country = address.string("country")!!,
        ),
        lines = json.getValue("lines").jsonArray.map { it.jsonObject }.map { line ->
            StorefrontLine(
                medicationText = line.string("medicationText")!!,
                quantity = line.getValue("quantity").jsonPrimitive.int,
                unit = line.string("unit")!!,
                dosage = line["dosage"].nullableString(),
                singleDose = line["singleDose"].nullableString(),
                dailyDose = line["dailyDose"].nullableString(),
            )
        },
        acceptedTextUids = json.getValue("acceptedTextUids").jsonArray.map { it.jsonPrimitive.content },
        profileFields = json.getValue("profileFields").jsonObject.mapValues { it.value.jsonPrimitive.content },
    )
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

private suspend fun StorefrontClient.call(step: Step): JsonElement {
    val args = step.args
    return when (step.call) {
        "configurator" -> configurator().toFixtureJson()
        "requestCode" -> {
            requestCode(args.string("email")!!)
            JsonNull
        }
        "confirm" -> JsonPrimitive(confirm(args.string("email")!!, args.string("code")!!))
        "submitRequest" -> submitRequest(storefrontRequestOf(args.getValue("request").jsonObject)).let {
            buildJsonObject {
                put("checkoutUrl", it.checkoutUrl)
                put("trackingToken", it.trackingToken)
            }
        }
        "status" -> status(args.string("trackingToken")!!).toFixtureJson()
        "setDestinationPharmacyEmail" -> setDestinationPharmacyEmail(args.string("trackingToken")!!, args.string("email")!!).toFixtureJson()
        "savedTrackingToken" -> savedTrackingToken()?.let(::JsonPrimitive) ?: JsonNull
        "forgetTrackingToken" -> {
            forgetTrackingToken()
            JsonNull
        }
        else -> error("unknown call ${step.call}")
    }
}

internal fun JsonElement.strings(): List<String> = when (this) {
    is JsonObject -> values.flatMap { it.strings() }
    is JsonArray -> flatMap { it.strings() }
    is JsonPrimitive -> if (isString) listOf(content) else emptyList()
}

/** The text of [error] and of every cause: what a crash report or a log line would show. */
internal fun errorTexts(error: Throwable): String = generateSequence(error) { it.cause }
    .joinToString("\n") { "${it.message} | $it" }

private val ALLOWED_EVENT_ATTRIBUTES = setOf("method", "status", "attempt", "error")
private const val BOOKING_HEADER = "X-RxScale-Booking-Token"

private fun RecordedRequest.route(): String = "$method ${url.encodedPath}"

/**
 * Runs [fixture] against a mock server through a real [StorefrontClient], with the tracking token
 * kept in memory, and checks every expected value.
 */
internal fun runClientFixture(name: String, fixture: StorefrontFixture): Unit = runBlocking {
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
        val address = fixture.storefront?.let { RxStorefrontAddress(it.slug, it.publishableKey) }
        val client = StorefrontClient(RxHttpClient(server.url("/").toString(), logger), address, MemoryTrackingTokens(), io = Dispatchers.Unconfined)

        val slug = fixture.storefront?.slug
        // Everything the patient or the server gave, but the storefront's public slug.
        val secrets = (
            fixture.steps.flatMap { it.args.strings() } +
                fixture.routes.values.flatten().flatMap { it.json?.strings().orEmpty() }
            ).filter { it.length >= 4 && it != slug }.toSet()
        fixture.steps.forEachIndexed { index, step ->
            val actual = try {
                buildJsonObject { put("value", client.call(step)) }
            }
            catch (error: RxError) {
                val text = errorTexts(error)
                secrets.forEach { assertFalse("$context: step $index: the error's text holds \"$it\": $text", it in text) }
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
                assertFalse("$where: the storefront never sends a booking token", expected.bookingToken)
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

        val events = logger.snapshot()
        val sdkEvents = events.filterNot { it.name.startsWith("http_") }
            .map { ExpectedEvent(it.name, it.level.name.lowercase(), it.attributes) }
        assertEquals("$context: events", fixture.expected.events, sdkEvents)
        for (event in events) {
            assertTrue("$context: attributes of ${event.name}", ALLOWED_EVENT_ATTRIBUTES.containsAll(event.attributes.keys))
            val text = event.attributes.values.joinToString(" ")
            assertFalse("$context: ${event.name} leaks a path: $text", "/v1/" in text)
            secrets.forEach { assertFalse("$context: ${event.name} leaks \"$it\"", it in text || it in event.name) }
        }
    }
}
