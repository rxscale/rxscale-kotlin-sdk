package com.rxscale.patient.chat

import com.rxscale.patient.core.RxError
import java.time.LocalDate
import java.time.ZoneId

/** What the chat screen shows; [tag] names it in the test tag `rx_chat_state_<tag>`. */
internal enum class ChatPhase(val tag: String) {
    /** Until the first read arrives. */
    LOADING("loading"),

    /** The conversation, with messages. */
    READY("ready"),

    /** The conversation, without messages yet. */
    EMPTY("empty"),

    /** The first read failed for the connection; the screen reads again by itself. */
    OFFLINE("offline"),

    /**
     * The first read failed otherwise, or the chat failed in a way that trying again may fix: the
     * screen tries again by itself.
     */
    LOAD_FAILED("load_failed"),

    /** Chat was switched off for the organisation while the chat was open, or the conversation does not exist. */
    UNAVAILABLE("unavailable"),

    /** The patient's access was refused: the invites (also for an organisation without chat), or the session. */
    UNAUTHORIZED("unauthorized"),
    ;

    /** The screen offers "Try again". */
    val offersRetry: Boolean
        get() = this == OFFLINE || this == LOAD_FAILED || this == UNAUTHORIZED

    /** The screen shows the conversation and the composer. */
    val showsConversation: Boolean
        get() = this == READY || this == EMPTY
}

/**
 * The chat screen's state.
 *
 * @property reconnecting a read failed while the conversation is shown; the next one follows by itself.
 * @property doctorTyping the doctor is typing, shown only with the conversation.
 */
internal data class ChatScreenState(
    val phase: ChatPhase,
    val messages: List<ChatMessage> = emptyList(),
    val reconnecting: Boolean = false,
    val doctorTyping: Boolean = false,
)

/** The screen's state for the client's [snapshot] (`null` before the first one) and the doctor's typing. */
internal fun chatScreenState(snapshot: ChatSnapshot?, doctorTyping: Boolean): ChatScreenState {
    val failure = snapshot?.failure
    val messages = snapshot?.messages
    val phase = when {
        failure != null -> when (failure) {
            is RxError.Unauthorized -> ChatPhase.UNAUTHORIZED
            is RxError.FeatureUnavailable, is RxError.NotFound -> ChatPhase.UNAVAILABLE
            else -> ChatPhase.LOAD_FAILED
        }
        messages == null -> when (snapshot?.readError) {
            null -> ChatPhase.LOADING
            is RxError.Network, is RxError.Timeout -> ChatPhase.OFFLINE
            else -> ChatPhase.LOAD_FAILED
        }
        messages.isEmpty() -> ChatPhase.EMPTY
        else -> ChatPhase.READY
    }
    return ChatScreenState(
        phase = phase,
        messages = if (phase.showsConversation) messages.orEmpty() else emptyList(),
        reconnecting = phase.showsConversation && snapshot?.readError != null,
        doctorTyping = phase.showsConversation && doctorTyping,
    )
}

/** One row of the message list: a day's separator, or a message. */
internal sealed interface ChatRow {
    /**
     * Stable across reads, so the list keeps its place: a message keeps its key when it is sent.
     * Unique in a list from [chatRows]: a day comes at most once, and a message's key and a day's
     * key differ in their first word.
     */
    val key: String

    data class Day(val date: LocalDate) : ChatRow {
        override val key: String
            get() = "day $date"
    }

    data class Message(val message: ChatMessage) : ChatRow {
        override val key: String
            get() = message.clientMessageUuid?.let { "sent $it" } ?: "uid ${message.uid}"
    }
}

/**
 * [messages] in their order, with a [ChatRow.Day] before the first message of each day in [zone].
 * The days only go forward: a message dated before the last day shown (a message not sent yet,
 * dated by the device's clock and kept at the end) joins that day, so no day comes twice.
 */
internal fun chatRows(messages: List<ChatMessage>, zone: ZoneId): List<ChatRow> = buildList {
    var day: LocalDate? = null
    for (message in messages) {
        val date = message.createdAt.atZone(zone).toLocalDate()
        if (day == null || date.isAfter(day)) {
            add(ChatRow.Day(date))
            day = date
        }
        add(ChatRow.Message(message))
    }
}

/** What the composer allows for [text]: sending it, and whether it says the text is too long. */
internal data class ComposerState(val canSend: Boolean, val tooLong: Boolean)

internal fun composerState(text: String): ComposerState {
    val body = trimMessage(text)
    val length = body.codePointCount(0, body.length)
    return ComposerState(canSend = length in 1..MAX_MESSAGE_LENGTH, tooLong = length > MAX_MESSAGE_LENGTH)
}

/**
 * What screen readers announce: the newest message from someone other than the patient that
 * arrived after the screen first showed the conversation ([firstShown], the uids it showed then).
 * `null` before one arrives, and when that message is deleted: the one before is not announced
 * again.
 */
internal fun announcement(messages: List<ChatMessage>, firstShown: Set<String>): ChatMessage? =
    messages.lastOrNull { it.sender != ChatSender.PATIENT && it.uid != null && it.uid !in firstShown }?.takeIf { !it.isDeleted }

/**
 * The newest sequence the screen may mark as read: the highest sequence among [messages] that is
 * also in [visible], or null when the screen is not [resumed] or nothing on screen has a sequence.
 * A sequence the list has not reached is not in [visible], so it is not marked.
 */
internal fun visibleReadTarget(visible: Set<Long>, messages: List<ChatMessage>, resumed: Boolean): Long? {
    if (!resumed) {
        return null
    }
    val shown = messages.mapNotNull { it.sequenceNumber }.toSet()
    return visible.filter { it in shown }.maxOrNull()
}

/**
 * Sequence numbers of the message rows whose [ChatRow.key] is in [visibleKeys]. A day's separator
 * and a key the list no longer has are skipped. Item keys stay with their rows when a new message
 * is inserted at the start of the reversed list, so a layout that has not caught up still names
 * the rows it showed.
 */
internal fun sequencesForVisibleKeys(rows: List<ChatRow>, visibleKeys: Iterable<*>): Set<Long> {
    val byKey = rows.associateBy { it.key }
    return visibleKeys.mapNotNull { key ->
        if (key !is String) {
            return@mapNotNull null
        }
        (byKey[key] as? ChatRow.Message)?.message?.sequenceNumber
    }.toSet()
}
