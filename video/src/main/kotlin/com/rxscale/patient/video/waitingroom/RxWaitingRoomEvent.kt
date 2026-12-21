package com.rxscale.patient.video.waitingroom

import com.rxscale.patient.core.RxError
import com.rxscale.patient.video.RxVideoEvent

/** What [RxWaitingRoomView] tells the app. Each event reaches the app once. */
public sealed class RxWaitingRoomEvent {
    /** A doctor took the patient. The screen loads the video call and shows its pre-join screen. */
    public data object Allocated : RxWaitingRoomEvent()

    /** An event of the video call the screen handed over to. */
    public data class Video(public val event: RxVideoEvent) : RxWaitingRoomEvent()

    /** The server reports the entry as timed out. The screen offers to join again. */
    public data object TimedOut : RxWaitingRoomEvent()

    /** The entry was cancelled, not through this screen. The screen offers to join again. */
    public data object Cancelled : RxWaitingRoomEvent()

    /** The patient left the queue with the screen's "Leave the queue". The screen offers to join again. */
    public data object Left : RxWaitingRoomEvent()

    /**
     * The entry cannot be read: [error] is why, usually [RxError.NotFound] for an unknown entry or
     * a wrong queue uid. The screen offers to join again.
     */
    public data class Failed(public val error: RxError) : RxWaitingRoomEvent()

    /**
     * The patient tapped "Join the queue again" after the entry ended. Register them again with
     * [WaitingRoomClient.register] and show the screen with the new entry.
     */
    public data object RejoinRequested : RxWaitingRoomEvent()
}
