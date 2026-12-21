package com.rxscale.patient.video.waitingroom

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// The JSON the waiting-room routes answer with. Fields the SDK does not use are ignored.

@Serializable
internal class RegisteredWire(@SerialName("queue_uid") val queueUid: String)

@Serializable
internal class StatusWire(
    val status: String,
    val position: Int,
    @SerialName("estimated_wait_minutes") val estimatedWaitMinutes: Int,
    @SerialName("online_doctor_count") val onlineDoctorCount: Int,
) {
    /** The status, or `null` for a state the SDK does not know. */
    fun toModel(): WaitingRoomStatus? = when (status) {
        "WAITING" -> WaitingRoomStatus.Waiting(position, estimatedWaitMinutes, onlineDoctorCount)
        "ALLOCATED" -> WaitingRoomStatus.Allocated
        "TIMED_OUT" -> WaitingRoomStatus.TimedOut
        "CANCELLED" -> WaitingRoomStatus.Cancelled
        else -> null
    }
}

@Serializable
internal class VideoTokenWire(val token: String, @SerialName("video_room_id") val videoRoomId: String)

@Serializable
internal class PhoneWire(
    @SerialName("has_phone") val hasPhone: Boolean,
    @SerialName("phone_masked") val phoneMasked: String? = null,
) {
    // The server sends "" when no number is on file.
    fun toModel(): WaitingRoomPhone = WaitingRoomPhone(hasPhone, phoneMasked?.takeIf { it.isNotEmpty() })
}

@Serializable
internal class OnlineDoctorsWire(val doctors: List<OnlineDoctorWire>)

@Serializable
internal class OnlineDoctorWire(val uid: String, @SerialName("display_name") val displayName: String? = null) {
    fun toModel(): OnlineDoctor = OnlineDoctor(uid, displayName)
}
