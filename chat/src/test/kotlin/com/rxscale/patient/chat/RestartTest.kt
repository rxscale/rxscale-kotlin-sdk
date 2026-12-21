package com.rxscale.patient.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** When a chat that could not be loaded starts over by itself, on the test's virtual clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class RestartTest {
    private val foreground = MutableStateFlow(true)

    private fun TestScope.advance(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    @Test
    fun inTheForegroundItWaits4SecondsThenTwiceAsLongAfterEachFurtherFailureAtMostAMinute() = runTest {
        val waits = (1..7).map { failures ->
            val start = testScheduler.currentTime
            var returned: Long? = null
            var back: Boolean? = null
            val job = backgroundScope.launch {
                back = awaitRestart(foreground, ChatTimings(), failures)
                returned = testScheduler.currentTime
            }
            advance(120_000)
            job.cancel()
            assertEquals("in the foreground all along", false, back)
            returned!! - start
        }
        assertEquals(listOf(4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L, 60_000L), waits)
    }

    @Test
    fun backInTheForegroundItStartsOverAtOnce() = runTest {
        var returned: Long? = null
        var back: Boolean? = null
        backgroundScope.launch {
            back = awaitRestart(foreground, ChatTimings(), failures = 5)
            returned = testScheduler.currentTime
        }
        advance(10_000)
        foreground.value = false
        advance(120_000)
        assertEquals("nothing in the background", null, returned)
        foreground.value = true
        runCurrent()
        assertEquals(130_000L, returned)
        assertEquals(true, back)
    }

    @Test
    fun inTheBackgroundItWaitsForTheForeground() = runTest {
        foreground.value = false
        var returned: Long? = null
        backgroundScope.launch {
            awaitRestart(foreground, ChatTimings(), failures = 1)
            returned = testScheduler.currentTime
        }
        advance(30_000)
        assertEquals(null, returned)
        foreground.value = true
        runCurrent()
        assertEquals(30_000L, returned)
    }
}
