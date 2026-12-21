package com.rxscale.patient.video

/** What [RxVideoCallView] tells the app about the call. */
public sealed class RxVideoEvent {
    /** The patient is in the call. */
    public data object Joined : RxVideoEvent()

    /** The call ended without an error: the patient hung up, or the call was ended for them. */
    public data object Left : RxVideoEvent()

    /** The call could not start, or it ended because of [failure]. */
    public data class Failed(public val failure: RxVideoFailure) : RxVideoEvent()
}

/** Why a call could not start or ended early. */
public sealed class RxVideoFailure {
    /** The patient did not allow the camera. The screen links to the app's settings. */
    public data object CameraDenied : RxVideoFailure()

    /** The patient did not allow the microphone. The screen links to the app's settings. */
    public data object MicrophoneDenied : RxVideoFailure()

    /** The device has no internet connection, or the connection to the video server broke. */
    public data object Offline : RxVideoFailure()

    /** The join token has expired or the video server refused it. Get a new `JoinPayload`. */
    public data object TokenExpired : RxVideoFailure()

    /** The video SDK reported another error; [message] is its error name. */
    public data class Sdk(public val message: String) : RxVideoFailure()
}
