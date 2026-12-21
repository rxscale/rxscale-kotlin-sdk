package com.rxscale.patient.chat

import com.rxscale.patient.core.ElapsedRealtime
import com.rxscale.patient.core.RxHttpClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A phone that was locked: deep sleep stops the uptime clock (`System.nanoTime`) but not the
 * elapsed real time (`SystemClock.elapsedRealtime`). The test moves the device's elapsed real time
 * on while the JVM's uptime clock keeps its real pace, which leaves the two clocks as far apart as a
 * long sleep does.
 */
@RunWith(RobolectricTestRunner::class)
class DeepSleepTest {
    private val server = ChatServer()

    @Before
    fun startServer() {
        server.start()
        server.messages(message(1), message(2))
        server.answer(TYPING_ROUTE, """{"ok":true}""")
    }

    @After
    fun stopServer() {
        server.close()
    }

    @Test
    fun afterADeepSleepTheFirstReadOnReturnIsTheLatestWindow() = runBlocking {
        val foreground = MutableStateFlow(true)
        // The clock and the intervals the client gets by default, as `rxScale.chat` builds it.
        val client = defaultClient(foreground)
        val job = launch { client.messages(CONVERSATION).collect {} }
        withTimeout(5.seconds) { while (server.requests.none { it.route == MESSAGES_ROUTE }) delay(10) }

        foreground.value = false
        delay(100)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        foreground.value = true

        // On the uptime clock only a fraction of a second passed; the window is due all the same.
        withTimeout(3.seconds) { while (server.requests.count { it.route == MESSAGES_ROUTE } < 2) delay(10) }
        job.cancel()
        assertEquals(listOf("limit=100", "limit=100"), server.requests.filter { it.route == MESSAGES_ROUTE }.map { it.query })
    }

    @Test
    fun theTypingThrottleCountsTheElapsedRealTime() = runBlocking {
        val client = defaultClient(MutableStateFlow(true))
        client.typing(CONVERSATION)
        client.typing(CONVERSATION)
        assertEquals(1, server.count(TYPING_ROUTE))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
        client.typing(CONVERSATION)
        assertEquals(2, server.count(TYPING_ROUTE))
    }

    /** A client with the clock and the intervals `rxScale.chat` gives it: the constructor's defaults. */
    private fun defaultClient(foreground: MutableStateFlow<Boolean>): ChatClient =
        ChatClient(RxHttpClient(server.url, logger = null), server.provider, logger = null, foreground = foreground)

    @Test
    fun theDefaultClockIsTheElapsedRealTime() {
        val mark = ElapsedRealtime.markNow()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(121))

        assertEquals(121.seconds, mark.elapsedNow())
    }
}
