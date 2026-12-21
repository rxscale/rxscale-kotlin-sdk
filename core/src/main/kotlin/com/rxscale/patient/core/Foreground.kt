package com.rxscale.patient.core

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlin.time.AbstractLongTimeSource
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

/**
 * The device's elapsed real time, which goes on while the device sleeps. [TimeSource.Monotonic]
 * (`System.nanoTime`) stops in deep sleep: after the phone was locked it would count only the
 * seconds the device was awake. The SDK's polling counts its intervals on this clock.
 *
 * @suppress
 */
@RxScaleInternalApi
public object ElapsedRealtime : AbstractLongTimeSource(DurationUnit.NANOSECONDS) {
    override fun read(): Long = SystemClock.elapsedRealtimeNanos()
}

/**
 * Whether the app is in the foreground: at least one of its activities is started. Read from the
 * process lifecycle, which androidx.startup sets up when the app starts ([isForeground]).
 *
 * @suppress
 */
@RxScaleInternalApi
public fun appForeground(): Flow<Boolean> = flow {
    emitAll(ProcessLifecycleOwner.get().lifecycle.currentStateFlow.map(::isForeground).distinctUntilChanged())
}

/**
 * Whether the process lifecycle in [state] means the app is in the foreground. A process lifecycle
 * that was never set up stays [Lifecycle.State.INITIALIZED] (an app that removed androidx.startup's
 * provider, or a test runner that does not start it). It says nothing about the background, so the
 * app counts as in the foreground: the SDK keeps polling rather than never starting.
 *
 * @suppress
 */
@RxScaleInternalApi
public fun isForeground(state: Lifecycle.State): Boolean =
    state == Lifecycle.State.INITIALIZED || state.isAtLeast(Lifecycle.State.STARTED)

/**
 * Waits until this foreground flow says [inForeground]; for ever when the flow ends without saying
 * it, so that a flow of a fixed state (in tests) keeps that state.
 *
 * @suppress
 */
@RxScaleInternalApi
public suspend fun Flow<Boolean>.awaitForeground(inForeground: Boolean) {
    firstOrNull { it == inForeground } ?: awaitCancellation()
}
