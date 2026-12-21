package com.rxscale.patient.scheduling

import com.rxscale.patient.core.JoinPayload
import com.rxscale.patient.core.RxAuth
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxJoinPayloads
import com.rxscale.patient.core.RxRequest
import com.rxscale.patient.core.RxRequestBody
import com.rxscale.patient.core.RxResponse
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.isPathSegment
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** The scheduling client of this [RxScale]: one instance per [RxScale]. */
public val RxScale.scheduling: SchedulingClient
    get() = client(SchedulingClient::class) { SchedulingClient(it.http, it.bookingAuth, it.joinPayloads) }

/**
 * Finds appointment types and free slots, books, cancels and rebooks appointments, and gets what a
 * video call needs to join. Every call throws an [com.rxscale.patient.core.RxError] when it fails.
 *
 * [appointmentTypes] and [searchSlots] need no patient. The other calls act for the signed-in
 * patient and need [com.rxscale.patient.core.RxScaleConfiguration.bookingTokenProvider].
 */
public class SchedulingClient internal constructor(
    private val http: RxHttpClient,
    private val bookingAuth: RxAuth?,
    private val joinPayloads: RxJoinPayloads,
) {
    private val holdKeys = IntentKeys()
    private val confirmKeys = IntentKeys()
    private val rebookKeys = IntentKeys()

    /** The active appointment types of [shopUid], by name. */
    public suspend fun appointmentTypes(shopUid: String): List<AppointmentType> =
        http.send(RxRequest("GET", "$BASE/appointment-types", query = mapOf("shop_uid" to shopUid)))
            .decode(AppointmentTypesWire.serializer())
            .data.map { it.toModel() }

    /**
     * The free slots matching [query]. A window longer than 31 days, or one that does not end
     * after it starts, is refused with [com.rxscale.patient.core.RxError.Validation] without a request.
     */
    public suspend fun searchSlots(query: SlotQuery): List<Slot> {
        val from = query.from.epochSecond
        val to = query.to.epochSecond
        // The server's own rules and messages, so the app sees one error whichever side refuses.
        if (to <= from) {
            throw RxError.Validation(mapOf("to" to listOf("Slot search 'to' must be after 'from'.")), emptyList())
        }
        if (to - from > MAX_SLOT_WINDOW_SECONDS) {
            throw RxError.Validation(mapOf("to" to listOf("Slot search window cannot exceed 31 days.")), emptyList())
        }
        val body = buildJsonObject {
            put("shop_uid", query.shopUid)
            put("appointment_type_uid", query.appointmentTypeUid)
            put("from", from)
            put("to", to)
            query.doctorUid?.let { put("doctor_uid", it) }
            query.timeZone?.let { put("timezone", it) }
        }
        return http.send(RxRequest("POST", "$BASE/slots/search", body = body.toRequestBody()))
            .decode(SlotsWire.serializer())
            .slots.map { it.toModel() }
    }

    /**
     * Reserves [slot] for the patient. Calling it again for the same slot and [visitReason] after
     * a failure repeats the same request, so it cannot reserve the slot twice.
     */
    public suspend fun hold(slot: Slot, visitReason: String? = null): Hold {
        val auth = requireBookingAuth()
        val start = slot.start.epochSecond
        val body = buildJsonObject {
            put("doctor_uid", slot.doctorUid)
            put("appointment_type_uid", slot.appointmentTypeUid)
            put("start_date", start)
            visitReason?.let { put("visit_reason", it) }
        }
        val intent = HoldIntent(slot.doctorUid, slot.appointmentTypeUid, start, visitReason)
        val response = holdKeys.send(intent) { key ->
            RxRequest("POST", "$BASE/holds", headers = mapOf(IDEMPOTENCY_KEY to key), body = body.toRequestBody(), auth = auth)
        }
        return response.decode(HoldWire.serializer()).toModel(slot)
    }

    /**
     * Books [hold]. [ConfirmResult.PaymentRequired] when its appointment type has a price.
     *
     * Sends an `Idempotency-Key` and keeps it for every retry of this hold until the server
     * answers. A lost answer, for example [RxError.Network] or [RxError.Timeout], is safe to
     * repeat: calling [confirm] again returns the appointment the first call booked.
     */
    public suspend fun confirm(hold: Hold): ConfirmResult {
        val auth = requireBookingAuth()
        val response = try {
            confirmKeys.send(ConfirmIntent(hold.uid)) { key ->
                RxRequest(
                    "POST",
                    "$BASE/holds/{uid}/confirm",
                    pathArguments = uidArgument(hold.uid),
                    headers = mapOf(IDEMPOTENCY_KEY to key),
                    auth = auth,
                )
            }
        }
        catch (_: RxError.PaymentRequired) {
            return ConfirmResult.PaymentRequired
        }
        return ConfirmResult.Confirmed(response.decode(AppointmentWire.serializer()).toModel())
    }

    /** Cancels the appointment, with an optional [reason] for the practice. */
    public suspend fun cancel(appointmentUid: String, reason: String? = null) {
        val auth = requireBookingAuth()
        val body = buildJsonObject { reason?.let { put("reason", it) } }
        http.send(
            RxRequest("POST", "$BASE/appointments/{uid}/cancel", pathArguments = uidArgument(appointmentUid), body = body.toRequestBody(), auth = auth),
        )
    }

    /**
     * Moves the appointment to [newStartDate], with [newDoctorUid] or the same doctor, and returns
     * the new appointment's uid. The old appointment is cancelled.
     */
    public suspend fun rebook(appointmentUid: String, newStartDate: Instant, newDoctorUid: String? = null): String {
        val auth = requireBookingAuth()
        val uid = uidArgument(appointmentUid)
        val start = newStartDate.epochSecond
        val body = buildJsonObject {
            put("new_start_date", start)
            newDoctorUid?.let { put("new_doctor_uid", it) }
        }
        val response = rebookKeys.send(RebookIntent(appointmentUid, start, newDoctorUid)) { key ->
            RxRequest("POST", "$BASE/appointments/{uid}/rebook", pathArguments = uid, headers = mapOf(IDEMPOTENCY_KEY to key), body = body.toRequestBody(), auth = auth)
        }
        return response.decode(RebookWire.serializer()).appointmentUid
    }

    /**
     * What the video call of the appointment needs. The server allows it from 10 minutes before
     * the start until 60 minutes after the end; outside that window this throws an error whose
     * [isOutsideJoinWindow] is `true`. A cancelled appointment fails with [RxError.NotFound].
     */
    public suspend fun join(appointmentUid: String): JoinPayload {
        val auth = requireBookingAuth()
        val response = http.send(RxRequest("POST", "$BASE/appointments/{uid}/join", pathArguments = uidArgument(appointmentUid), auth = auth))
        val join = response.decode(JoinWire.serializer())
        // A token that names no video host cannot be joined: the answer is unusable, as if undecodable.
        return joinPayloads.resolve(join.roomName, join.token, Instant.ofEpochSecond(join.expiresAt))
            ?: throw RxError.Server(response.status)
    }

    private fun requireBookingAuth(): RxAuth = checkNotNull(bookingAuth) {
        "Set RxScaleConfiguration.bookingTokenProvider to book, cancel, rebook or join appointments"
    }

    /** Sends [request] with the key of [intent] and drops the key once the server answered for it. */
    private suspend fun IntentKeys.send(intent: Any, request: (key: String) -> RxRequest): RxResponse {
        val key = key(intent)
        val response = try {
            http.send(request(key))
        }
        catch (conflict: RxError.Conflict) {
            finish(intent, key)
            throw conflict
        }
        finish(intent, key)
        return response
    }

    private data class ConfirmIntent(val holdUid: String)

    private data class HoldIntent(val doctorUid: String, val appointmentTypeUid: String, val start: Long, val visitReason: String?)

    private data class RebookIntent(val appointmentUid: String, val start: Long, val doctorUid: String?)

    private companion object {
        const val BASE = "/v1/scheduling"
        const val IDEMPOTENCY_KEY = "Idempotency-Key"
        const val MAX_SLOT_WINDOW_SECONDS = 31L * 24 * 60 * 60

        /**
         * [uid] as the `{uid}` of a route. A uid that cannot be one path segment names no
         * appointment: notFound, as the server would say.
         */
        fun uidArgument(uid: String): Map<String, String> = if (isPathSegment(uid)) mapOf("uid" to uid) else throw RxError.NotFound()

        fun JsonObject.toRequestBody(): RxRequestBody = RxRequestBody.json(toString())
    }
}
