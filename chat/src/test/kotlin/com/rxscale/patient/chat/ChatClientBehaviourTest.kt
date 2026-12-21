package com.rxscale.patient.chat

import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** [ChatClient] against a scripted server, in real time with short intervals. */
class ChatClientBehaviourTest {
    private val server = ChatServer()

    @Before
    fun startServer() {
        server.start()
        server.messages(message(1), message(2, ChatSender.PATIENT))
        server.answer(TYPING_ROUTE, """{"ok":true}""")
        server.answer(TYPING_STATUS_ROUTE, """{"typing":false,"poll_interval_ms":5000}""")
    }

    @After
    fun stopServer() {
        server.close()
    }

    private suspend fun waitFor(what: String, condition: () -> Boolean) {
        try {
            withTimeout(5.seconds) { while (!condition()) delay(10) }
        }
        catch (_: Exception) {
            fail("timed out waiting for $what")
        }
    }

    private fun windowReads() = server.count(MESSAGES_ROUTE) { it == "limit=100" }

    private fun afterReads() = server.count(MESSAGES_ROUTE) { it?.startsWith("after_sequence=") == true }

    @Test
    fun theReadsAfterTheWindowAskForWhatCameAfterTheNewestMessage() = runBlocking {
        val client = server.client()
        val job = launch { client.messages(CONVERSATION).collect {} }
        waitFor("a read after the window") { afterReads() > 0 }
        job.cancel()
        val after = server.requests.first { it.query?.startsWith("after_sequence=") == true }
        assertEquals("after_sequence=2&limit=100", after.query)
        assertEquals("Bearer $SESSION_TOKEN", after.authorization)
    }

    @Test
    fun collectorsShareOneSyncWhichStopsWithTheLastOne() = runBlocking {
        val client = server.client()
        val first = launch { client.messages(CONVERSATION).collect {} }
        waitFor("the first read") { windowReads() == 1 }
        // A second collector joins the sync that runs: it does not start one of its own.
        val second = launch { client.messages(CONVERSATION).collect {} }
        waitFor("several reads") { afterReads() >= 3 }
        assertEquals("one window for both collectors", 1, windowReads())

        first.cancel()
        val reads = afterReads()
        waitFor("reads go on for the second collector") { afterReads() > reads + 1 }

        second.cancel()
        delay(200)
        val stopped = server.requests.size
        delay(500)
        assertEquals("no read after the last collector stopped", stopped, server.requests.size)
    }

    @Test
    fun collectingAgainStartsWithTheMessagesInMemory() = runBlocking {
        val client = server.client()
        val first = client.messages(CONVERSATION).first()
        server.answer(MESSAGES_ROUTE, "[]", delayMillis = 3_000)
        val again = withTimeout(1.seconds) { client.messages(CONVERSATION).first() }
        assertEquals(first, again)
        assertEquals(listOf(message(1), message(2, ChatSender.PATIENT)), again)
    }

    @Test
    fun aSentMessageIsInTheListAtOnceAndThenTakesItsPlace() = runBlocking {
        val client = server.client()
        val lists = CopyOnWriteArrayList<List<ChatMessage>>()
        val job = launch { client.messages(CONVERSATION).collect { lists += it } }
        waitFor("the window") { lists.isNotEmpty() }
        server.accepts(3, delayMillis = 300)

        val sent = async { client.send(CONVERSATION, "  Thank you.  ") }
        waitFor("the message being sent") { lists.last().lastOrNull()?.delivery == ChatDelivery.SENDING }
        val sending = lists.last().last()
        assertEquals("Thank you.", sending.body)
        assertNull(sending.uid)
        assertNull(sending.sequenceNumber)

        val accepted = sent.await()
        waitFor("the accepted message") { lists.last().last().delivery == ChatDelivery.SENT && lists.last().size == 3 }
        job.cancel()
        assertEquals(accepted, lists.last().last())
        assertEquals(3L, accepted.sequenceNumber)
        assertEquals(sending.clientMessageUuid, accepted.clientMessageUuid)
    }

    @Test
    fun aFailedSendStaysInTheListAsFailedUntilRetrySendsIt() = runBlocking {
        val client = server.client()
        val lists = CopyOnWriteArrayList<List<ChatMessage>>()
        val job = launch { client.messages(CONVERSATION).collect { lists += it } }
        waitFor("the window") { lists.isNotEmpty() }
        server.answer(SEND_ROUTE, """{"error":"Feature not available in your plan","feature":"chat"}""", status = 403)

        try {
            client.send(CONVERSATION, "Thank you.")
            fail("the send should fail")
        }
        catch (_: RxError.FeatureUnavailable) {
        }
        waitFor("the failed message") { lists.last().lastOrNull()?.delivery == ChatDelivery.FAILED }
        val failed = lists.last().last()
        delay(300)
        assertEquals("the SDK does not send it again by itself", 1, server.count(SEND_ROUTE))

        server.accepts(3)
        val accepted = client.retry(CONVERSATION, failed)
        assertEquals(failed.clientMessageUuid, accepted.clientMessageUuid)
        waitFor("the accepted message") { lists.last().last().delivery == ChatDelivery.SENT }
        job.cancel()
        assertEquals(listOf(1L, 2L, 3L), lists.last().map { it.sequenceNumber })
        val bodies = server.requests.filter { it.route == SEND_ROUTE }.map { it.body }
        assertEquals("the retry sends the same message", bodies[0], bodies[1])
    }

    @Test
    fun onlyAFailedMessageCanBeSentAgain() = runBlocking {
        val client = server.client()
        server.accepts(3)
        val accepted = client.send(CONVERSATION, "Thank you.")
        try {
            client.retry(CONVERSATION, accepted)
            fail("an accepted message cannot be retried")
        }
        catch (_: IllegalArgumentException) {
        }
        assertEquals(1, server.count(SEND_ROUTE))
    }

    @Test
    fun aReadThatBroughtTheSentMessageFirstLeavesItOnce() = runBlocking {
        val client = server.client()
        val lists = CopyOnWriteArrayList<List<ChatMessage>>()
        val job = launch { client.messages(CONVERSATION).collect { lists += it } }
        waitFor("the window") { lists.isNotEmpty() }
        // The API took the message, a read brings it, and only then the send's answer arrives.
        server.accepts(3, delayMillis = 600)
        server.answer(MESSAGES_ROUTE) { request ->
            val after = request.url.queryParameter("after_sequence")
            val body = if (after == "2") listOf(message(3, ChatSender.PATIENT, body = "Thank you.")) else emptyList()
            MockResponse.Builder().code(200).setHeader("Content-Type", "application/json")
                .body(body.joinToString(",", "[", "]") { it.toServerJson() }).build()
        }
        val accepted = client.send(CONVERSATION, "Thank you.")
        waitFor("the accepted message") { lists.last().none { it.delivery != ChatDelivery.SENT } }
        job.cancel()
        assertEquals(listOf(1L, 2L, 3L), lists.last().map { it.sequenceNumber })
        assertEquals("the device's id stays on its message", accepted.clientMessageUuid, lists.last().last().clientMessageUuid)
    }

    @Test
    fun aSentMessageKeepsItsIdWhenTheNextReadBringsItAgain() = runBlocking {
        val client = server.client()
        val lists = CopyOnWriteArrayList<List<ChatMessage>>()
        val job = launch { client.messages(CONVERSATION).collect { lists += it } }
        waitFor("the window") { lists.isNotEmpty() }
        // The send's answer comes first; the next read brings the message again, without the device's id.
        val accepted = AtomicBoolean(false)
        server.answer(MESSAGES_ROUTE) { request ->
            val after = request.url.queryParameter("after_sequence")
            val body = if (accepted.get() && after == "2") listOf(message(3, ChatSender.PATIENT, body = "Thank you.")) else emptyList()
            MockResponse.Builder().code(200).setHeader("Content-Type", "application/json")
                .body(body.joinToString(",", "[", "]") { it.toServerJson() }).build()
        }
        server.accepts(3)
        val sent = client.send(CONVERSATION, "Thank you.")
        accepted.set(true)
        waitFor("the read after the one that brought it again") { server.count(MESSAGES_ROUTE) { it == "after_sequence=3&limit=100" } >= 1 }
        job.cancel()
        assertEquals(listOf(1L, 2L, 3L), lists.last().map { it.sequenceNumber })
        assertEquals("the device's id stays on its message", sent.clientMessageUuid, lists.last().last().clientMessageUuid)
    }

    @Test
    fun aSendThatIsCancelledEndsAsFailedAndCanBeSentAgain() = runBlocking {
        val client = server.client()
        server.accepts(3, delayMillis = 2_000)
        val sending = launch(Dispatchers.Default) { client.send(CONVERSATION, "Thank you.") }
        waitFor("the send under way") { server.count(SEND_ROUTE) == 1 }
        sending.cancelAndJoin()
        val failed = client.pendingMessages(CONVERSATION).single()
        assertEquals("never left as sending", ChatDelivery.FAILED, failed.delivery)
        server.accepts(3)
        assertEquals(ChatDelivery.SENT, client.retry(CONVERSATION, failed).delivery)
        assertEquals(emptyList<ChatMessage>(), client.pendingMessages(CONVERSATION))
    }

    @Test
    fun aCollectorThatComesAfterAFailureStartsOverWhileAnotherStillWatchesTheFailure() = runBlocking {
        val client = server.client()
        server.answer(MESSAGES_ROUTE, """{"error":"Feature not available in your plan","feature":"chat"}""", status = 403)
        val snapshots = CopyOnWriteArrayList<ChatSnapshot>()
        val screen = launch { client.snapshots(CONVERSATION).collect { snapshots += it } }
        waitFor("the failure") { snapshots.lastOrNull()?.failure != null }
        server.messages(message(1))
        assertEquals(listOf(message(1)), client.messages(CONVERSATION).first())
        screen.cancel()
    }

    @Test
    fun aTimeTheDeviceCannotHoldInAReadIsAnAnswerItCannotRead() = runBlocking {
        val logged = CopyOnWriteArrayList<RxLogEvent>()
        val client = server.client(logger = { logged += it })
        // Far beyond the year 1 000 000 000, the end of java.time.
        server.answer(MESSAGES_ROUTE, "[" + message(1).toServerJson().replace("\"created_at\":1800000060", "\"created_at\":99999999999999999") + "]")
        val error = try {
            withTimeout(5.seconds) { client.messages(CONVERSATION).first() }
            null
        }
        catch (error: RxError) {
            error
        }
        assertEquals(200, (error as RxError.Server).status)
        assertEquals("an answer it cannot read, not a failure it did not expect", emptyList<String>(), logged.map { it.name }.filter { it == "chat_sync_failed" })
    }

    @Test
    fun aTimeTheDeviceCannotHoldInASendsAnswerIsAFailedSend() = runBlocking {
        val client = server.client()
        server.answer(SEND_ROUTE) { request ->
            val uuid = Regex("\"client_message_uuid\":\"([^\"]+)\"").find(request.body?.utf8().orEmpty())!!.groupValues[1]
            MockResponse.Builder().code(201).setHeader("Content-Type", "application/json")
                .body("""{"uid":"message-0003","sequence_number":3,"client_message_uuid":"$uuid","created_at":99999999999999999}""").build()
        }
        val error = try {
            client.send(CONVERSATION, "Thank you.")
            null
        }
        catch (error: RxError) {
            error
        }
        assertEquals(201, (error as RxError.Server).status)
        assertEquals(ChatDelivery.FAILED, client.pendingMessages(CONVERSATION).single().delivery)
    }

    @Test
    fun aFailureTheReadsDoNotExpectEndsThemAsAnAnswerTheSdkCannotUseAndIsLoggedByName() = runBlocking {
        val logged = CopyOnWriteArrayList<RxLogEvent>()
        val broken = object : TimeSource {
            override fun markNow(): TimeSource.Monotonic.ValueTimeMark = throw IllegalStateException("Good morning.")
        }
        val client = server.client(timeSource = broken, logger = { logged += it })
        val error = try {
            withTimeout(5.seconds) { client.messages(CONVERSATION).first() }
            null
        }
        catch (error: RxError) {
            error
        }
        assertEquals(200, (error as RxError.Server).status)
        val event = logged.single { it.name == "chat_sync_failed" }
        assertEquals(RxLogLevel.ERROR, event.level)
        assertEquals(mapOf("error" to "IllegalStateException"), event.attributes)
    }

    @Test
    fun aResyncTurnsADeletedMessageIntoItsPlaceholder() = runBlocking {
        val client = server.client(timings = FAST.copy(resync = 300.milliseconds))
        val lists = CopyOnWriteArrayList<List<ChatMessage>>()
        val job = launch { client.messages(CONVERSATION).collect { lists += it } }
        waitFor("the window") { lists.isNotEmpty() }
        server.messages(message(1, deleted = true), message(2, ChatSender.PATIENT))
        waitFor("the placeholder") { lists.last().first().isDeleted }
        job.cancel()
        assertEquals("", lists.last().first().body)
        assertEquals("message-0001", lists.last().first().uid)
    }

    @Test
    fun aFailureEndsTheFlowAndTheNextCollectorStartsOver() = runBlocking {
        val client = server.client()
        server.answer(MESSAGES_ROUTE, """{"error":"Feature not available in your plan","feature":"chat"}""", status = 403)
        try {
            client.messages(CONVERSATION).first()
            fail("the flow should end with the error")
        }
        catch (error: RxError.FeatureUnavailable) {
            assertEquals("chat", error.feature)
        }
        server.messages(message(1))
        assertEquals(listOf(message(1)), client.messages(CONVERSATION).first())
    }

    @Test
    fun nothingIsReadInTheBackground() = runBlocking {
        val foreground = MutableStateFlow(false)
        val client = server.client(foreground = foreground)
        val job = launch { client.messages(CONVERSATION).collect {} }
        val typing = launch { client.typingStatus(CONVERSATION).collect {} }
        delay(500)
        assertEquals("nothing in the background", emptyList<String>(), server.routes())
        foreground.value = true
        waitFor("a read in the foreground") { windowReads() == 1 }
        foreground.value = false
        delay(200)
        val count = server.requests.size
        delay(500)
        assertEquals("nothing once back in the background", count, server.requests.size)
        job.cancel()
        typing.cancel()
    }

    @Test
    fun callsAtTheSameTimeShareOneInvite() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val client = server.client(provider = {
            calls.incrementAndGet()
            gate.await()
            "invite-0001"
        })
        val opens = List(3) { async { client.open(CONVERSATION) } }
        delay(200)
        gate.complete(Unit)
        val sessions = opens.awaitAll()
        assertEquals(1, calls.get())
        assertEquals(1, server.count(REDEEM_ROUTE))
        assertTrue(sessions.all { it == sessions.first() })
    }

    @Test
    fun withoutAChatTokenProviderEveryCallThrowsBeforeARequest() = runBlocking {
        val client = server.client(provider = null)
        val calls: List<suspend () -> Unit> = listOf(
            { client.open(CONVERSATION) },
            { client.messages(CONVERSATION).first() },
            { client.send(CONVERSATION, "Thank you.") },
            { client.markRead(CONVERSATION, 4) },
            { client.typing(CONVERSATION) },
            { client.typingStatus(CONVERSATION).first() },
        )
        for (call in calls) {
            try {
                call()
                fail("the call should throw")
            }
            catch (_: IllegalStateException) {
            }
        }
        assertEquals(emptyList<String>(), server.routes())
    }

    @Test
    fun theTextIsCountedInCharactersAfterTrimming() = runBlocking {
        val client = server.client()
        server.accepts(3)
        val refused = RxError.Validation(mapOf("body" to listOf("Length must be between 1 and 8192.")), emptyList())
        for (text in listOf("x".repeat(8193), "😀".repeat(8193), "")) {
            try {
                client.send(CONVERSATION, text)
                fail("${text.length} UTF-16 units should be refused")
            }
            catch (error: RxError.Validation) {
                assertEquals(refused.fields, error.fields)
                assertEquals(refused.messages, error.messages)
            }
        }
        assertEquals("nothing refused is sent", 0, server.count(SEND_ROUTE))
        assertEquals("nothing refused waits to be sent", emptyList<ChatMessage>(), client.pendingMessages(CONVERSATION))

        // 8192 characters are 16384 UTF-16 units for emoji: the API counts characters.
        for (text in listOf("x".repeat(8192), "😀".repeat(8192), " \n" + "x".repeat(8192) + "\t ")) {
            client.send(CONVERSATION, text)
        }
        assertEquals(3, server.count(SEND_ROUTE))
    }

    @Test
    fun aMessagesTextStaysOutOfItsText() {
        val written = message(3, ChatSender.PATIENT, body = "My private words")
        assertEquals(false, "My private words" in written.toString())
        assertTrue("<redacted>" in written.toString())
        assertTrue("body=\"\"" in message(4, deleted = true).toString())
    }
}
