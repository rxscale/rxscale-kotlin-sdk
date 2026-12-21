package com.rxscale.patient.questionnaire

import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleConfiguration
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

class AnamnesisFixturesTest {
    @Test
    fun everyFixtureRuns() {
        val fixtures = loadAnamnesisFixtures()
        assertTrue("the anamnesis fixtures are present", fixtures.size >= 18)
        assertEquals("every fixture is a client fixture", setOf("client"), fixtures.values.map { it.kind() }.toSet())
        fixtures.forEach { (name, fixture) -> runAnamnesisFixture(name, fixture) }
    }

    @Test
    fun noRequestHasAQueryOrACredential() {
        for ((name, fixture) in loadAnamnesisFixtures()) {
            val expected = fixture.getValue("expected").jsonObject.getValue("requests").jsonArray.map { it.jsonObject }
            val routes = fixture.getValue("routes").jsonObject.keys + expected.map { it.getValue("route").jsonPrimitive.content }
            routes.forEach { assertFalse("$name: a route is a path without a query: $it", '?' in it) }
            for (request in expected) {
                val route = request.getValue("route").jsonPrimitive.content
                assertEquals("$name: $route has no query", null, request["query"])
                val headers = request["headers"]?.jsonObject.orEmpty()
                assertTrue("$name: $route checks Authorization", "Authorization" in headers)
                assertEquals("$name: $route sends no credential", null, (headers["Authorization"] as? JsonPrimitive)?.takeIf { it.isString })
                assertTrue("$name: $route checks Idempotency-Key", "Idempotency-Key" in headers)
            }
        }
    }
}

class QuestionnaireTest {
    @Test
    fun readsTheModelThemeTypeIdentifierAndVersion() = runAnamnesisFixtures("questionnaire", "questionnaire-unknown-fields-ignored")

    @Test
    fun theVersionIsTextAlsoWhenTheServerSendsANumber() = runAnamnesisFixtures("questionnaire-version-as-number")

    @Test
    fun aQuestionnaireWithoutThemeHasNone() = runAnamnesisFixtures("questionnaire-without-theme")

    @Test
    fun aModelThatIsNotAnObjectIsAServerFailure() = runAnamnesisFixtures("questionnaire-without-model")

    @Test
    fun anUnknownQuestionnaireIsNotFound() = runAnamnesisFixtures("questionnaire-not-found")

    @Test
    fun readingIsRetriedAfterA502() = runAnamnesisFixtures("questionnaire-retried-after-502")

    @Test
    fun anIdThatCannotBeSentIsNotFoundWithoutARequest() = runAnamnesisFixtures("questionnaire-id-not-a-path-segment")

    @Test
    fun printingAQuestionnaireLeavesOutItsModelAndTheme() {
        val model = buildJsonObject { put("title", "Example questionnaire") }
        val theme = buildJsonObject { put("themeName", "example-theme") }
        val questionnaire = Questionnaire(model, theme, type = "anamnesis", identifier = "example", version = "3")
        assertEquals("Questionnaire(model=<redacted>, theme=<redacted>, type=anamnesis, identifier=example, version=3)", questionnaire.toString())
        assertEquals("Questionnaire(model=<redacted>, theme=null, type=anamnesis, identifier=example, version=3)", questionnaire.copy(theme = null).toString())
        assertEquals("still a value", Questionnaire(model, theme, "anamnesis", "example", "3"), questionnaire)
    }
}

class ProductsTest {
    @Test
    fun listsTheProductsByUidAndDisplayName() = runAnamnesisFixtures("products", "products-none")

    @Test
    fun theProductsOfAnUnknownQuestionnaireAreNotFound() = runAnamnesisFixtures("products-not-found")
}

class SubmitTest {
    @Test
    fun submitReturnsTheAnamnesisUid() = runAnamnesisFixtures("submit")

    @Test
    fun fileAndSignatureAnswersGoAsTopLevelDataUrls() = runAnamnesisFixtures("submit-file-and-signature-as-data-urls")

    @Test
    fun a400IsValidationWithoutTheServersMessages() = runAnamnesisFixtures("submit-invalid", "submit-invalid-field-map")

    @Test
    fun a413IsValidationWithTheServersFixedMessage() = runAnamnesisFixtures("submit-too-large")

    @Test
    fun a502IsAServerFailureAndIsNotRepeated() = runAnamnesisFixtures("submit-validator-unavailable")

    @Test
    fun anUnknownOrArchivedQuestionnaireIsNotFound() = runAnamnesisFixtures("submit-not-found")

    @Test
    fun a201WithoutTheUidIsAServerFailure() = runAnamnesisFixtures("submit-without-uid")
}

/**
 * Answers larger than the SDK sends are not sent: the submit fails as the API's `413` would,
 * without a request. The API takes 32 MiB of request, headers included, and may refuse a request
 * just under that without its JSON answer, so the SDK stops 64 KiB short of it. The limit counts the
 * UTF-8 bytes of the body, not its characters.
 */
class SubmitSizeTest {
    /** The SDK's limit, written out: the API's 32 MiB less 64 KiB for the request's headers. */
    private val limit = 32 * 1024 * 1024 - 64 * 1024

    /** `{"data":{"file":""}}`, the body without the file's text. */
    private val envelope = 20

    /** The answers `{"file": "<n × text>"}`: the body `{"data":{"file":"…"}}` has [envelope] + n × the text's UTF-8 bytes. */
    private fun answers(text: String, times: Int): JsonObject = buildJsonObject { put("file", text.repeat(times)) }

    private fun submit(answers: JsonObject): Pair<Result<String>, Int> = MockWebServer().use { server ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(201).setHeader("Content-Type", "application/json").body("""{"uid": "anamnesis-0001"}""").build()
        }
        server.start()
        val client = QuestionnaireClient(RxHttpClient(server.url("/").toString(), logger = null))
        var result: Result<String>? = null
        runTest { result = runCatching { client.submit("questionnaire-0001", answers) } }
        requireNotNull(result) to server.requestCount
    }

    private fun assertRefusedWithoutARequest(result: Result<String>, requests: Int) {
        val error = result.exceptionOrNull()
        assertTrue("validation: $error", error is RxError.Validation)
        assertEquals(emptyMap<String, List<String>>(), (error as RxError.Validation).fields)
        assertEquals(listOf("Request body too large"), error.messages)
        assertTrue(error.isAnswersTooLarge)
        assertEquals("nothing was sent", 0, requests)
    }

    @Test
    fun theLimitIsTheServers32MiBLess64KiBForTheHeaders() {
        assertEquals(33_488_896, limit)
        assertEquals(limit, MAX_SUBMISSION_BYTES)
    }

    @Test
    fun answersAtTheLimitAreSent() {
        val (result, requests) = submit(answers("a", limit - envelope))
        assertEquals("anamnesis-0001", result.getOrThrow())
        assertEquals(1, requests)
    }

    @Test
    fun answersOverTheLimitAreNotSentAndFailAsTheServersRefusal() {
        val (result, requests) = submit(answers("a", limit - envelope + 1))
        assertRefusedWithoutARequest(result, requests)
    }

    @Test
    fun aBodyOfTheServersWhole32MiBIsNotSent() {
        // Its headers would take the request over what the API takes.
        val (result, requests) = submit(answers("a", 32 * 1024 * 1024 - envelope))
        assertRefusedWithoutARequest(result, requests)
    }

    @Test
    fun theLimitCountsBytesNotCharacters() {
        // "ä" is one character and two bytes in UTF-8: these answers are under the limit in
        // characters and over it in bytes.
        val times = (limit - envelope) / 2 + 1
        assertTrue("under the limit in characters", envelope + times < limit)
        val (result, requests) = submit(answers("ä", times))
        assertRefusedWithoutARequest(result, requests)
    }

    @Test
    fun multibyteAnswersAtTheLimitInBytesAreSent() {
        val times = (limit - envelope) / 2
        assertEquals("exactly the limit in bytes", limit, envelope + 2 * times)
        val (result, requests) = submit(answers("ä", times))
        assertEquals("anamnesis-0001", result.getOrThrow())
        assertEquals(1, requests)
    }

    @Test
    fun onlyTheServersOwnTooLargeAnswerIsTooLarge() {
        assertTrue(RxError.Validation(emptyMap(), listOf("Request body too large")).isAnswersTooLarge)
        assertFalse(RxError.Validation(emptyMap(), emptyList()).isAnswersTooLarge)
        assertFalse(RxError.Validation(emptyMap(), listOf("Request body too large", "height_cm is invalid")).isAnswersTooLarge)
        assertFalse(RxError.Validation(mapOf("data" to listOf("Request body too large")), emptyList()).isAnswersTooLarge)
        assertFalse(RxError.Server(413).isAnswersTooLarge)
    }
}

/**
 * The answers' numbers reach the API as the page wrote them with `JSON.stringify`. The iOS SDK,
 * which writes the body itself, pins the same texts (`testThePagesNumbersReachTheSubmitBodyAsThePageWroteThem`).
 */
class SubmitNumberTextTest {
    @Test
    fun thePagesNumbersReachTheBodyAsThePageWroteThem() {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse.Builder().code(201).setHeader("Content-Type", "application/json").body("""{"uid": "anamnesis-0001"}""").build()
            }
            server.start()
            val page = """{"type":"submit","data":{"whole":1234567890123456,"limit":9007199254740992,"below":-9007199254740992,"large":100000000000000000000,"exponent":1e+21,"half":0.5,"small":1e-7}}"""
            val answers = (parsePageMessage(page) as PageMessage.Submit).data
            val client = QuestionnaireClient(RxHttpClient(server.url("/").toString(), logger = null))
            runTest { client.submit("questionnaire-0001", answers) }
            assertEquals(
                """{"data":{"whole":1234567890123456,"limit":9007199254740992,"below":-9007199254740992,"large":100000000000000000000,"exponent":1e+21,"half":0.5,"small":1e-7}}""",
                server.takeRequest().body?.utf8(),
            )
        }
    }
}

/** Questionnaire answers are health data: no error the client throws may contain them. */
class SubmitPrivacyTest {
    private val answers: JsonObject = buildJsonObject {
        put("current_medication", "Example Medicine 20 mg")
        put("symptoms", "Persistent example symptom")
    }

    private fun secretsIn(error: Throwable): List<String> {
        val texts = generateSequence(error) { it.cause }.flatMap { sequenceOf(it.message.orEmpty(), it.toString()) }.toList() +
            error.stackTraceToString()
        return listOf("Example Medicine", "Persistent example symptom").filter { secret -> texts.any { secret in it } }
    }

    private fun submitAgainst(answer: MockResponse): Throwable = MockWebServer().use { server ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer
        }
        server.start()
        val client = QuestionnaireClient(RxHttpClient(server.url("/").toString(), logger = null))
        var thrown: Throwable? = null
        runTest { thrown = runCatching { client.submit("questionnaire-0001", answers) }.exceptionOrNull() }
        requireNotNull(thrown) { "the submit was expected to fail" }
    }

    @Test
    fun aValidationErrorQuotingTheAnswersCarriesNoneOfThem() {
        // A validator message can repeat what the patient wrote.
        val body = """{"error": ["current_medication 'Example Medicine 20 mg' is not allowed"]}"""
        val error = submitAgainst(MockResponse.Builder().code(400).setHeader("Content-Type", "application/json").body(body).build())
        assertTrue("a 400 is Validation: $error", error is RxError.Validation)
        assertEquals(emptyMap<String, List<String>>(), (error as RxError.Validation).fields)
        assertEquals(emptyList<String>(), error.messages)
        assertEquals(emptyList<String>(), secretsIn(error))
    }

    @Test
    fun aFieldErrorNamingAnAnswerCarriesNoneOfIt() {
        val body = """{"error": {"data": {"symptoms": ["Persistent example symptom is too long"]}}}"""
        val error = submitAgainst(MockResponse.Builder().code(400).setHeader("Content-Type", "application/json").body(body).build())
        assertTrue("a 400 is Validation: $error", error is RxError.Validation)
        assertEquals(emptyMap<String, List<String>>(), (error as RxError.Validation).fields)
        assertEquals(emptyList<String>(), secretsIn(error))
    }

    @Test
    fun aBrokenConnectionNamesTheRouteButNoAnswer() {
        val error = submitAgainst(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        assertTrue("a broken connection is Network: $error", error is RxError.Network)
        assertEquals("The network request failed: POST /v4/anamnesis/questionnaires/{questionnaire_id}/submissions", error.message)
        assertEquals(emptyList<String>(), secretsIn(error))
    }

    @Test
    fun theOtherFailuresCarryNoAnswerEither() {
        // Every body names the answers, in every field a mapped error could take text from.
        val body = """{"error": "Example Medicine 20 mg", "code": "Persistent example symptom", "description": "Example Medicine 20 mg"}"""
        for (status in listOf(401, 403, 404, 409, 413, 422, 429, 500, 502)) {
            val error = submitAgainst(MockResponse.Builder().code(status).setHeader("Content-Type", "application/json").body(body).build())
            assertTrue("$status is an RxError: $error", error is RxError)
            assertEquals("$status", emptyList<String>(), secretsIn(error))
        }
    }
}

@RunWith(RobolectricTestRunner::class)
class QuestionnairesPropertyTest {
    @Test
    fun anRxScaleHasOneQuestionnaireClient() {
        val rx = RxScale(RuntimeEnvironment.getApplication(), RxScaleConfiguration(environment = RxEnvironment.custom("https://api.example.com")))
        assertSame(rx.questionnaires, rx.questionnaires)
    }
}
