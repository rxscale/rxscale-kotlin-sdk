package com.rxscale.patient.video.waitingroom

import com.rxscale.patient.core.JoinPayload
import com.rxscale.patient.core.ElapsedRealtime
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxJoinPayloads
import com.rxscale.patient.core.RxRequest
import com.rxscale.patient.core.RxRequestBody
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.appForeground
import com.rxscale.patient.core.isPathSegment
import com.rxscale.patient.core.jwtExpiresAt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration
import kotlin.time.TimeSource

/** The waiting-room client of this [RxScale]: one instance per [RxScale]. */
public val RxScale.waitingRoom: WaitingRoomClient
    get() = client(WaitingRoomClient::class) { WaitingRoomClient(it.http, it.joinPayloads, appForeground()) }

/**
 * The on-demand waiting room: the patient queues, and the next free doctor takes them into a video
 * call. Every call throws an [RxError] when it fails.
 *
 * An entry's queue uid is its credential: the calls that take a [WaitingRoomEntry] send it as
 * `Authorization: Queue <queue uid>`. A queue uid that cannot be sent in a URL path or in a header
 * names no entry: those calls fail with [RxError.NotFound] without a request.
 */
public class WaitingRoomClient internal constructor(
    private val http: RxHttpClient,
    private val joinPayloads: RxJoinPayloads,
    private val foreground: Flow<Boolean>,
    private val pollInterval: Duration = POLL_INTERVAL,
    // The 15 s are counted on the clock that goes on while the device sleeps, as the screen's 120 s are.
    private val timeSource: TimeSource = ElapsedRealtime,
) {
    /**
     * Puts the patient into the waiting room of [shopUid]. Your backend knows [patientProfileUid]
     * from the Management API. The shop must allow patients to register themselves; otherwise, and
     * for a patient or preferred doctor the shop does not know, this fails with
     * [RxError.NotFound].
     *
     * Each call adds an entry, so a failed call is not repeated by the SDK. When its answer was
     * lost ([RxError.Network], [RxError.Timeout]), an entry may have been made all the same.
     */
    public suspend fun register(
        shopUid: String,
        patientProfileUid: String,
        preferredDoctorUid: String? = null,
        visitReason: String? = null,
    ): WaitingRoomEntry {
        val body = buildJsonObject {
            put("shop_uid", shopUid)
            put("patient_profile_uid", patientProfileUid)
            preferredDoctorUid?.let { put("preferred_doctor_uid", it) }
            visitReason?.let { put("visit_reason", it) }
        }
        val registered = http.send(RxRequest("POST", "$BASE/register", body = body.toRequestBody()))
            .decode(RegisteredWire.serializer())
        return WaitingRoomEntry(registered.queueUid, visitReason)
    }

    /**
     * Where [entry] stands now. Each call is also the entry's heartbeat: the server stops offering
     * an entry to doctors 120 s after its last status call. [updates] calls it for you.
     */
    public suspend fun status(entry: WaitingRoomEntry): WaitingRoomStatus {
        val response = http.send(queueRequest("GET", "$BASE/{queue_uid}/status", entry))
        // A state the SDK does not know cannot be shown: the answer is unusable, as if undecodable.
        return response.decode(StatusWire.serializer()).toModel() ?: throw RxError.Server(response.status)
    }

    /**
     * The status of [entry], read at once and then every 15 seconds while the app is in the
     * foreground, which keeps the patient visible to doctors. About two minutes after the last
     * read, doctors no longer see the patient in the waiting room; the entry keeps its place in
     * the queue, and the next read brings the patient back. Nothing is read while the app is in the
     * background; back in the foreground the status is read at once (15 seconds after the last
     * read at the earliest, counted on the device's elapsed real time, which goes on while the
     * device sleeps).
     *
     * The flow ends after [WaitingRoomStatus.Allocated], [WaitingRoomStatus.TimedOut] or
     * [WaitingRoomStatus.Cancelled]. A read that fails with [RxError.Network], [RxError.Timeout],
     * [RxError.RateLimited] or [RxError.Server] is skipped, and so is the API's fixed
     * `400 {"error": "Bad request"}`, which it answers for some failures of its own
     * ([RxError.Validation] with that message and no fields). The next read follows 15 seconds
     * later, and the entry keeps its place. Any other error ends the flow with that error.
     * Collecting it again starts over.
     */
    public fun updates(entry: WaitingRoomEntry): Flow<WaitingRoomStatus> =
        pollEvents(entry).mapNotNull { (it as? PollEvent.Status)?.status }

    /**
     * [updates] with the foreground changes and the skipped failures, for the waiting-room screen;
     * the first read follows after the interval unless [readAtOnce].
     */
    internal fun pollEvents(entry: WaitingRoomEntry, readAtOnce: Boolean = true): Flow<PollEvent> =
        poll(foreground, pollInterval, timeSource, readAtOnce) { status(entry) }

    /**
     * What the video call needs, once [entry] is [WaitingRoomStatus.Allocated]: the room, the
     * patient's token, its expiry (read from the token's `exp`), the video server and the room's
     * title, resolved as for a scheduled join. Before a doctor took the patient this fails with
     * [RxError.Validation].
     */
    public suspend fun joinPayload(entry: WaitingRoomEntry): JoinPayload {
        val response = http.send(queueRequest("GET", "$BASE/{queue_uid}/video-token", entry))
        val video = response.decode(VideoTokenWire.serializer())
        // The answer has no expires_at; a token without a readable exp, or without a video host,
        // cannot be used: the answer is unusable, as if undecodable.
        val expiresAt = jwtExpiresAt(video.token) ?: throw RxError.Server(response.status)
        return joinPayloads.resolve(video.videoRoomId, video.token, expiresAt) ?: throw RxError.Server(response.status)
    }

    /** Takes [entry] out of the queue. Its status is [WaitingRoomStatus.Cancelled] afterwards. */
    public suspend fun leave(entry: WaitingRoomEntry) {
        http.send(queueRequest("DELETE", "$BASE/{queue_uid}", entry))
    }

    /** Whether the patient of [entry] has a phone number on file, and its masked form. */
    public suspend fun phone(entry: WaitingRoomEntry): WaitingRoomPhone =
        http.send(queueRequest("GET", "$BASE/{queue_uid}/phone", entry)).decode(PhoneWire.serializer()).toModel()

    /**
     * Sets [phoneNumber] (5 to 20 characters) as the number of the patient of [entry], so the practice can
     * reach them. It only fills in a missing number: when one is on file this fails with
     * [RxError.Conflict] and the number on file stays. A number the API refuses is
     * [RxError.Validation] on the field `phone_number`.
     *
     * The request is repeated after a network failure or a `502`, `503` or `504`. When the API took
     * the first attempt but its answer was lost, the repeat fails with [RxError.Conflict]: read
     * [phone] to see the number on file.
     */
    public suspend fun setPhone(entry: WaitingRoomEntry, phoneNumber: String) {
        val body = buildJsonObject { put("phone_number", phoneNumber) }
        http.send(queueRequest("PUT", "$BASE/{queue_uid}/phone", entry, body.toRequestBody()))
    }

    /** The doctors online for [shopUid] now, so the app can offer the waiting room only when someone can take the patient. */
    public suspend fun onlineDoctors(shopUid: String): List<OnlineDoctor> =
        http.send(RxRequest("GET", "$BASE/online-doctors", query = mapOf("shop_uid" to shopUid)))
            .decode(OnlineDoctorsWire.serializer())
            .doctors.map { it.toModel() }

    /**
     * A request for [entry]'s route [path]: the queue uid goes in as the path's `{queue_uid}` and
     * as the credential. One that cannot be sent there names no entry: notFound, as the server
     * would say.
     */
    private fun queueRequest(method: String, path: String, entry: WaitingRoomEntry, body: RxRequestBody? = null): RxRequest {
        val queueUid = entry.queueUid
        if (!isPathSegment(queueUid) || !queueUid.all { it in '!'..'~' }) {
            throw RxError.NotFound()
        }
        return RxRequest(
            method,
            path,
            pathArguments = mapOf("queue_uid" to queueUid),
            headers = mapOf("Authorization" to "Queue $queueUid"),
            body = body,
        )
    }

    private companion object {
        const val BASE = "/v1/patient/waiting-room"

        fun JsonObject.toRequestBody(): RxRequestBody = RxRequestBody.json(toString())
    }
}
