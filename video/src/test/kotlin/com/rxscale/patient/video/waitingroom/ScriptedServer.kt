package com.rxscale.patient.video.waitingroom

import com.rxscale.patient.video.TITLE
import com.rxscale.patient.video.joinToken
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** One request the screen sent: its route, its `Authorization` header and its body. */
internal data class SentRequest(val route: String, val authorization: String?, val body: String)

/**
 * A server whose answer per route (`"GET /v1/…"`) the test sets and changes while the screen runs.
 * A route without an answer is `404`.
 */
internal class ScriptedServer : AutoCloseable {
    private val server = MockWebServer()
    private val answers = ConcurrentHashMap<String, () -> MockResponse>()
    val requests: MutableList<SentRequest> = CopyOnWriteArrayList()

    val url: String
        get() = server.url("/").toString()

    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val route = "${request.method} ${request.url.encodedPath}"
                requests += SentRequest(route, request.headers["Authorization"], request.body?.utf8().orEmpty())
                return answers[route]?.invoke() ?: json(404, """{"error":"Resource not found"}""")
            }
        }
        server.start()
    }

    /** Answers [route] with [status] and the JSON [body], after [delayMillis]. */
    fun answer(route: String, body: String, status: Int = 200, delayMillis: Long = 0) {
        answers[route] = { json(status, body, delayMillis) }
    }

    /** Answers [route] by closing the connection, an I/O failure. */
    fun disconnect(route: String) {
        answers[route] = { MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() }
    }

    /** Answers [route] like a server whose entry a doctor took: the video token, the configuration and the title. */
    fun allocate(tokenExpiresAt: Instant, delayMillis: Long = 0) {
        answer(STATUS_ROUTE, statusJson("ALLOCATED"))
        answer(VIDEO_TOKEN_ROUTE, """{"token":"${joinToken(tokenExpiresAt)}","video_room_id":"$WAITING_ROOM"}""", delayMillis = delayMillis)
        answer("GET /v1/patient/sdk-config", """{"video":{"provider":"jitsi","server_url":"https://meet.example.com"}}""")
        answer("GET /v1/patient/meeting-rooms/$WAITING_ROOM/display-title", """{"display_title":"$TITLE"}""")
    }

    fun routes(): List<String> = requests.map { it.route }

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

internal const val QUEUE = "queue-0001"
internal const val STATUS_ROUTE = "GET /v1/patient/waiting-room/$QUEUE/status"
internal const val PHONE_ROUTE = "GET /v1/patient/waiting-room/$QUEUE/phone"
internal const val SET_PHONE_ROUTE = "PUT /v1/patient/waiting-room/$QUEUE/phone"
internal const val LEAVE_ROUTE = "DELETE /v1/patient/waiting-room/$QUEUE"
internal const val VIDEO_TOKEN_ROUTE = "GET /v1/patient/waiting-room/$QUEUE/video-token"
internal const val WAITING_ROOM = "wr-0123456789abcdef"

/** The status route's answer, in the server's shape. */
internal fun statusJson(status: String, position: Int = 0, waitMinutes: Int = 0, doctors: Int = 1): String =
    """{"queue_uid":"$QUEUE","status":"$status","position":$position,"estimated_wait_minutes":$waitMinutes,""" +
        """"any_doctors_online":${doctors > 0},"online_doctor_count":$doctors,"video_room_id":null,"allocated_at":null}"""

internal fun phoneJson(masked: String?): String =
    """{"has_phone":${masked != null},"phone_masked":"${masked.orEmpty()}"}"""
