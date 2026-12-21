package com.rxscale.patient.chat

import java.time.Instant

/**
 * An open chat: the conversation of [conversationUid], and when the SDK's access to it ends,
 * [expiresAt]. Before then the SDK opens it again by itself, with a new invite from your
 * [com.rxscale.patient.core.RxScaleConfiguration.chatTokenProvider].
 */
public data class ChatSession(
    public val conversationUid: String,
    public val expiresAt: Instant,
)

/** Who wrote a [ChatMessage]. */
public enum class ChatSender {
    /** The patient, on this device or another one. */
    PATIENT,

    /** The doctor. */
    DOCTOR,

    /**
     * Someone other than the patient whom this SDK version does not name, for example a kind of
     * sender the API adds after this version. Show such a message on the doctor's side, without
     * naming the doctor.
     */
    OTHER,
}

/** Where a [ChatMessage] stands. */
public enum class ChatDelivery {
    /** Written on this device and being sent. */
    SENDING,

    /** Accepted by the API; every message of the conversation's list is sent. */
    SENT,

    /** Written on this device, but not sent: [ChatClient.retry] sends it again. */
    FAILED,
}

/**
 * One message of a conversation.
 *
 * @property uid the server's uid; `null` while the message is [ChatDelivery.SENDING] or
 *   [ChatDelivery.FAILED].
 * @property sequenceNumber its place in the conversation, counting up from 1; `null` while it has
 *   no [uid].
 * @property body the text. A deleted message keeps its place with an empty body and [isDeleted].
 *   A message whose text the server cannot return, and one of a kind this SDK version cannot show
 *   (anything but text), have an empty body without [isDeleted].
 * @property createdAt when the API accepted it, or when it was written on this device while it
 *   is not sent.
 * @property clientMessageUuid the id this device gave a message it sent, which makes sending it
 *   again safe; `null` for the other messages.
 */
public data class ChatMessage(
    public val uid: String?,
    public val sequenceNumber: Long?,
    public val sender: ChatSender,
    public val body: String,
    public val isDeleted: Boolean,
    public val createdAt: Instant,
    public val clientMessageUuid: String?,
    public val delivery: ChatDelivery,
) {
    /** Leaves the text out: it is the patient's or the doctor's words. */
    override fun toString(): String =
        "ChatMessage(uid=$uid, sequenceNumber=$sequenceNumber, sender=$sender, " +
            "body=${if (body.isEmpty()) "\"\"" else "<redacted>"}, isDeleted=$isDeleted, createdAt=$createdAt, " +
            "clientMessageUuid=$clientMessageUuid, delivery=$delivery)"
}
