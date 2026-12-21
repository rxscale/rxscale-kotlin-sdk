package com.rxscale.patient.video

import org.jitsi.meet.sdk.BroadcastEvent

/** The Jitsi broadcasts the app hears about. */
internal val REPORTED_JITSI_EVENTS: List<BroadcastEvent.Type> =
    listOf(BroadcastEvent.Type.CONFERENCE_JOINED, BroadcastEvent.Type.CONFERENCE_TERMINATED)

/**
 * The lib-jitsi-meet errors that mean the video server refused the token: the connection's
 * authentication failed, the room needs an authenticated participant, or joining was not allowed.
 */
private val TOKEN_ERRORS = setOf(
    "connection.passwordRequired",
    "conference.authenticationRequired",
    "conference.connectionError.notAllowed",
)

/** The lib-jitsi-meet errors of a broken connection. */
private val NETWORK_ERRORS = setOf(
    "connection.droppedError",
    "conference.connectionError",
)

/**
 * The app's event for a Jitsi broadcast; `null` for the broadcasts the app is not told about.
 *
 * `CONFERENCE_TERMINATED` carries `error` only when the conference failed. A token the server
 * refuses while connecting ends the call without `error` (Jitsi connects before the conference
 * exists), so such a call is [RxVideoEvent.Left].
 */
internal fun videoEvent(type: BroadcastEvent.Type?, data: Map<String, Any?>?): RxVideoEvent? = when (type) {
    BroadcastEvent.Type.CONFERENCE_JOINED -> RxVideoEvent.Joined
    BroadcastEvent.Type.CONFERENCE_TERMINATED -> {
        val error = data?.get("error") as? String
        if (error.isNullOrBlank()) RxVideoEvent.Left else RxVideoEvent.Failed(videoFailure(error))
    }
    else -> null
}

private fun videoFailure(error: String): RxVideoFailure = when (error) {
    in TOKEN_ERRORS -> RxVideoFailure.TokenExpired
    in NETWORK_ERRORS -> RxVideoFailure.Offline
    else -> RxVideoFailure.Sdk(error)
}
