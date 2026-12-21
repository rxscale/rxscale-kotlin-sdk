package com.rxscale.patient.video.waitingroom

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver

/**
 * After this long in the background the waiting room has stopped offering the entry to doctors, and
 * the position the screen showed is no longer the patient's: the screen checks again before it
 * shows one. The status reads keep the entry offered; this long without one, it is not.
 */
internal const val BACKGROUND_GRACE_MILLIS: Long = 120_000

/** What the waiting-room screen shows. */
internal enum class WaitingPhase(val tag: String) {
    /** No status yet, or the last one is too old to show. */
    CHECKING("checking"),
    WAITING("waiting"),

    /** A doctor took the patient; the video call is being loaded. */
    CONNECTING("connecting"),
    CONNECT_FAILED("connect_failed"),

    /** The video call's own screen. */
    CALL("call"),
    TIMED_OUT("timed_out"),
    CANCELLED("cancelled"),
    LEFT("left"),

    /** The entry cannot be read: unknown, or its queue uid is wrong. */
    UNAVAILABLE("unavailable"),
    ;

    /** Whether the screen reads the status in this phase. */
    val polls: Boolean
        get() = this == CHECKING || this == WAITING

    /** Whether the entry has left the queue; the screen offers to join it again. */
    val ended: Boolean
        get() = this == TIMED_OUT || this == CANCELLED || this == LEFT || this == UNAVAILABLE
}

/** Why the video call could not be loaded; each has its own words on the screen. */
internal enum class ConnectFailure {
    /** The network failed or the server did not answer in time. */
    NETWORK,

    /** The video link had already expired when it arrived (the device's clock is off). */
    EXPIRED,

    /** Any other answer the call cannot be loaded from. */
    OTHER,
}

/**
 * The waiting-room screen's state. [elapsed] times are the device's elapsed real time in
 * milliseconds, which goes on while the device sleeps.
 *
 * @property waiting the last status while [phase] is [WaitingPhase.WAITING].
 * @property leftApp the app went to the background while the patient waited: the screen warns.
 * @property awaySince when the app went to the background; `null` while it is in the foreground.
 * @property reconnecting the last status read failed; the next one follows.
 * @property leaving the patient tapped "Leave the queue" and the request is under way.
 * @property leaveFailed the last attempt to leave failed.
 * @property connectFailure why the call could not be loaded, in [WaitingPhase.CONNECT_FAILED].
 * @property allocationReported [RxWaitingRoomEvent.Allocated] was reported for this entry.
 * @property readLater the next status read waits for the polling interval: the screen came back to
 *   checking from a call that could not be loaded, and an immediate read could loop.
 */
internal data class WaitingRoomState(
    val phase: WaitingPhase = WaitingPhase.CHECKING,
    val waiting: WaitingRoomStatus.Waiting? = null,
    val leftApp: Boolean = false,
    val awaySince: Long? = null,
    val reconnecting: Boolean = false,
    val leaving: Boolean = false,
    val leaveFailed: Boolean = false,
    val connectFailure: ConnectFailure? = null,
    val allocationReported: Boolean = false,
    val readLater: Boolean = false,
) {
    /** The app went to the background at [elapsed]. */
    fun backgrounded(elapsed: Long): WaitingRoomState =
        copy(awaySince = elapsed, leftApp = leftApp || phase.polls)

    /**
     * The app came back at [elapsed]. After more than [BACKGROUND_GRACE_MILLIS] away the position
     * is stale: the screen checks before it shows one again, and never shows the old one.
     */
    fun foregrounded(elapsed: Long): WaitingRoomState {
        val since = awaySince ?: return this
        val back = copy(awaySince = null)
        if (phase == WaitingPhase.WAITING && elapsed - since > BACKGROUND_GRACE_MILLIS) {
            return back.copy(phase = WaitingPhase.CHECKING, waiting = null, reconnecting = false)
        }
        return back
    }

    /**
     * A status arrived. While the patient's own leave is under way only a position counts: the
     * leave decides what follows (its success ends the entry, whatever the server said meanwhile;
     * after its failure the next status does).
     */
    fun received(status: WaitingRoomStatus): WaitingRoomState {
        if (!phase.polls || leaving && status !is WaitingRoomStatus.Waiting) {
            return this
        }
        return when (status) {
            is WaitingRoomStatus.Waiting -> copy(phase = WaitingPhase.WAITING, waiting = status, reconnecting = false, readLater = false)
            WaitingRoomStatus.Allocated ->
                copy(phase = WaitingPhase.CONNECTING, waiting = null, reconnecting = false, readLater = false, allocationReported = true)
            WaitingRoomStatus.TimedOut -> ended(WaitingPhase.TIMED_OUT)
            WaitingRoomStatus.Cancelled -> ended(WaitingPhase.CANCELLED)
        }
    }

    /** A status read failed and the next one follows. */
    fun readFailed(): WaitingRoomState = if (phase.polls) copy(reconnecting = true, readLater = false) else this

    /** The entry cannot be read any more: while it is polled, or while its call is loaded. */
    fun unavailable(): WaitingRoomState =
        if (phase.polls || phase == WaitingPhase.CONNECTING) ended(WaitingPhase.UNAVAILABLE) else this

    fun leaveStarted(): WaitingRoomState = copy(leaving = true, leaveFailed = false)

    fun leaveSucceeded(): WaitingRoomState = if (phase.polls) ended(WaitingPhase.LEFT) else copy(leaving = false)

    fun leaveFailedNow(): WaitingRoomState = copy(leaving = false, leaveFailed = true)

    fun connected(): WaitingRoomState = copy(phase = WaitingPhase.CALL)

    fun connectFailed(reason: ConnectFailure): WaitingRoomState = copy(phase = WaitingPhase.CONNECT_FAILED, connectFailure = reason)

    /**
     * The call's link was refused because the entry is not allocated (any more): back to checking,
     * where the next status read, after the polling interval, decides what follows.
     */
    fun recheck(): WaitingRoomState =
        copy(phase = WaitingPhase.CHECKING, waiting = null, connectFailure = null, reconnecting = false, readLater = true)

    /** Loads the call (again): after a failure, or when its link expired on the pre-join screen. */
    fun retryConnect(): WaitingRoomState = copy(phase = WaitingPhase.CONNECTING, connectFailure = null)

    private fun ended(phase: WaitingPhase): WaitingRoomState =
        WaitingRoomState(phase = phase, leftApp = leftApp, awaySince = awaySince, allocationReported = allocationReported)

    companion object {
        /**
         * Keeps the phase, the warning, the time the app went away and whether Allocated was
         * reported across a recreated activity.
         * The position is not kept: a restored waiting screen checks again. Neither is anything
         * the patient typed or the server sent about them.
         */
        val Saver: Saver<WaitingRoomState, Any> = listSaver(
            save = { listOf(it.phase.name, it.leftApp, it.awaySince ?: -1L, it.allocationReported) },
            restore = { saved ->
                val phase = WaitingPhase.valueOf(saved[0] as String)
                WaitingRoomState(
                    phase = when (phase) {
                        WaitingPhase.WAITING -> WaitingPhase.CHECKING
                        // Why the load failed is not kept: a restored screen loads the call again.
                        WaitingPhase.CONNECT_FAILED -> WaitingPhase.CONNECTING
                        else -> phase
                    },
                    leftApp = saved[1] as Boolean,
                    awaySince = (saved[2] as Long).takeIf { it >= 0 },
                    allocationReported = saved[3] as Boolean,
                )
            },
        )
    }
}
