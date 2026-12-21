package com.rxscale.patient.chat

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

/** The answer of `POST /v1/patient/chat/token/redeem`. */
@Serializable
internal class RedeemedWire(
    @SerialName("session_token") val sessionToken: String,
    @SerialName("conversation_uid") val conversationUid: String,
)

/** The `message_type` of a text message, the only kind this SDK version shows. */
private const val TEXT_MESSAGE = "TEXT"

/** One message of `GET …/messages`. */
@Serializable
internal class MessageWire(
    val uid: String,
    @SerialName("sequence_number") val sequenceNumber: Long,
    @SerialName("sender_type") val senderType: String,
    @SerialName("message_type") val messageType: String? = null,
    @SerialName("is_deleted") val isDeleted: Boolean,
    @SerialName("created_at") val createdAt: Long,
    val body: String,
) {
    /**
     * The message. A sender the SDK does not know is [ChatSender.OTHER], and a message that is not
     * text has no body: the screen shows that it cannot be shown.
     */
    fun toModel(): ChatMessage {
        val sender = when (senderType) {
            "PATIENT" -> ChatSender.PATIENT
            "DOCTOR" -> ChatSender.DOCTOR
            else -> ChatSender.OTHER
        }
        val text = messageType == null || messageType == TEXT_MESSAGE
        return ChatMessage(
            uid = uid,
            sequenceNumber = sequenceNumber,
            sender = sender,
            body = if (isDeleted || !text) "" else body,
            isDeleted = isDeleted,
            createdAt = Instant.ofEpochSecond(createdAt),
            clientMessageUuid = null,
            delivery = ChatDelivery.SENT,
        )
    }
}

/** The answer of `POST …/messages`: the message, a new one or the one the API took before. */
@Serializable
internal class AcceptedWire(
    val uid: String,
    @SerialName("sequence_number") val sequenceNumber: Long,
    @SerialName("client_message_uuid") val clientMessageUuid: String,
    @SerialName("created_at") val createdAt: Long,
)

/** The answer of `GET …/typing`. */
@Serializable
internal class TypingWire(
    val typing: Boolean,
    @SerialName("poll_interval_ms") val pollIntervalMs: Long,
)
