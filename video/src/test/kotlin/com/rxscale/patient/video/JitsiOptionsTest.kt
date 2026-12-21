package com.rxscale.patient.video

import android.os.Bundle
import android.os.Parcel
import org.jitsi.meet.sdk.JitsiMeetConferenceOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.URL

@RunWith(RobolectricTestRunner::class)
class JitsiOptionsTest {
    @Test
    fun startsTheCallFromThePayload() {
        val payload = joinPayload()
        val options = conferenceOptions(payload, fallbackSubject = "Video consultation")

        assertEquals("https://meet.example.com", options.serverURL.toString())
        assertEquals(ROOM, options.room)
        assertEquals(payload.token, options.token)
    }

    @Test
    fun subjectIsTheDisplayTitleAndTheNameIsReadOnly() {
        val config = conferenceOptions(joinPayload(), fallbackSubject = "Video consultation").config()

        assertEquals(TITLE, config.getString("subject"))
        assertTrue("readOnlyName is set", config.containsKey("readOnlyName"))
        assertTrue(config.getBoolean("readOnlyName"))
    }

    @Test
    fun subjectFallsBackWhenTheRoomHasNoTitle() {
        val config = conferenceOptions(joinPayload(displayTitle = null), fallbackSubject = "Video consultation").config()

        assertEquals("the room name is never shown as the title", "Video consultation", config.getString("subject"))
    }

    @Test
    fun switchesOffPrejoinInviteShareRecordingStreamingChatAndLobbyPassword() {
        val flags = conferenceOptions(joinPayload(), fallbackSubject = "Video consultation").featureFlags

        // Jitsi's flag names (react/features/base/flags/constants.ts), all off.
        val off = setOf(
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
        assertEquals(off, flags.keySet())
        for (flag in off) {
            assertEquals("$flag is off", false, flags.getBoolean(flag, true))
        }
    }

    /**
     * The config overrides. Jitsi has no getter for them, so they are read back through the
     * options' public Parcelable form: server URL, room, token, then the config bundle.
     */
    private fun JitsiMeetConferenceOptions.config(): Bundle {
        val parcel = Parcel.obtain()
        try {
            writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            parcel.readSerializable(javaClass.classLoader, URL::class.java)
            parcel.readString()
            parcel.readString()
            return checkNotNull(parcel.readBundle(javaClass.classLoader))
        }
        finally {
            parcel.recycle()
        }
    }
}
