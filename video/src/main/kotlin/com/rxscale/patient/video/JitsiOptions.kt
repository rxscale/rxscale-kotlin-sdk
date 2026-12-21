package com.rxscale.patient.video

import com.rxscale.patient.core.JoinPayload
import org.jitsi.meet.sdk.JitsiMeetConferenceOptions
import java.net.URI

/**
 * The Jitsi features the call runs without, by their Jitsi feature flag names: Jitsi's own
 * pre-join page (the SDK shows its own), inviting and dial-in, video sharing, recording, live
 * streaming, chat, and the meeting password, security options and lobby controls.
 */
internal val DISABLED_FEATURE_FLAGS: List<String> = listOf(
    "prejoinpage.enabled",
    "invite.enabled",
    "invite-dial-in.enabled",
    "video-share.enabled",
    "recording.enabled",
    "ios.recording.enabled",
    "live-streaming.enabled",
    "chat.enabled",
    "meeting-password.enabled",
    "security-options.enabled",
    "lobby-mode.enabled",
)

/**
 * The options Jitsi starts the call with: the payload's server, room and token, its title as the
 * subject ([fallbackSubject] when the room has none, so the room name is never shown), a name the
 * patient cannot change (it comes from the token), and [DISABLED_FEATURE_FLAGS] off.
 */
internal fun conferenceOptions(payload: JoinPayload, fallbackSubject: String): JitsiMeetConferenceOptions {
    val builder = JitsiMeetConferenceOptions.Builder()
        .setServerURL(URI(payload.serverUrl).toURL())
        .setRoom(payload.roomName)
        .setToken(payload.token)
        .setSubject(payload.displayTitle ?: fallbackSubject)
        .setConfigOverride("readOnlyName", true)
    for (flag in DISABLED_FEATURE_FLAGS) {
        builder.setFeatureFlag(flag, false)
    }
    return builder.build()
}
