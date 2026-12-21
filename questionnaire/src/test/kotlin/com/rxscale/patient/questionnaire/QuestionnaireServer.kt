package com.rxscale.patient.questionnaire

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal const val QUESTIONNAIRE_ID = "questionnaire-0001"
internal const val QUESTIONNAIRE_ROUTE = "GET /v4/anamnesis/questionnaires/questionnaire-0001"
internal const val PRODUCTS_ROUTE = "GET /v4/anamnesis/questionnaires/questionnaire-0001/products"
internal const val SUBMIT_ROUTE = "POST /v4/anamnesis/questionnaires/questionnaire-0001/submissions"

/** The fixture [name]'s first answer on [route]: its status and JSON body. */
internal fun fixtureAnswer(name: String, route: String): JsonObject =
    loadAnamnesisFixtures().getValue(name).getValue("routes").jsonObject.getValue(route).jsonArray.first().jsonObject

/** [fixtureAnswer] as a mock response. */
internal fun fixtureResponse(name: String, route: String): MockResponse {
    val answer = fixtureAnswer(name, route)
    return QuestionnaireServer.json(answer.getValue("json"), answer.getValue("status").jsonPrimitive.content.toInt())
}

/**
 * The anamnesis API for the screen tests: the fixtures' questionnaire and products, and a submit
 * answer the test chooses. A held submit waits until the test releases it.
 */
internal class QuestionnaireServer : AutoCloseable {
    private val server = MockWebServer()
    private val answers = ConcurrentHashMap<String, ConcurrentLinkedQueue<MockResponse>>()
    private val defaults = ConcurrentHashMap<String, MockResponse>()
    val requests: ConcurrentLinkedQueue<RecordedRequest> = ConcurrentLinkedQueue()
    @Volatile
    private var held: CountDownLatch? = null

    val url: String
        get() = server.url("/").toString()

    init {
        defaults[QUESTIONNAIRE_ROUTE] = fixtureResponse("questionnaire", QUESTIONNAIRE_ROUTE)
        defaults[PRODUCTS_ROUTE] = fixtureResponse("products", PRODUCTS_ROUTE)
        defaults[SUBMIT_ROUTE] = fixtureResponse("submit", SUBMIT_ROUTE)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val route = "${request.method} ${request.url.encodedPath}"
                requests += request
                if (route == SUBMIT_ROUTE) {
                    held?.await(10, TimeUnit.SECONDS)
                }
                return answers[route]?.poll() ?: defaults[route] ?: MockResponse.Builder().code(599).build()
            }
        }
        server.start()
    }

    /** Answers [route] with [responses] first, then with its default. */
    fun answer(route: String, vararg responses: MockResponse) {
        answers.getOrPut(route) { ConcurrentLinkedQueue() }.addAll(responses)
    }

    /** The next submits wait for [release]. */
    fun holdSubmits() {
        held = CountDownLatch(1)
    }

    fun release() {
        held?.countDown()
    }

    fun requestsTo(route: String): List<RecordedRequest> = requests.filter { "${it.method} ${it.url.encodedPath}" == route }

    override fun close() {
        release()
        server.close()
    }

    companion object {
        fun json(body: Any, status: Int = 200): MockResponse =
            MockResponse.Builder().code(status).setHeader("Content-Type", "application/json").body(body.toString()).build()

        fun status(status: Int, body: String): MockResponse =
            MockResponse.Builder().code(status).setHeader("Content-Type", "application/json").body(body).build()

        fun disconnect(): MockResponse = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
    }
}

/** The `type` of a bridge message. */
internal fun messageType(message: String): String =
    com.rxscale.patient.core.RxJson.parseToJsonElement(message).jsonObject.getValue("type").jsonPrimitive.content
