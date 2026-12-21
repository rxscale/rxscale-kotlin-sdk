package com.rxscale.patient.chat

import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** One request the client sent: its route, its query, its `Authorization` header and its body. */
internal data class SentRequest(val route: String, val query: String?, val authorization: String?, val body: String, val at: Long = System.nanoTime())

internal const val CONVERSATION = "conversation-0001"
internal const val REDEEM_ROUTE = "POST /v1/patient/chat/token/redeem"
internal const val MESSAGES_ROUTE = "GET /v1/patient/chat/conversations/$CONVERSATION/messages"
internal const val SEND_ROUTE = "POST /v1/patient/chat/conversations/$CONVERSATION/messages"
internal const val READ_ROUTE = "POST /v1/patient/chat/conversations/$CONVERSATION/read"
internal const val TYPING_ROUTE = "POST /v1/patient/chat/conversations/$CONVERSATION/typing"
internal const val TYPING_STATUS_ROUTE = "GET /v1/patient/chat/conversations/$CONVERSATION/typing"

/** A session token for [CONVERSATION] that is valid until 2100. */
internal val SESSION_TOKEN: String = testJwt(
    buildJsonObject {
        put("exp", 4_102_444_800)
        put("iat", 1_800_000_000)
        put("conversation_uid", CONVERSATION)
    },
)

/** Short intervals, so the tests run in real time. */
internal val FAST = ChatTimings(poll = 100.milliseconds, resync = 1_000_000.milliseconds, typingThrottle = 4_000.milliseconds)

/**
 * A server whose answer per route (`"GET /v1/…"`) the test sets and changes while the client runs.
 * It redeems every invite for [SESSION_TOKEN]; a route without an answer is `404`.
 */
internal class ChatServer : AutoCloseable {
    private val server = MockWebServer()
    private val answers = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    val requests: MutableList<SentRequest> = CopyOnWriteArrayList()
    private val invites = AtomicInteger()

    val url: String
        get() = server.url("/").toString()

    fun start() {
        answer(REDEEM_ROUTE, """{"session_token":"$SESSION_TOKEN","conversation_uid":"$CONVERSATION"}""")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val route = "${request.method} ${request.url.encodedPath}"
                requests += SentRequest(route, request.url.encodedQuery, request.headers["Authorization"], request.body?.utf8().orEmpty())
                return answers[route]?.invoke(request) ?: json(404, """{"error":"Resource not found"}""")
            }
        }
        server.start()
    }

    /** Answers [route] with [status] and the JSON [body], after [delayMillis]. */
    fun answer(route: String, body: String, status: Int = 200, delayMillis: Long = 0) {
        answers[route] = { json(status, body, delayMillis) }
    }

    /** Answers [route] with what [respond] makes of the request. */
    fun answer(route: String, respond: (RecordedRequest) -> MockResponse) {
        answers[route] = respond
    }

    /** Answers [route] by closing the connection, an I/O failure. */
    fun disconnect(route: String) {
        answers[route] = { MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() }
    }

    /** Answers the messages route with [messages], in the server's shape. */
    fun messages(vararg messages: ChatMessage) {
        answer(MESSAGES_ROUTE, messages.joinToString(",", "[", "]") { it.toServerJson() })
    }

    /** Answers a send with the message at [sequence], echoing its client_message_uuid. */
    fun accepts(sequence: Long, delayMillis: Long = 0) {
        answer(SEND_ROUTE) { request ->
            val uuid = Regex("\"client_message_uuid\":\"([^\"]+)\"").find(request.body?.utf8().orEmpty())!!.groupValues[1]
            json(201, """{"uid":"message-%04d","sequence_number":$sequence,"client_message_uuid":"$uuid","created_at":${1_800_000_000 + 60 * sequence}}""".format(sequence), delayMillis)
        }
    }

    fun routes(): List<String> = requests.map { it.route }

    fun count(route: String, query: (String?) -> Boolean = { true }): Int = requests.count { it.route == route && query(it.query) }

    /** A chat token provider that hands out `invite-0001`, `invite-0002`, … */
    val provider: suspend (String) -> String = { "invite-%04d".format(invites.incrementAndGet()) }

    fun invitesHandedOut(): Int = invites.get()

    fun client(
        timings: ChatTimings = FAST,
        foreground: Flow<Boolean> = flowOf(true),
        timeSource: TimeSource = TimeSource.Monotonic,
        logger: RxLogger? = null,
        provider: (suspend (String) -> String)? = this.provider,
        clock: () -> Instant = Instant::now,
    ): ChatClient = ChatClient(
        RxHttpClient(url, logger),
        provider,
        logger,
        foreground,
        timings = timings,
        timeSource = timeSource,
        clock = clock,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    override fun close() {
        server.close()
    }

    private fun json(status: Int, body: String, delayMillis: Long = 0): MockResponse =
        MockResponse.Builder()
            .code(status)
            .setHeader("Content-Type", "application/json")
            .body(body)
            .apply { if (delayMillis > 0) headersDelay(delayMillis, TimeUnit.MILLISECONDS) }
            .build()
}

/** [this] as the server sends it. */
internal fun ChatMessage.toServerJson(): String =
    """{"uid":"$uid","conversation_uid":"$CONVERSATION","sequence_number":$sequenceNumber,""" +
        """"sender_type":"${sender.name}","sender_uid":"${if (sender == ChatSender.DOCTOR) "doctor-0001" else "patient-0001"}",""" +
        """"message_type":"TEXT","is_deleted":$isDeleted,"created_at":${createdAt.epochSecond},"body":"$body"}"""
