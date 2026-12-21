package com.rxscale.patient.video.waitingroom

import com.rxscale.patient.core.ElapsedRealtime
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxJoinPayloads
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
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

/**
 * A phone that was locked: deep sleep stops the uptime clock (`System.nanoTime`) but not the
 * elapsed real time (`SystemClock.elapsedRealtime`). Here the test moves the device's elapsed real
 * time on while the JVM's uptime clock keeps its real pace, which leaves the two clocks as far
 * apart as a long sleep does.
 */
@RunWith(RobolectricTestRunner::class)
class DeepSleepTest {
    private val server = ScriptedServer()

    @Before
    fun startServer() {
        server.start()
        server.answer(STATUS_ROUTE, statusJson("WAITING", position = 3, waitMinutes = 30, doctors = 2))
    }

    @After
    fun stopServer() {
        server.close()
    }

    @Test
    fun afterADeepSleepTheFirstReadOnReturnHappensAtOnce() = runBlocking {
        val foreground = MutableStateFlow(true)
        val http = RxHttpClient(server.url, logger = null)
        // The clock the client gets by default, as `rxScale.waitingRoom` builds it.
        val client = WaitingRoomClient(http, RxJoinPayloads(http, logger = null), foreground)
        val statuses = CopyOnWriteArrayList<WaitingRoomStatus>()
        val polling = launch { client.updates(WaitingRoomEntry(QUEUE)).collect { statuses += it } }
        withTimeout(5.seconds) { while (statuses.size < 1) delay(10) }

        foreground.value = false
        delay(100)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(121))
        foreground.value = true

        // On the uptime clock only a fraction of a second passed; read at once anyway, not 15 s later.
        withTimeout(3.seconds) { while (statuses.size < 2) delay(10) }
        polling.cancel()
        assertEquals(2, server.routes().count { it == STATUS_ROUTE })
    }

    @Test
    fun theDefaultClockIsTheElapsedRealTime() {
        val mark = ElapsedRealtime.markNow()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(121))

        assertEquals(121.seconds, mark.elapsedNow())
    }
}
