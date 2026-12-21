package com.rxscale.patient.core

import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app's foreground, as the process lifecycle reports it, and the wait for a foreground state. */
@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundTest {
    @Test
    fun startedAndResumedAreTheForegroundAndALifecycleNeverSetUpCountsAsForeground() {
        val foreground = Lifecycle.State.entries.filter(::isForeground)
        assertEquals(listOf(Lifecycle.State.INITIALIZED, Lifecycle.State.STARTED, Lifecycle.State.RESUMED), foreground)
    }

    @Test
    fun awaitingAStateReturnsWhenTheFlowSaysIt() = runTest {
        val foreground = MutableStateFlow(false)
        var returned = false
        launch {
            foreground.awaitForeground(true)
            returned = true
        }
        runCurrent()
        assertEquals(false, returned)
        foreground.value = true
        runCurrent()
        assertTrue(returned)
    }

    @Test
    fun aFlowThatEndsWithoutTheStateKeepsWaiting() = runTest {
        // A flow of a fixed state, as tests pass it: waiting for the other state never returns, and never throws.
        val result = withTimeoutOrNull(60_000) { flowOf(true).awaitForeground(false) }
        advanceTimeBy(60_001)
        assertEquals(null, result)
    }
}
