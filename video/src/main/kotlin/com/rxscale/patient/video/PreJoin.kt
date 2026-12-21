package com.rxscale.patient.video

import com.rxscale.patient.core.jwtExpiresAt
import java.time.Duration
import java.time.Instant

/**
 * A join token with less than this left is refused before the call starts: connecting takes a
 * few seconds, and the device clock can be a little off. The same margin the SDK keeps for
 * booking tokens.
 */
internal val TOKEN_EXPIRY_MARGIN: Duration = Duration.ofSeconds(30)

/**
 * Whether the join [token] is refused at [now] because of its `exp`, read on the device (see
 * core's JWT reading). A token without a readable `exp` is left to the video server.
 */
internal fun isTokenExpired(token: String, now: Instant): Boolean {
    val expiresAt = jwtExpiresAt(token) ?: return false
    return Duration.between(now, expiresAt) < TOKEN_EXPIRY_MARGIN
}

/**
 * What the pre-join screen shows, the failure it reported to get there, and whether "Join call"
 * (or "Try again" after a denied permission) may start a call from it.
 */
internal enum class PreJoinPhase(val failure: RxVideoFailure?, val canJoin: Boolean) {
    READY(null, canJoin = true),
    IN_CALL(null, canJoin = false),
    CAMERA_DENIED(RxVideoFailure.CameraDenied, canJoin = true),
    MICROPHONE_DENIED(RxVideoFailure.MicrophoneDenied, canJoin = true),

    /** Reported as [RxVideoFailure.CameraDenied]: one failure per refused start. */
    CAMERA_AND_MICROPHONE_DENIED(RxVideoFailure.CameraDenied, canJoin = true),
    TOKEN_EXPIRED(RxVideoFailure.TokenExpired, canJoin = false),
    OFFLINE(RxVideoFailure.Offline, canJoin = false),
}

/** Why the call cannot start now, checked before asking for permissions and again before starting; `null` when it can. */
internal fun startRefusal(token: String, now: Instant, online: Boolean): PreJoinPhase? = when {
    isTokenExpired(token, now) -> PreJoinPhase.TOKEN_EXPIRED
    !online -> PreJoinPhase.OFFLINE
    else -> null
}

/** The denied phase for the patient's answer; `null` when both are allowed. */
internal fun permissionRefusal(camera: Boolean, microphone: Boolean): PreJoinPhase? = when {
    !camera && !microphone -> PreJoinPhase.CAMERA_AND_MICROPHONE_DENIED
    !camera -> PreJoinPhase.CAMERA_DENIED
    !microphone -> PreJoinPhase.MICROPHONE_DENIED
    else -> null
}

/** Where the screen goes after Jitsi reported [event]: back to the start, or to the failure's state. */
internal fun phaseAfter(event: RxVideoEvent): PreJoinPhase = when (event) {
    RxVideoEvent.Joined -> PreJoinPhase.IN_CALL
    RxVideoEvent.Left -> PreJoinPhase.READY
    is RxVideoEvent.Failed -> when (event.failure) {
        RxVideoFailure.TokenExpired -> PreJoinPhase.TOKEN_EXPIRED
        RxVideoFailure.Offline -> PreJoinPhase.OFFLINE
        else -> PreJoinPhase.READY
    }
}
