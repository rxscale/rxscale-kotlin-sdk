package com.rxscale.patient.video

import android.content.Context
import com.rxscale.patient.core.JoinPayload
import org.jitsi.meet.sdk.JitsiMeetActivity

/**
 * Starts the call in the Jitsi Meet SDK's own full-screen activity, which handles its lifecycle,
 * audio routing and picture-in-picture itself, and returns the call's id in [CallTracker].
 * Jitsi's log lines are kept out of the device log, and the call is tracked, before it starts.
 */
internal fun startJitsiCall(context: Context, payload: JoinPayload): String {
    installJitsiLogFilter()
    val callId = CallTracker.start(context)
    JitsiMeetActivity.launch(context, conferenceOptions(payload, context.getString(R.string.rx_video_default_title)))
    return callId
}
