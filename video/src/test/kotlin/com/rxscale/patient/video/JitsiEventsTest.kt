package com.rxscale.patient.video

import android.content.Intent
import org.jitsi.meet.sdk.BroadcastEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Jitsi's broadcasts as its SDK sends them: `BroadcastEvent.buildIntent` puts every value of the
 * event's data into the intent as a string extra, and `CONFERENCE_TERMINATED` carries `error`
 * (the lib-jitsi-meet error name) only when the conference failed.
 */
@RunWith(RobolectricTestRunner::class)
class JitsiEventsTest {
    private fun received(type: BroadcastEvent.Type, vararg extras: Pair<String, String>): RxVideoEvent? {
        val intent = Intent(type.action)
        for ((key, value) in extras) {
            intent.putExtra(key, value)
        }
        val event = BroadcastEvent(intent)
        return videoEvent(event.type, event.data)
    }

    @Test
    fun joinedIsReported() {
        assertEquals(RxVideoEvent.Joined, received(BroadcastEvent.Type.CONFERENCE_JOINED, "url" to "https://meet.example.com/$ROOM"))
    }

    @Test
    fun terminatedWithoutErrorIsLeft() {
        assertEquals(RxVideoEvent.Left, received(BroadcastEvent.Type.CONFERENCE_TERMINATED, "url" to "https://meet.example.com/$ROOM"))
    }

    /**
     * On mobile Jitsi connects before the conference exists, so a token the server refuses while
     * connecting never becomes a conference failure: the SDK only sends `CONFERENCE_TERMINATED`
     * without `error` once that connection closes. The SDK checks `exp` before starting; a call
     * the server ends straight away reports [RxVideoEvent.Left].
     */
    @Test
    fun tokenRefusedWhileConnectingEndsWithoutErrorAndIsLeft() {
        assertEquals(RxVideoEvent.Left, received(BroadcastEvent.Type.CONFERENCE_TERMINATED, "url" to "https://meet.example.com/$ROOM"))
        assertEquals(RxVideoEvent.Left, received(BroadcastEvent.Type.CONFERENCE_TERMINATED, "error" to ""))
    }

    @Test
    fun refusedTokenIsTokenExpired() {
        for (error in listOf("connection.passwordRequired", "conference.authenticationRequired", "conference.connectionError.notAllowed")) {
            assertEquals(error, failed(RxVideoFailure.TokenExpired), received(BroadcastEvent.Type.CONFERENCE_TERMINATED, "error" to error))
        }
    }

    @Test
    fun brokenConnectionIsOffline() {
        for (error in listOf("connection.droppedError", "conference.connectionError")) {
            assertEquals(error, failed(RxVideoFailure.Offline), received(BroadcastEvent.Type.CONFERENCE_TERMINATED, "error" to error))
        }
    }

    @Test
    fun otherErrorsKeepJitsisName() {
        for (error in listOf("conference.iceFailed", "connection.serverError", "conference.max_users", "connection.otherError")) {
            assertEquals(failed(RxVideoFailure.Sdk(error)), received(BroadcastEvent.Type.CONFERENCE_TERMINATED, "error" to error))
        }
    }

    @Test
    fun otherBroadcastsAreNotReported() {
        for (type in BroadcastEvent.Type.entries - setOf(BroadcastEvent.Type.CONFERENCE_JOINED, BroadcastEvent.Type.CONFERENCE_TERMINATED)) {
            assertNull(type.name, received(type, "error" to "conference.iceFailed"))
        }
        assertNull("an unknown broadcast", videoEvent(null, null))
    }

    private fun failed(failure: RxVideoFailure) = RxVideoEvent.Failed(failure)
}
