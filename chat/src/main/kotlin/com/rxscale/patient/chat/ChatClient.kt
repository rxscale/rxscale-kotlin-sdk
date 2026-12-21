package com.rxscale.patient.chat

import com.rxscale.patient.core.ElapsedRealtime
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogLevel
import com.rxscale.patient.core.RxLogger
import com.rxscale.patient.core.RxRequest
import com.rxscale.patient.core.RxRequestBody
import com.rxscale.patient.core.RxResponse
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxTokenCache
import com.rxscale.patient.core.appForeground
import com.rxscale.patient.core.isPathSegment
import com.rxscale.patient.core.jwtExpiresAt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.DateTimeException
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The chat client of this [RxScale]: one instance per [RxScale]. */
public val RxScale.chat: ChatClient
    get() = client(ChatClient::class) { ChatClient(it.http, it.configuration.chatTokenProvider, it.configuration.logger, appForeground()) }

/** How often the chat reads, how long it waits at most after failures and how long typing is throttled; tests shorten them. */
internal data class ChatTimings(
    val poll: Duration = 4.seconds,
    val resync: Duration = 15.seconds,
    val typingThrottle: Duration = 4.seconds,
    val maxBackoff: Duration = 60.seconds,
)

/** The most characters (Unicode code points) the API accepts in one message, after the white space around it is removed. */
internal const val MAX_MESSAGE_LENGTH: Int = 8192

/**
 * The white space removed around a message: the 29 characters listed here, the same on every
 * platform of the SDK. Written out, because Kotlin's `Char.isWhitespace` and other platforms' sets
 * differ from it and from each other. All of them are single UTF-16 units.
 */
private val MESSAGE_WHITE_SPACE: Set<Char> = buildSet {
    addAll('\u0009'..'\u000D')
    addAll('\u001C'..'\u0020')
    add('\u0085')
    add('\u00A0')
    add('\u1680')
    addAll('\u2000'..'\u200A')
    add('\u2028')
    add('\u2029')
    add('\u202F')
    add('\u205F')
    add('\u3000')
}

/** [text] without the [MESSAGE_WHITE_SPACE] around it. */
internal fun trimMessage(text: String): String = text.trim { it in MESSAGE_WHITE_SPACE }

/**
 * The chat between the patient and their doctor, one conversation at a time. Every call throws an
 * [RxError] when it fails.
 *
 * The SDK gets into a conversation with an invite from your
 * [com.rxscale.patient.core.RxScaleConfiguration.chatTokenProvider], which your backend fetches
 * from the RxScale Management API. It redeems the invite for a session, which it keeps in memory
 * only. Before the session runs out, or when the API refuses it, the SDK asks your provider for a
 * new invite. An invite works once: give the SDK a new one on every call.
 *
 * A conversation uid that cannot be sent in a URL path names no conversation: every call fails
 * with [RxError.NotFound] without asking your provider. Without a chat token provider, every call
 * throws [IllegalStateException].
 */
public class ChatClient internal constructor(
    private val http: RxHttpClient,
    private val chatTokenProvider: (suspend (conversationUid: String) -> String)?,
    private val logger: RxLogger?,
    internal val foreground: Flow<Boolean>,
    internal val timings: ChatTimings = ChatTimings(),
    // The intervals are counted on the clock that goes on while the device sleeps.
    private val timeSource: TimeSource = ElapsedRealtime,
    private val clock: () -> Instant = Instant::now,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val conversations = HashMap<String, Conversation>()

    /**
     * Opens the conversation [conversationUid] and returns its session. It asks your chat token
     * provider for an invite and redeems it, unless a session that is still valid for more than 30
     * seconds is open already. The other calls open the conversation themselves; call this to
     * learn early whether the patient can get in.
     *
     * When the API refuses an invite (expired, used before, or for another conversation), the SDK
     * asks your provider for one more; when that is refused too, this fails with
     * [RxError.Unauthorized]. The API refuses the invites of an organisation without chat the same
     * way, without saying why: that is [RxError.Unauthorized] too. A failure of your provider is
     * [RxError.TokenProvider].
     */
    public suspend fun open(conversationUid: String): ChatSession {
        val conversation = conversation(conversationUid)
        val token = conversation.sessions.token()
        return ChatSession(conversationUid, jwtExpiresAt(token) ?: throw RxError.Server(200))
    }

    /**
     * The messages of [conversationUid], oldest first, with the ones this device has not sent yet
     * ([ChatDelivery.SENDING], [ChatDelivery.FAILED]) at the end. It starts with the latest 100
     * messages and then reads every 4 seconds what came after the newest one while the app is in the
     * foreground. Every 15 seconds it reads the latest 100 again, so a message deleted meanwhile
     * turns into its placeholder. Nothing is read while the app is in the background; back in the
     * foreground it reads at once. Older history is not read.
     *
     * Collectors of one conversation share these reads, which stop when the last collector stops.
     * The messages stay in memory, so collecting again starts with them.
     *
     * A read that fails with [RxError.Network], [RxError.Timeout], [RxError.RateLimited] or
     * [RxError.Server] is skipped, and so is the API's fixed `400 {"error": "Bad request"}`, which it
     * answers for some failures of its own: a read's inputs cannot be wrong. Any other
     * [RxError.Validation] ends the flow. After a failed read the next one
     * follows 4 seconds later, then twice as long after each further failure in a row (8, 16, 32
     * seconds), at most 60 seconds; a read that works and the return to the foreground go back to 4
     * seconds. Any other error ends the flow with that error, also an answer the SDK cannot read
     * ([RxError.Server] with a `2xx` status), and [RxError.FeatureUnavailable] when chat is switched
     * off for the organisation while the conversation is open.
     */
    public fun messages(conversationUid: String): Flow<List<ChatMessage>> =
        snapshots(conversationUid)
            .transform { snapshot ->
                snapshot.failure?.let { throw it }
                snapshot.messages?.let { emit(it) }
            }
            .distinctUntilChanged()

    /**
     * Sends [text] to the doctor, without the white space around it, and returns the sent
     * message. The message is in [messages] at once, as [ChatDelivery.SENDING]. When the send fails,
     * it stays there as [ChatDelivery.FAILED] until [retry] sends it again; the SDK does not send it
     * again by itself.
     *
     * Each message gets an id of its own ([ChatMessage.clientMessageUuid]), which the request
     * repeats after a network failure or a `502`, `503` or `504`, and [retry] sends again: the API
     * takes a message once, however often it arrives, and answers a repeat with the same message.
     * A text that is empty after trimming or longer than 8192 characters is refused with
     * [RxError.Validation] on the field `body`, without a request.
     */
    public suspend fun send(conversationUid: String, text: String): ChatMessage {
        val conversation = conversation(conversationUid)
        val message = ChatMessage(
            uid = null,
            sequenceNumber = null,
            sender = ChatSender.PATIENT,
            body = messageBody(text),
            isDeleted = false,
            createdAt = clock(),
            clientMessageUuid = UUID.randomUUID().toString(),
            delivery = ChatDelivery.SENDING,
        )
        conversation.addPending(message)
        return deliver(conversation, message)
    }

    /**
     * Sends again a [message] of [conversationUid] whose send failed ([ChatDelivery.FAILED], from
     * [messages]), with its own [ChatMessage.clientMessageUuid], and returns the sent message.
     * When the first send had reached the API after all, the API answers with that message, and the
     * conversation does not get it twice. Until then such a message shows twice in [messages]: as
     * sent, read from the conversation, and as failed, because the conversation's messages do not
     * carry the id this device gave it.
     *
     * @throws IllegalArgumentException when [message] is not a failed message of this conversation.
     */
    public suspend fun retry(conversationUid: String, message: ChatMessage): ChatMessage {
        val conversation = conversation(conversationUid)
        val sending = requireNotNull(message.clientMessageUuid?.let(conversation::resend)) {
            "Only a message of this conversation whose send failed can be sent again"
        }
        return deliver(conversation, sending)
    }

    /**
     * Tells the doctor that the patient has read [conversationUid] up to the message with sequence
     * number [upTo]. The marker never moves backwards: a number at or below the last one the API
     * accepted from this device sends nothing, and so does one below 1.
     */
    public suspend fun markRead(conversationUid: String, upTo: Long) {
        val conversation = conversation(conversationUid)
        if (upTo < 1) {
            return
        }
        conversation.readMutex.withLock {
            val marked = conversation.markedUpTo
            if (marked != null && upTo <= marked) {
                return
            }
            val body = buildJsonObject { put("up_to_sequence", upTo) }
            authorized(conversation) { bearer -> conversationRequest("POST", "/read", conversationUid, bearer, body = RxRequestBody.json(body.toString())) }
            conversation.markedUpTo = upTo
        }
    }

    /**
     * Tells the doctor that the patient is typing in [conversationUid]; call it as the patient
     * types. The doctor sees it for a few seconds after each call. At most one call in 4 seconds is
     * sent; the others return at once. A call that failed does not count.
     */
    public suspend fun typing(conversationUid: String) {
        val conversation = conversation(conversationUid)
        val claim = conversation.claimTyping(timings.typingThrottle) ?: return
        try {
            authorized(conversation) { bearer -> conversationRequest("POST", "/typing", conversationUid, bearer) }
        }
        catch (error: Throwable) {
            conversation.releaseTyping(claim)
            throw error
        }
    }

    /**
     * Whether the doctor is typing in [conversationUid], read at once and then as often as the API
     * asks (every 1.5 seconds while the doctor types, every 5 seconds otherwise) while the app is in
     * the foreground; nothing is read in the background, and back in the foreground it reads at
     * once. A read that fails with [RxError.Network], [RxError.Timeout], [RxError.RateLimited],
     * [RxError.Server] or the API's fixed `400 "Bad request"` is skipped, as for [messages]. After a
     * failed read the
     * next one follows after the last interval but at least 5 seconds later, then twice as long after
     * each further failure in a row, at most 60 seconds; a read that works and the return to the
     * foreground end that. Any other error ends the flow with that error.
     */
    public fun typingStatus(conversationUid: String): Flow<Boolean> = flow {
        val conversation = conversation(conversationUid)
        emitAll(
            typingPoll(foreground, timings.maxBackoff) {
                authorized(conversation) { bearer -> conversationRequest("GET", "/typing", conversationUid, bearer) }
                    .decode(TypingWire.serializer())
            },
        )
    }.distinctUntilChanged()

    /** The messages of [conversationUid] this device has not sent yet, sending or failed. */
    internal fun pendingMessages(conversationUid: String): List<ChatMessage> = conversation(conversationUid).pending()

    /**
     * [messages] with the reads' failures that can pass and the failure that ended them, for the
     * chat screen: it shows them instead of ending. After a failure that ended the reads, collecting
     * again starts them over, unless [restart] is `false`: the screen, recreated by a configuration
     * change, then shows the failure again without asking your provider.
     */
    internal fun snapshots(conversationUid: String, restart: Boolean = true): Flow<ChatSnapshot> = flow {
        val conversation = conversation(conversationUid)
        conversation.attach(restart) { scope.launch { runSync(conversation, conversationUid) } }
        try {
            emitAll(conversation.snapshots)
        }
        finally {
            conversation.detach()
        }
    }

    /** Reads [conversationUid] at once when its sync waits for its next read. */
    internal fun refresh(conversationUid: String) {
        conversation(conversationUid).wakes.tryEmit(Unit)
    }

    /** Runs [block] in the client's scope, on [context]: work that outlives the screen that started it, such as a send. */
    internal fun launch(context: CoroutineContext, block: suspend CoroutineScope.() -> Unit): Job = scope.launch(context, block = block)

    private suspend fun runSync(conversation: Conversation, conversationUid: String) {
        try {
            sync(
                foreground,
                conversation.wakes,
                timeSource,
                timings,
                newest = conversation::newestRead,
                readWindow = { readMessages(conversation, conversationUid, after = null) },
                readAfter = { readMessages(conversation, conversationUid, after = it) },
            ).collect(conversation::apply)
        }
        catch (error: RxError) {
            conversation.fail(error)
        }
        catch (error: CancellationException) {
            throw error
        }
        catch (error: Exception) {
            // Nothing the reads meet may end the app from the client's scope: anything else ends them
            // as an answer the SDK cannot use. The name of the error only, never its message.
            log("chat_sync_failed", RxLogLevel.ERROR, mapOf("error" to error.javaClass.simpleName))
            conversation.fail(RxError.Server(200))
        }
    }

    private suspend fun readMessages(conversation: Conversation, conversationUid: String, after: Long?): List<ChatMessage> {
        val query = buildMap {
            after?.let { put("after_sequence", it.toString()) }
            put("limit", PAGE_SIZE.toString())
        }
        val response = authorized(conversation) { bearer -> conversationRequest("GET", "/messages", conversationUid, bearer, query = query) }
        return try {
            response.decode(ListSerializer(MessageWire.serializer())).map(MessageWire::toModel)
        }
        catch (_: DateTimeException) {
            // A time java.time cannot hold.
            throw RxError.Server(response.status)
        }
    }

    private suspend fun deliver(conversation: Conversation, message: ChatMessage): ChatMessage {
        val clientMessageUuid = message.clientMessageUuid!!
        val accepted = try {
            val body = buildJsonObject {
                put("client_message_uuid", clientMessageUuid)
                put("body", message.body)
            }
            val response = authorized(conversation) { bearer ->
                conversationRequest(
                    "POST",
                    "/messages",
                    conversation.uid,
                    bearer,
                    // The API takes a message once per client_message_uuid, so the request is safe to repeat.
                    headers = mapOf("Idempotency-Key" to clientMessageUuid),
                    body = RxRequestBody.json(body.toString()),
                )
            }
            val wire = response.decode(AcceptedWire.serializer())
            if (wire.clientMessageUuid != clientMessageUuid) {
                throw RxError.Server(response.status)
            }
            val createdAt = try {
                Instant.ofEpochSecond(wire.createdAt)
            }
            catch (_: DateTimeException) {
                throw RxError.Server(response.status)
            }
            message.copy(uid = wire.uid, sequenceNumber = wire.sequenceNumber, createdAt = createdAt, delivery = ChatDelivery.SENT)
        }
        catch (error: Throwable) {
            conversation.markFailed(clientMessageUuid)
            throw error
        }
        conversation.confirm(clientMessageUuid, accepted)
        return accepted
    }

    /**
     * Sends [request] with the conversation's session. On a `401` it opens a new session once and
     * sends the request again; a second `401` is the result.
     */
    private suspend fun authorized(conversation: Conversation, request: (bearer: String) -> RxRequest): RxResponse {
        val session = conversation.sessions.token()
        try {
            return http.send(request("Bearer $session"))
        }
        catch (error: RxError.Unauthorized) {
            // Only the API's refusal of the session asks for a new one; a 401 or 403 without its
            // code (a proxy's page, for example) would spend an invite for nothing.
            if (error.code != SESSION_REFUSED) {
                throw error
            }
            log("chat_session_refused", RxLogLevel.INFO)
            conversation.sessions.invalidate(session)
        }
        return http.send(request("Bearer ${conversation.sessions.token()}"))
    }

    private fun conversationRequest(
        method: String,
        route: String,
        conversationUid: String,
        bearer: String,
        query: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        body: RxRequestBody? = null,
    ): RxRequest = RxRequest(
        method,
        "$CONVERSATIONS/{conversation_uid}$route",
        pathArguments = mapOf("conversation_uid" to conversationUid),
        query = query,
        headers = headers + ("Authorization" to bearer),
        body = body,
    )

    private fun conversation(conversationUid: String): Conversation {
        val provider = checkNotNull(chatTokenProvider) { "RxScaleConfiguration.chatTokenProvider is not set; the chat needs it" }
        if (!isPathSegment(conversationUid)) {
            throw RxError.NotFound()
        }
        return synchronized(conversations) {
            conversations.getOrPut(conversationUid) {
                Conversation(conversationUid, RxTokenCache { redeem(conversationUid, provider) }, timeSource)
            }
        }
    }

    /**
     * A session for [conversationUid]: an invite from [provider], redeemed. A refused invite (any
     * `4xx` the redeem answers with a message, or a session for another conversation) is followed by
     * one more; when that one is refused too, the patient cannot get in: [RxError.Unauthorized].
     */
    private suspend fun redeem(conversationUid: String, provider: suspend (String) -> String): String {
        for (attempt in 1..2) {
            val invite = invite(conversationUid, provider)
            val body = buildJsonObject { put("token", invite) }
            val response = try {
                http.send(RxRequest("POST", REDEEM, body = RxRequestBody.json(body.toString())))
            }
            catch (_: RxError.Validation) {
                null
            }
            val redeemed = response?.decode(RedeemedWire.serializer())
            if (response != null && redeemed != null && redeemed.conversationUid == conversationUid) {
                val token = redeemed.sessionToken
                // The SDK opens a new session before this one ends, so it must be able to read when that is;
                // and the session goes into a header.
                if (jwtExpiresAt(token) == null || token.isEmpty() || !token.all { it in '!'..'~' }) {
                    throw RxError.Server(response.status)
                }
                return token
            }
            log("chat_invite_refused", RxLogLevel.WARNING, mapOf("attempt" to attempt.toString()))
        }
        throw RxError.Unauthorized(code = null)
    }

    /** An invite from [provider]; its failure is [RxError.TokenProvider], logged like a failure of the booking-token provider. */
    private suspend fun invite(conversationUid: String, provider: suspend (String) -> String): String = try {
        provider(conversationUid)
    }
    catch (cancelled: CancellationException) {
        // Our own cancellation goes on as it is; one from inside the provider (a timeout there) is its failure.
        currentCoroutineContext().ensureActive()
        throw providerFailure(cancelled)
    }
    catch (error: Exception) {
        throw providerFailure(error)
    }

    private fun providerFailure(cause: Throwable): RxError.TokenProvider {
        log("http_error", RxLogLevel.WARNING, mapOf("method" to "POST", "status" to "token_provider", "error" to "tokenProvider"))
        return RxError.TokenProvider(cause)
    }

    private fun log(name: String, level: RxLogLevel, attributes: Map<String, String> = emptyMap()) {
        logger?.log(RxLogEvent(name, level, attributes))
    }

    private companion object {
        const val REDEEM = "/v1/patient/chat/token/redeem"
        const val CONVERSATIONS = "/v1/patient/chat/conversations"

        /** The code of the API's `401` for a session it does not take (expired, revoked, or for another conversation). */
        const val SESSION_REFUSED = "invalid_token"
    }
}

/** [text] without the white space around it, as a message's body; refused as the API would refuse it. */
internal fun messageBody(text: String): String {
    val body = trimMessage(text)
    if (body.codePointCount(0, body.length) !in 1..MAX_MESSAGE_LENGTH) {
        throw RxError.Validation(fields = mapOf("body" to listOf("Length must be between 1 and $MAX_MESSAGE_LENGTH.")), messages = emptyList())
    }
    return body
}
