package com.rxscale.patient.chat

import com.rxscale.patient.core.RxError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant

internal fun message(sequence: Long, sender: ChatSender = ChatSender.DOCTOR, body: String = "Message $sequence", deleted: Boolean = false): ChatMessage =
    ChatMessage(
        uid = "message-%04d".format(sequence),
        sequenceNumber = sequence,
        sender = sender,
        body = if (deleted) "" else body,
        isDeleted = deleted,
        createdAt = Instant.ofEpochSecond(1_800_000_000 + 60 * sequence),
        clientMessageUuid = null,
        delivery = ChatDelivery.SENT,
    )

internal fun messages(range: LongRange): List<ChatMessage> = range.map { message(it) }

/**
 * The message sync behind [ChatClient.messages], on the test's virtual clock: the latest window at
 * once and every 15 s, the messages after the newest every 4 s in between, nothing in the background.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncTest {
    /** Collects [sync] in the background and records the virtual time and kind of every read. */
    private class Sync(
        scope: TestScope,
        val foreground: MutableStateFlow<Boolean> = MutableStateFlow(true),
        val wakes: MutableSharedFlow<Unit> = MutableSharedFlow(extraBufferCapacity = 1),
        var window: () -> List<ChatMessage> = { messages(1L..3L) },
        var after: (Long) -> List<ChatMessage> = { emptyList() },
    ) {
        val reads = mutableListOf<String>()
        val events = mutableListOf<SyncEvent>()
        var failure: Throwable? = null
        var newest: Long? = null
        val job = scope.backgroundScope.launch {
            try {
                sync(
                    foreground,
                    wakes,
                    scope.testScheduler.timeSource,
                    ChatTimings(),
                    newest = { newest },
                    readWindow = {
                        reads += "${scope.testScheduler.currentTime} window"
                        window()
                    },
                    readAfter = {
                        reads += "${scope.testScheduler.currentTime} after $it"
                        after(it)
                    },
                ).collect { event ->
                    events += event
                    val read = when (event) {
                        is SyncEvent.Window -> event.messages
                        is SyncEvent.After -> event.messages
                        else -> null
                    }
                    if (read != null) {
                        newest = maxOf(newest ?: 0, read.maxOfOrNull { it.sequenceNumber!! } ?: 0)
                    }
                }
            }
            catch (error: RxError) {
                failure = error
            }
        }
    }

    private fun TestScope.advance(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    @Test
    fun readsTheWindowAtOnceThenWhatCameAfterEvery4SecondsAndTheWindowAgainEvery15() = runTest {
        val sync = Sync(this)
        runCurrent()
        assertEquals(listOf("0 window"), sync.reads)

        advance(3_999)
        assertEquals("not before 4 s", listOf("0 window"), sync.reads)

        advance(1)
        advance(26_000)
        assertEquals(
            listOf(
                "0 window",
                "4000 after 3",
                "8000 after 3",
                "12000 after 3",
                "15000 window",
                "19000 after 3",
                "23000 after 3",
                "27000 after 3",
                "30000 window",
            ),
            sync.reads,
        )
        assertEquals(SyncEvent.Foreground(true), sync.events.first())
        assertEquals(SyncEvent.Window(messages(1L..3L)), sync.events[1])
    }

    @Test
    fun theReadsAfterGoOnFromTheNewestMessage() = runTest {
        var next = 4L
        val sync = Sync(this, after = { listOf(message(next++)) })
        advance(8_000)
        assertEquals(listOf("0 window", "4000 after 3", "8000 after 4"), sync.reads)
    }

    @Test
    fun nothingIsReadInTheBackgroundAndBackInTheForegroundItReadsAtOnce() = runTest {
        val sync = Sync(this)
        advance(5_000)
        assertEquals(listOf("0 window", "4000 after 3"), sync.reads)

        sync.foreground.value = false
        advance(2_000)
        sync.foreground.value = true
        runCurrent()
        assertEquals("back within 15 s: what came after, at once", listOf("0 window", "4000 after 3", "7000 after 3"), sync.reads)

        sync.foreground.value = false
        advance(60_000)
        assertEquals("nothing in the background", 3, sync.reads.size)
        sync.foreground.value = true
        runCurrent()
        assertEquals("back after 15 s: the window, at once", "67000 window", sync.reads.last())

        advance(4_000)
        assertEquals("71000 after 3", sync.reads.last())
        assertEquals(
            listOf(SyncEvent.Foreground(true), SyncEvent.Foreground(false), SyncEvent.Foreground(true), SyncEvent.Foreground(false), SyncEvent.Foreground(true)),
            sync.events.filterIsInstance<SyncEvent.Foreground>(),
        )
    }

    @Test
    fun startingInTheBackgroundWaitsForTheForeground() = runTest {
        val sync = Sync(this, foreground = MutableStateFlow(false))
        advance(30_000)
        assertEquals(emptyList<String>(), sync.reads)
        sync.foreground.value = true
        runCurrent()
        assertEquals(listOf("30000 window"), sync.reads)
    }

    @Test
    fun aWakeReadsAtOnce() = runTest {
        val sync = Sync(this)
        advance(1_000)
        sync.wakes.tryEmit(Unit)
        runCurrent()
        assertEquals(listOf("0 window", "1000 after 3"), sync.reads)
        advance(4_000)
        assertEquals("the next read 4 s after the woken one", "5000 after 3", sync.reads.last())
    }

    @Test
    fun aFailureThatCanPassIsReportedAndTheNextReadFollows4SecondsLater() = runTest {
        var fail = true
        val sync = Sync(this, window = { if (fail) throw RxError.Network(IOException("offline")) else messages(1L..3L) })
        runCurrent()
        assertTrue(sync.events.last() is SyncEvent.Failed)

        fail = false
        advance(3_999)
        assertEquals(listOf("0 window"), sync.reads)
        advance(1)
        assertEquals("no window yet: the window again", listOf("0 window", "4000 window"), sync.reads)
        assertEquals(SyncEvent.Window(messages(1L..3L)), sync.events.last())
        assertEquals(null, sync.failure)
    }

    @Test
    fun aFailedWindowIsReadAgainAtTheNextRead() = runTest {
        var failWindow = false
        val sync = Sync(this, window = { if (failWindow) throw RxError.Server(503) else messages(1L..3L) })
        failWindow = false
        advance(14_000)
        failWindow = true
        advance(1_000)
        failWindow = false
        advance(4_000)
        assertEquals(listOf("0 window", "4000 after 3", "8000 after 3", "12000 after 3", "15000 window", "19000 window"), sync.reads)
    }

    @Test
    fun repeatedFailuresWaitTwiceAsLongEachTimeUpToAMinuteAndAReadThatWorksGoesBackTo4Seconds() = runTest {
        var fail = true
        val sync = Sync(this, window = { if (fail) throw RxError.Server(503) else messages(1L..3L) })
        advance(179_999)
        assertEquals(
            listOf("0 window", "4000 window", "12000 window", "28000 window", "60000 window", "120000 window"),
            sync.reads,
        )
        fail = false
        advance(1)
        advance(8_000)
        assertEquals(listOf("180000 window", "184000 after 3", "188000 after 3"), sync.reads.takeLast(3))
        assertEquals(null, sync.failure)
    }

    @Test
    fun backInTheForegroundOrWokenItReadsAtOnceAndWaits4SecondsAgain() = runTest {
        val sync = Sync(this, window = { throw RxError.Network(IOException("offline")) })
        advance(13_000)
        assertEquals(listOf("0 window", "4000 window", "12000 window"), sync.reads)
        sync.foreground.value = false
        advance(1_000)
        sync.foreground.value = true
        advance(4_000)
        assertEquals(listOf("14000 window", "18000 window"), sync.reads.takeLast(2))
        advance(9_000)
        assertEquals("then 8 s", "26000 window", sync.reads.last())
        advance(1_000)
        sync.wakes.tryEmit(Unit)
        advance(4_000)
        assertEquals(listOf("28000 window", "32000 window"), sync.reads.takeLast(2))
    }

    @Test
    fun everyFailureThatCanPassIsSkipped() = runTest {
        val passing = listOf(
            RxError.Network(IOException("offline")),
            RxError.Timeout(),
            RxError.RateLimited(null),
            RxError.Server(502),
            RxError.Server(500),
            // The API's fixed 400 "Bad request" for some failures of its own; a read's inputs cannot be wrong.
            RxError.Validation(emptyMap(), listOf("Bad request")),
        )
        for (error in passing) {
            val sync = Sync(this, window = { throw error })
            advance(12_000)
            assertEquals("${error.javaClass.simpleName} is skipped", 3, sync.reads.size)
            assertEquals(null, sync.failure)
            sync.job.cancel()
        }
    }

    @Test
    fun anyOtherFailureEndsTheSync() = runTest {
        val ending = listOf(
            RxError.FeatureUnavailable("chat"),
            RxError.Unauthorized("invalid_token"),
            RxError.NotFound(),
            // Only the API's fixed 400 body passes: a refused query, or another 4xx, does not.
            RxError.Validation(mapOf("limit" to listOf("Not a valid integer.")), emptyList()),
            RxError.Validation(emptyMap(), listOf("Method not allowed")),
            RxError.TokenProvider(IOException("backend")),
            // An answer the SDK cannot read reads the same 4 s later.
            RxError.Server(200),
        )
        for (error in ending) {
            val sync = Sync(this, window = { throw error })
            advance(8_000)
            assertEquals("${error.javaClass.simpleName} ends it after one read", 1, sync.reads.size)
            assertEquals(error, sync.failure)
        }
    }

    @Test
    fun aFullPageIsFollowedByTheNextAtOnce() = runTest {
        val sync = Sync(this, after = { from -> if (from < 203) messages(from + 1..minOf(from + PAGE_SIZE, 203)) else emptyList() })
        advance(4_000)
        assertEquals(listOf("0 window", "4000 after 3", "4000 after 103", "4000 after 203"), sync.reads)
        advance(4_000)
        assertEquals("8000 after 203", sync.reads.last())
    }

    @Test
    fun aWindowThatStartsAfterTheNewestMessageReadsThePagesInBetween() = runTest {
        val sync = Sync(this)
        advance(14_000)
        sync.reads.clear()
        // More messages came in than one window holds.
        sync.window = { messages(250L..349L) }
        sync.after = { from -> messages(from + 1..minOf(from + PAGE_SIZE, 349)) }
        advance(1_000)
        assertEquals(listOf("15000 window", "15000 after 3", "15000 after 103", "15000 after 203"), sync.reads)
    }

    @Test
    fun catchingUpStopsAfterTenPages() = runTest {
        val sync = Sync(this, after = { from -> messages(from + 1..from + PAGE_SIZE) })
        advance(4_000)
        assertEquals(1 + MAX_CATCH_UP_READS, sync.reads.size)
    }

    @Test
    fun aForegroundFlowThatEndsKeepsTheLastStateItSaid() = runTest {
        val reads = mutableListOf<Long>()
        val job = backgroundScope.launch {
            sync(flowOf(true), MutableSharedFlow(), testScheduler.timeSource, ChatTimings(), { null }, { reads += testScheduler.currentTime; emptyList() }, { emptyList() }).collect {}
        }
        advance(8_000)
        assertEquals(listOf(0L, 4_000L, 8_000L), reads)
        job.cancel()
    }

    @Test
    fun aCancelledSyncReadsNothingMore() = runTest {
        val sync = Sync(this)
        advance(4_000)
        sync.job.cancel()
        advance(60_000)
        assertEquals(listOf("0 window", "4000 after 3"), sync.reads)
    }
}
