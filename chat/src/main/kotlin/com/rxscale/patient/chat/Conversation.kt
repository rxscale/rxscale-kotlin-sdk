package com.rxscale.patient.chat

import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxTokenCache
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import java.util.TreeMap
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * What the chat shows of one conversation at a moment.
 *
 * @property messages the conversation's messages ordered by sequence number, then the ones this
 *   device has not sent yet; `null` until the first read.
 * @property readError the last read failed with this error, which can pass; `null` after a read
 *   that worked.
 * @property failure the sync ended with this error; it starts again with the next collector.
 * @property answered the reads have an outcome since they last started: a read that worked, a
 *   failure that can pass, or the failure that ended them. Until then the messages are the ones
 *   kept in memory.
 */
internal data class ChatSnapshot(
    val messages: List<ChatMessage>?,
    val readError: RxError? = null,
    val failure: RxError? = null,
    val answered: Boolean = true,
)

/**
 * One conversation of a [ChatClient], kept in memory for the client's life: its session, its
 * messages ordered by sequence number without duplicates, the messages this device has not sent
 * yet, the read marker and the typing throttle. Nothing of it is written to disk.
 */
internal class Conversation(val uid: String, val sessions: RxTokenCache, private val timeSource: TimeSource) {
    private val lock = Any()
    private val window = TreeMap<Long, ChatMessage>()

    /** The newest sequence number a read returned, `0` for a read without messages; `null` before the first read. */
    private var newestRead: Long? = null
    private val outbox = LinkedHashMap<String, ChatMessage>()
    private var readError: RxError? = null
    private var failure: RxError? = null
    private var answered = false
    private val state = MutableStateFlow(ChatSnapshot(messages = null))

    private var collectors = 0
    private var sync: Job? = null
    private var typingMark: TimeMark? = null

    val snapshots: StateFlow<ChatSnapshot>
        get() = state

    /** Reads at once when the sync waits for its next read. */
    val wakes: MutableSharedFlow<Unit> = MutableSharedFlow(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Held while a read marker is sent, so that a lower one never follows a higher one. */
    val readMutex: Mutex = Mutex()

    /** The highest sequence number the server accepted as read; guarded by [readMutex]. */
    var markedUpTo: Long? = null

    fun newestRead(): Long? = synchronized(lock) { newestRead }

    /**
     * A collector starts watching. The first one starts the sync with [start]. One that comes after
     * the sync ended with a failure starts it over when [restart] is set; without it (the chat
     * screen, recreated by a configuration change) it watches the failure.
     */
    fun attach(restart: Boolean, start: () -> Job): Unit = synchronized(lock) {
        collectors++
        if (failure != null && restart || sync == null && failure == null) {
            sync?.cancel()
            failure = null
            readError = null
            answered = false
            publish()
            sync = start()
        }
    }

    /** A collector stops watching; the last one stops the sync. */
    fun detach(): Unit = synchronized(lock) {
        collectors--
        if (collectors == 0) {
            sync?.cancel()
            sync = null
        }
    }

    fun apply(event: SyncEvent): Unit = synchronized(lock) {
        when (event) {
            is SyncEvent.Window -> received(event.messages)
            is SyncEvent.After -> received(event.messages)
            is SyncEvent.Failed -> readError = event.error
            is SyncEvent.Foreground -> return
        }
        answered = true
        publish()
    }

    fun fail(error: RxError): Unit = synchronized(lock) {
        failure = error
        answered = true
        publish()
    }

    fun addPending(message: ChatMessage): Unit = synchronized(lock) {
        outbox[message.clientMessageUuid!!] = message
        publish()
    }

    /** The failed message [clientMessageUuid] as sending again; `null` when no such send failed. */
    fun resend(clientMessageUuid: String): ChatMessage? = synchronized(lock) {
        val failed = outbox[clientMessageUuid]?.takeIf { it.delivery == ChatDelivery.FAILED } ?: return null
        val sending = failed.copy(delivery = ChatDelivery.SENDING)
        outbox[clientMessageUuid] = sending
        publish()
        sending
    }

    fun markFailed(clientMessageUuid: String): Unit = synchronized(lock) {
        val message = outbox[clientMessageUuid] ?: return
        outbox[clientMessageUuid] = message.copy(delivery = ChatDelivery.FAILED)
        publish()
    }

    /** [accepted] is in the conversation now: it leaves the outbox and takes its place by sequence number. */
    fun confirm(clientMessageUuid: String, accepted: ChatMessage): Unit = synchronized(lock) {
        outbox.remove(clientMessageUuid)
        val sequence = accepted.sequenceNumber!!
        val read = window[sequence]
        window[sequence] = if (read != null && read.uid == accepted.uid) read.copy(clientMessageUuid = clientMessageUuid) else accepted
        publish()
    }

    fun pending(): List<ChatMessage> = synchronized(lock) { outbox.values.toList() }

    /** Claims the typing call when the last one is more than [throttle] ago; `null` while throttled. */
    fun claimTyping(throttle: Duration): TimeMark? = synchronized(lock) {
        val last = typingMark
        if (last != null && last.elapsedNow() < throttle) {
            return null
        }
        timeSource.markNow().also { typingMark = it }
    }

    /** A typing call that failed does not count for the throttle. */
    fun releaseTyping(claim: TimeMark): Unit = synchronized(lock) {
        if (typingMark === claim) {
            typingMark = null
        }
    }

    /** Holds [lock]. A message read again replaces the one at its place; one this device sent keeps its client uuid. */
    private fun received(messages: List<ChatMessage>) {
        for (message in messages) {
            val sequence = message.sequenceNumber!!
            val known = window[sequence]
            window[sequence] = if (known != null && known.uid == message.uid && known.clientMessageUuid != null) {
                message.copy(clientMessageUuid = known.clientMessageUuid)
            }
            else {
                message
            }
        }
        newestRead = maxOf(newestRead ?: 0, messages.maxOfOrNull { it.sequenceNumber!! } ?: 0)
        readError = null
    }

    /** Holds [lock]. */
    private fun publish() {
        state.value = ChatSnapshot(
            messages = if (newestRead == null) null else window.values.toList() + outbox.values,
            readError = readError,
            failure = failure,
            answered = answered,
        )
    }
}
