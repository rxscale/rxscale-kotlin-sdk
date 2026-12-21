package com.rxscale.patient.chat

import com.rxscale.patient.core.RxError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The chat screen's state for each thing the client reports, without a screen. */
class ChatScreenStateTest {
    private val conversation = listOf(message(1), message(2, ChatSender.PATIENT))
    private val network = RxError.Network(IOException("offline"))

    private fun state(snapshot: ChatSnapshot?, typing: Boolean = false) = chatScreenState(snapshot, typing)

    @Test
    fun itLoadsUntilTheFirstReadArrives() {
        assertEquals(ChatPhase.LOADING, state(null).phase)
        assertEquals(ChatPhase.LOADING, state(ChatSnapshot(messages = null)).phase)
    }

    @Test
    fun aConversationIsReadyAndOneWithoutMessagesIsEmpty() {
        val ready = state(ChatSnapshot(conversation))
        assertEquals(ChatPhase.READY, ready.phase)
        assertEquals(conversation, ready.messages)
        assertFalse(ready.reconnecting)
        assertEquals(ChatPhase.EMPTY, state(ChatSnapshot(emptyList())).phase)
    }

    @Test
    fun aFailedReadWhileTheConversationShowsIsAReconnectingNotice() {
        for (error in listOf(network, RxError.Timeout(), RxError.Server(503), RxError.RateLimited(null))) {
            val reconnecting = state(ChatSnapshot(conversation, readError = error))
            assertEquals(ChatPhase.READY, reconnecting.phase)
            assertTrue(reconnecting.reconnecting)
        }
        assertTrue(state(ChatSnapshot(emptyList(), readError = network)).reconnecting)
    }

    @Test
    fun aFirstReadThatFailsIsOfflineForTheConnectionAndLoadFailedOtherwise() {
        assertEquals(ChatPhase.OFFLINE, state(ChatSnapshot(null, readError = network)).phase)
        assertEquals(ChatPhase.OFFLINE, state(ChatSnapshot(null, readError = RxError.Timeout())).phase)
        assertEquals(ChatPhase.LOAD_FAILED, state(ChatSnapshot(null, readError = RxError.Server(503))).phase)
        assertEquals(ChatPhase.LOAD_FAILED, state(ChatSnapshot(null, readError = RxError.RateLimited(null))).phase)
    }

    @Test
    fun aFailureEndsInItsState() {
        val cases = mapOf(
            RxError.Unauthorized(null) to ChatPhase.UNAUTHORIZED,
            RxError.Unauthorized("invalid_token") to ChatPhase.UNAUTHORIZED,
            RxError.FeatureUnavailable("chat") to ChatPhase.UNAVAILABLE,
            RxError.NotFound() to ChatPhase.UNAVAILABLE,
            RxError.TokenProvider(IOException("backend")) to ChatPhase.LOAD_FAILED,
            RxError.Server(200) to ChatPhase.LOAD_FAILED,
            RxError.Validation(emptyMap(), emptyList()) to ChatPhase.LOAD_FAILED,
        )
        for ((error, phase) in cases) {
            assertEquals(error.javaClass.simpleName, phase, state(ChatSnapshot(conversation, failure = error)).phase)
            assertEquals("also before the first read", phase, state(ChatSnapshot(null, failure = error)).phase)
        }
    }

    @Test
    fun onlyAConversationShowsTheTypingIndicator() {
        assertTrue(state(ChatSnapshot(conversation), typing = true).doctorTyping)
        assertTrue(state(ChatSnapshot(emptyList()), typing = true).doctorTyping)
        assertFalse(state(ChatSnapshot(null), typing = true).doctorTyping)
        assertFalse(state(ChatSnapshot(conversation, failure = RxError.NotFound()), typing = true).doctorTyping)
        assertFalse(state(ChatSnapshot(conversation), typing = false).doctorTyping)
    }

    @Test
    fun theStatesThatCanBeTriedAgain() {
        assertEquals(
            setOf(ChatPhase.OFFLINE, ChatPhase.LOAD_FAILED, ChatPhase.UNAUTHORIZED),
            ChatPhase.entries.filter { it.offersRetry }.toSet(),
        )
        assertEquals(setOf(ChatPhase.READY, ChatPhase.EMPTY), ChatPhase.entries.filter { it.showsConversation }.toSet())
    }

    @Test
    fun theStateTagsAreStable() {
        assertEquals(
            listOf("loading", "ready", "empty", "offline", "load_failed", "unavailable", "unauthorized"),
            ChatPhase.entries.map { it.tag },
        )
    }

    private fun unsent(uuid: String, at: Instant, delivery: ChatDelivery) =
        message(9, ChatSender.PATIENT).copy(uid = null, sequenceNumber = null, clientMessageUuid = uuid, delivery = delivery, createdAt = at)

    private fun day(month: Int, day: Int) = ChatRow.Day(LocalDate.of(2027, month, day))

    private fun assertEveryRowOnce(messages: List<ChatMessage>, rows: List<ChatRow>) {
        assertEquals("every key once: ${rows.map { it.key }}", rows.size, rows.map { it.key }.toSet().size)
        assertEquals("every message once", messages, rows.filterIsInstance<ChatRow.Message>().map { it.message })
    }

    @Test
    fun aDaySeparatorComesBeforeTheFirstMessageOfEachDay() {
        val zone = ZoneId.of("Europe/Berlin")
        // 21:30 and 23:30 UTC on the 14th are the 14th and the 15th in Berlin.
        val late = message(1).copy(createdAt = Instant.parse("2027-01-14T21:30:00Z"))
        val night = message(2).copy(createdAt = Instant.parse("2027-01-14T23:30:00Z"))
        val morning = message(3, ChatSender.PATIENT).copy(createdAt = Instant.parse("2027-01-15T08:00:00Z"))
        val pending = unsent("uuid-a", Instant.parse("2027-01-15T08:00:00Z"), ChatDelivery.FAILED)
        assertEquals(
            listOf(day(1, 14), ChatRow.Message(late), day(1, 15), ChatRow.Message(night), ChatRow.Message(morning), ChatRow.Message(pending)),
            chatRows(listOf(late, night, morning, pending), zone),
        )
        assertEquals(emptyList<ChatRow>(), chatRows(emptyList(), zone))
    }

    @Test
    fun aSendThatFailedTheEveningBeforeJoinsTheLastDayAndNoDayComesTwice() {
        // A doctor message on 14 January, one on 15 January, and a send that failed on the evening
        // of the 14th: the list keeps unsent messages at the end, so its date goes back.
        val first = message(1).copy(createdAt = Instant.parse("2027-01-14T10:00:00Z"))
        val second = message(2).copy(createdAt = Instant.parse("2027-01-15T08:00:00Z"))
        val failed = unsent("uuid-a", Instant.parse("2027-01-14T21:30:00Z"), ChatDelivery.FAILED)
        val messages = listOf(first, second, failed)
        val rows = chatRows(messages, BERLIN)
        assertEquals(listOf(day(1, 14), ChatRow.Message(first), day(1, 15), ChatRow.Message(second), ChatRow.Message(failed)), rows)
        assertEveryRowOnce(messages, rows)
    }

    @Test
    fun withADeviceClockADayBehindAMessageBeingSentJoinsTheLastDay() {
        val messages = listOf(message(1), message(2), unsent("uuid-a", message(2).createdAt.minus(Duration.ofDays(1)), ChatDelivery.SENDING))
        val rows = chatRows(messages, BERLIN)
        assertEquals(listOf(day(1, 15), ChatRow.Message(messages[0]), ChatRow.Message(messages[1]), ChatRow.Message(messages[2])), rows)
        assertEveryRowOnce(messages, rows)
        // Alone in the list, it starts its own day.
        assertEquals(listOf(day(1, 14), ChatRow.Message(messages[2])), chatRows(listOf(messages[2]), BERLIN))
    }

    @Test
    fun theDaysOnlyGoForwardSoEveryKeyIsUniqueWhateverOrderTheDatesComeIn() {
        val days = listOf(14L, 15L, 14L, 16L, 15L)
        val orders = days.indices.toList().permutations()
        for (order in orders) {
            val messages = order.mapIndexed { index, pick ->
                message(index + 1L).copy(createdAt = Instant.parse("2027-01-01T12:00:00Z").plus(Duration.ofDays(days[pick] - 1)))
            }
            val rows = chatRows(messages, BERLIN)
            assertEveryRowOnce(messages, rows)
            val dates = rows.filterIsInstance<ChatRow.Day>().map { it.date }
            assertEquals("the days go forward: $dates", dates.sorted().distinct(), dates)
        }
    }

    private fun List<Int>.permutations(): List<List<Int>> =
        if (size <= 1) listOf(this) else flatMap { first -> (this - first).permutations().map { listOf(first) + it } }

    @Test
    fun eachRowHasAKeyOfItsOwnThatAMessageKeepsWhenTheApiAcceptsIt() {
        val pending = message(3, ChatSender.PATIENT).copy(uid = null, sequenceNumber = null, clientMessageUuid = "uuid-a", delivery = ChatDelivery.SENDING)
        val accepted = pending.copy(uid = "message-0003", sequenceNumber = 3, delivery = ChatDelivery.SENT)
        assertEquals(ChatRow.Message(pending).key, ChatRow.Message(accepted).key)
        // A message's key and a day's key never meet, whatever the server's uids look like.
        val oddUid = message(1).copy(uid = "day 2027-01-15")
        assertFalse(ChatRow.Message(oddUid).key == ChatRow.Day(LocalDate.of(2027, 1, 15)).key)
        assertFalse(ChatRow.Message(message(1).copy(uid = "sent uuid-a")).key == ChatRow.Message(pending).key)
    }

    @Test
    fun theComposerSendsOnlyWhatTheApiAccepts() {
        assertFalse(composerState("").canSend)
        assertFalse(composerState(" \n\t").canSend)
        assertTrue(composerState(" Thank you. ").canSend)
        assertTrue(composerState("😀".repeat(8192)).canSend)
        val tooLong = composerState("x".repeat(8193))
        assertFalse(tooLong.canSend)
        assertTrue(tooLong.tooLong)
        assertFalse(composerState("x".repeat(8192)).tooLong)
    }

    @Test
    fun theWhiteSpaceAroundATextIsExactlyThe29CharactersTheSdkTrims() {
        // The same 29 on every platform of the SDK, all in the Basic Multilingual Plane.
        val expected = listOf(0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x1C, 0x1D, 0x1E, 0x1F, 0x20, 0x85, 0xA0, 0x1680) +
            (0x2000..0x200A) + listOf(0x2028, 0x2029, 0x202F, 0x205F, 0x3000)
        val blank = (0..0xFFFF).filter { it !in 0xD800..0xDFFF }.filter { !composerState(Character.toString(it)).canSend }
        assertEquals(expected.map { "U+%04X".format(it) }, blank.map { "U+%04X".format(it) })
        assertEquals(29, expected.size)
        // Around a text, and only around it.
        assertTrue(composerState("\u001C\u0085\u00A0 x \u3000\u001F").canSend)
        assertEquals("a zero-width space and a byte order mark are text", true, composerState("\u200B\uFEFF").canSend)
    }

    @Test
    fun theAnnouncementIsTheNewestMessageFromTheOtherSideThatArrivedWhileTheScreenShows() {
        val first = setOf("message-0001", "message-0002")
        assertEquals("the first ones are not announced", null, announcement(listOf(message(1), message(2)), first))
        assertEquals(message(3), announcement(listOf(message(1), message(2), message(3)), first))
        assertEquals("someone this version does not name", message(3, ChatSender.OTHER), announcement(listOf(message(1), message(3, ChatSender.OTHER)), first))
        assertEquals("the patient's own does not replace it", message(3), announcement(listOf(message(3), message(4, ChatSender.PATIENT)), first))
        assertEquals("a newer one does", message(4), announcement(listOf(message(3), message(4)), first))
        assertEquals("once deleted, nothing: the one before is not announced again", null, announcement(listOf(message(3), message(4, deleted = true)), first))
    }

    @Test
    fun theReadTargetIsTheNewestMessageOnScreen() {
        val messages = listOf(message(1), message(2, ChatSender.PATIENT), message(3))
        assertEquals(null, visibleReadTarget(emptySet(), messages, resumed = true))
        assertEquals(null, visibleReadTarget(setOf(1, 2, 3), messages, resumed = false))
        assertEquals(2L, visibleReadTarget(setOf(1, 2), messages, resumed = true))
        assertEquals(3L, visibleReadTarget(setOf(1, 2, 3), messages, resumed = true))
        assertEquals(null, visibleReadTarget(setOf(9), messages, resumed = true))
    }

    @Test
    fun visibleSequencesFollowRowKeysWhenANewMessageShiftsTheIndices() {
        val onScreen = message(2, ChatSender.PATIENT)
        val belowTheFold = message(3)
        val arrived = message(4)
        // The reversed list puts the newest message at index 0. The layout still names the rows it
        // showed before that insert: index 1 would now be the message that was below the fold.
        val rows = listOf(
            ChatRow.Message(arrived),
            ChatRow.Message(belowTheFold),
            ChatRow.Day(LocalDate.of(2027, 1, 15)),
            ChatRow.Message(onScreen),
        )
        val visible = sequencesForVisibleKeys(
            rows,
            listOf(ChatRow.Message(onScreen).key, "day 2027-01-15", "uid missing"),
        )
        assertEquals(setOf(2L), visible)
    }
}
