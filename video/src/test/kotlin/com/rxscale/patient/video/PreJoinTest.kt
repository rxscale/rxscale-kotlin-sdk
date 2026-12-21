package com.rxscale.patient.video

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.rxscale.patient.core.JoinPayload
import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleConfiguration
import org.jitsi.meet.sdk.BroadcastEvent
import org.jitsi.meet.sdk.JitsiMeetActivity
import org.jitsi.meet.sdk.JitsiMeetConferenceOptions
import org.jitsi.meet.sdk.log.JitsiMeetDefaultLogHandler
import org.jitsi.meet.sdk.log.JitsiMeetLogger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog
import timber.log.Timber

@RunWith(RobolectricTestRunner::class)
class PreJoinTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val events = mutableListOf<RxVideoEvent>()
    private val permissions = PermissionRegistry()
    private var now = NOW
    private var online = true
    private var shown by mutableStateOf(true)

    private val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom("https://api.example.com")))

    @Before
    fun freshProcess() {
        CallTracker.clear()
        // Jitsi's logger planted its default handler, which writes to the device log.
        Timber.uprootAll()
        JitsiMeetLogger.addHandler(JitsiMeetDefaultLogHandler())
        ShadowLog.clear()
    }

    @After
    fun forgetTheCall() {
        CallTracker.clear()
        Timber.uprootAll()
    }

    private fun show(payload: JoinPayload = joinPayload()) {
        compose.setContent {
            val screens = rememberSaveableStateHolder()
            WithPermissionRegistry(permissions) {
                if (shown) {
                    screens.SaveableStateProvider("call") {
                        VideoCall(rx, payload, onEvent = { events += it }, modifier = Modifier, clock = { now }, online = { online })
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /** The screen leaves the composition, keeping its saved state, as when its activity is destroyed. */
    private fun removeScreen() {
        compose.runOnUiThread { shown = false }
        compose.waitForIdle()
    }

    /** The screen comes back from its saved state, as when its activity is recreated. */
    private fun restoreScreen() {
        compose.runOnUiThread { shown = true }
        compose.waitForIdle()
    }

    /** Taps "Join call" twice within one frame, before the screen can change. */
    private fun doubleTapJoin() {
        val join = checkNotNull(text(R.string.rx_video_join).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.runOnUiThread {
            join()
            join()
        }
        compose.waitForIdle()
    }

    private fun text(id: Int) = compose.onNodeWithText(app.getString(id))

    private fun tap(id: Int) {
        text(id).performClick()
        compose.waitForIdle()
    }

    private fun startedJitsiCall(): JitsiMeetConferenceOptions? {
        val started = shadowOf(app).nextStartedActivity ?: return null
        assertEquals(JitsiMeetActivity::class.java.name, started.component?.className)
        return started.getParcelableExtra("JitsiMeetConferenceOptions", JitsiMeetConferenceOptions::class.java)
    }

    private fun broadcast(type: BroadcastEvent.Type, vararg extras: Pair<String, String>) {
        val intent = Intent(type.action)
        for ((key, value) in extras) {
            intent.putExtra(key, value)
        }
        LocalBroadcastManager.getInstance(app).sendBroadcastSync(intent)
        compose.waitForIdle()
    }

    private fun joinedCall() {
        permissions.answer(camera = true, microphone = true)
        show()
        tap(R.string.rx_video_join)
        checkNotNull(startedJitsiCall()) { "the call started" }
    }

    @Test
    fun showsTheRoomTitle() {
        show()
        compose.onNodeWithText(TITLE).assertIsDisplayed()
        text(R.string.rx_video_ready_message).assertIsDisplayed()
        text(R.string.rx_video_join).assertIsDisplayed()
    }

    @Test
    fun showsADefaultTitleWhenTheRoomHasNone() {
        show(joinPayload(displayTitle = null))
        text(R.string.rx_video_default_title).assertIsDisplayed()
    }

    @Test
    fun asksForCameraAndMicrophone() {
        permissions.answer(camera = true, microphone = true)
        show()
        tap(R.string.rx_video_join)

        assertEquals(listOf(listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)), permissions.requests)
    }

    @Test
    fun startsTheCallWhenBothAreAllowed() {
        permissions.answer(camera = true, microphone = true)
        val payload = joinPayload()
        show(payload)
        tap(R.string.rx_video_join)

        val options = checkNotNull(startedJitsiCall())
        assertEquals(ROOM, options.room)
        assertEquals(payload.token, options.token)
        assertEquals("https://meet.example.com", options.serverURL.toString())
        text(R.string.rx_video_in_call).assertIsDisplayed()
        assertEquals("nothing is reported before Jitsi has joined", emptyList<RxVideoEvent>(), events)
    }

    @Test
    fun startsWithoutAskingWhenAlreadyAllowed() {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        show()
        tap(R.string.rx_video_join)

        assertEquals(emptyList<List<String>>(), permissions.requests)
        checkNotNull(startedJitsiCall())
    }

    @Test
    fun deniedCameraLinksToTheAppSettings() {
        permissions.answer(camera = false, microphone = true)
        show()
        tap(R.string.rx_video_join)

        assertEquals(listOf(RxVideoEvent.Failed(RxVideoFailure.CameraDenied)), events)
        text(R.string.rx_video_camera_denied).assertIsDisplayed()
        text(R.string.rx_video_denied_message).assertIsDisplayed()

        tap(R.string.rx_video_open_settings)
        val settings = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, settings.action)
        assertEquals("package:${app.packageName}", settings.dataString)
        assertNull("no call was started", shadowOf(app).nextStartedActivity)
    }

    @Test
    fun deniedMicrophoneIsReported() {
        permissions.answer(camera = true, microphone = false)
        show()
        tap(R.string.rx_video_join)

        assertEquals(listOf(RxVideoEvent.Failed(RxVideoFailure.MicrophoneDenied)), events)
        text(R.string.rx_video_microphone_denied).assertIsDisplayed()
        assertNull(startedJitsiCall())
    }

    @Test
    fun bothDeniedReportsTheCamera() {
        permissions.answer(camera = false, microphone = false)
        show()
        tap(R.string.rx_video_join)

        assertEquals(listOf(RxVideoEvent.Failed(RxVideoFailure.CameraDenied)), events)
        text(R.string.rx_video_camera_and_microphone_denied).assertIsDisplayed()
    }

    @Test
    fun tryAgainAfterAllowingInSettingsStartsTheCall() {
        permissions.answer(camera = false, microphone = true)
        show()
        tap(R.string.rx_video_join)

        // The patient turned both on in the app's settings and came back.
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        tap(R.string.rx_video_try_again)

        checkNotNull(startedJitsiCall())
        assertEquals(listOf(RxVideoEvent.Failed(RxVideoFailure.CameraDenied)), events)
    }

    @Test
    fun expiredTokenIsRefusedBeforeAnything() {
        show(joinPayload(exp = NOW.minusSeconds(60)))

        assertEquals(listOf(RxVideoEvent.Failed(RxVideoFailure.TokenExpired)), events)
        text(R.string.rx_video_expired).assertIsDisplayed()
        text(R.string.rx_video_expired_message).assertIsDisplayed()
        text(R.string.rx_video_join).assertDoesNotExist()
        assertEquals(emptyList<List<String>>(), permissions.requests)
    }

    @Test
    fun tokenThatRunsOutOnThePreJoinScreenIsRefusedOnJoin() {
        permissions.answer(camera = true, microphone = true)
        show(joinPayload(exp = NOW.plusSeconds(120)))
        assertEquals(emptyList<RxVideoEvent>(), events)

        now = NOW.plusSeconds(100)
        tap(R.string.rx_video_join)

        assertEquals(listOf(RxVideoEvent.Failed(RxVideoFailure.TokenExpired)), events)
        text(R.string.rx_video_expired).assertIsDisplayed()
        assertEquals(emptyList<List<String>>(), permissions.requests)
        assertNull(startedJitsiCall())
    }

    private fun tag(name: String) = compose.onNodeWithTag(name, useUnmergedTree = true)

    private val politeLiveRegion = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    private val notLive = SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion)

    /**
     * The title is a heading, and the status line is a polite live region, so a screen reader
     * announces each change of state once: the headline when the state has one (a refusal), else
     * the message.
     */
    @Test
    fun theTitleIsAHeadingAndEachChangeOfStateIsAnnouncedPolitely() {
        permissions.answer(camera = false, microphone = true)
        show()
        tag(PreJoinTags.TITLE).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        tag(PreJoinTags.MESSAGE).assert(politeLiveRegion)

        tap(R.string.rx_video_join)
        tag(PreJoinTags.STATUS).assertTextEquals(app.getString(R.string.rx_video_camera_denied)).assert(politeLiveRegion)
        tag(PreJoinTags.MESSAGE).assert(notLive)

        online = false
        tap(R.string.rx_video_try_again)
        tag(PreJoinTags.STATUS).assertTextEquals(app.getString(R.string.rx_video_offline)).assert(politeLiveRegion)
        tag(PreJoinTags.MESSAGE).assert(notLive)

        online = true
        tap(R.string.rx_video_try_again)
        tag(PreJoinTags.MESSAGE).assertTextEquals(app.getString(R.string.rx_video_ready_message)).assert(politeLiveRegion)
        tag(PreJoinTags.TITLE).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun offlineAtStartIsReportedAndCanBeRetried() {
        online = false
        show()

        assertEquals(listOf(RxVideoEvent.Failed(RxVideoFailure.Offline)), events)
        text(R.string.rx_video_offline).assertIsDisplayed()
        text(R.string.rx_video_join).assertDoesNotExist()

        online = true
        tap(R.string.rx_video_try_again)
        text(R.string.rx_video_join).assertIsDisplayed()
        assertEquals(1, events.size)
    }

    @Test
    fun offlineOnJoinIsReported() {
        permissions.answer(camera = true, microphone = true)
        show()
        online = false
        tap(R.string.rx_video_join)

        assertEquals(listOf(RxVideoEvent.Failed(RxVideoFailure.Offline)), events)
        text(R.string.rx_video_offline).assertIsDisplayed()
        assertNull(startedJitsiCall())
    }

    @Test
    fun reportsJitsisEventsDuringTheCall() {
        joinedCall()

        broadcast(BroadcastEvent.Type.CONFERENCE_JOINED, "url" to "https://meet.example.com/$ROOM")
        assertEquals(listOf(RxVideoEvent.Joined), events)

        broadcast(BroadcastEvent.Type.CONFERENCE_TERMINATED, "url" to "https://meet.example.com/$ROOM")
        assertEquals(listOf(RxVideoEvent.Joined, RxVideoEvent.Left), events)
        text(R.string.rx_video_join).assertIsDisplayed()
    }

    @Test
    fun callTheServerRefusesShowsTheExpiredState() {
        joinedCall()

        broadcast(BroadcastEvent.Type.CONFERENCE_TERMINATED, "error" to "conference.authenticationRequired")
        assertEquals(listOf(RxVideoEvent.Failed(RxVideoFailure.TokenExpired)), events)
        text(R.string.rx_video_expired).assertIsDisplayed()
    }

    @Test
    fun broadcastsOutsideTheCallAreIgnored() {
        show()
        broadcast(BroadcastEvent.Type.CONFERENCE_JOINED)
        broadcast(BroadcastEvent.Type.CONFERENCE_TERMINATED, "error" to "conference.iceFailed")

        assertEquals(emptyList<RxVideoEvent>(), events)
    }

    @Test
    fun startingACallKeepsJitsisLinesOutOfTheDeviceLog() {
        joinedCall()

        assertEquals("Jitsi's default handler is uprooted", 0, Timber.forest().count { it is JitsiMeetDefaultLogHandler })
        JitsiMeetLogger.i(jitsiJoinLogLine(joinPayload().token))
        assertEquals(emptyList<String>(), patientDataIn(deviceLog()))
    }

    @Test
    fun joinedIsReportedOncePerCall() {
        joinedCall()

        // Jitsi reloads the conference at the same address and reports it joined again.
        broadcast(BroadcastEvent.Type.CONFERENCE_JOINED, "url" to "https://meet.example.com/$ROOM")
        broadcast(BroadcastEvent.Type.CONFERENCE_JOINED, "url" to "https://meet.example.com/$ROOM")
        broadcast(BroadcastEvent.Type.CONFERENCE_TERMINATED, "url" to "https://meet.example.com/$ROOM")
        // Nothing after the end of the call is reported.
        broadcast(BroadcastEvent.Type.CONFERENCE_JOINED, "url" to "https://meet.example.com/$ROOM")
        broadcast(BroadcastEvent.Type.CONFERENCE_TERMINATED, "error" to "conference.iceFailed")

        assertEquals(listOf(RxVideoEvent.Joined, RxVideoEvent.Left), events)
    }

    @Test
    fun doubleTapOnJoinStartsOneCall() {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        show()
        doubleTapJoin()

        checkNotNull(startedJitsiCall())
        assertNull("a second call was started", startedJitsiCall())
    }

    @Test
    fun tappingJoinAgainWhileThePermissionDialogIsOpenAsksOnce() {
        permissions.answer(camera = true, microphone = true)
        permissions.waitForPatient = true
        show()
        tap(R.string.rx_video_join)
        tap(R.string.rx_video_join)
        assertEquals(1, permissions.requests.size)

        compose.runOnUiThread { permissions.answerPending() }
        compose.waitForIdle()
        checkNotNull(startedJitsiCall())
        assertNull("a second call was started", startedJitsiCall())
    }

    @Test
    fun screenRecreatedDuringTheCallGetsTheEndExactlyOnce() {
        joinedCall()
        broadcast(BroadcastEvent.Type.CONFERENCE_JOINED, "url" to "https://meet.example.com/$ROOM")

        removeScreen()
        restoreScreen()
        text(R.string.rx_video_in_call).assertIsDisplayed()
        broadcast(BroadcastEvent.Type.CONFERENCE_TERMINATED, "url" to "https://meet.example.com/$ROOM")

        assertEquals(listOf(RxVideoEvent.Joined, RxVideoEvent.Left), events)
        text(R.string.rx_video_join).assertIsDisplayed()

        removeScreen()
        restoreScreen()
        assertEquals("nothing is reported again", listOf(RxVideoEvent.Joined, RxVideoEvent.Left), events)
    }

    @Test
    fun endOfTheCallWhileNoScreenExistsIsReportedOnRestore() {
        joinedCall()
        removeScreen()

        broadcast(BroadcastEvent.Type.CONFERENCE_JOINED, "url" to "https://meet.example.com/$ROOM")
        broadcast(BroadcastEvent.Type.CONFERENCE_TERMINATED, "error" to "connection.passwordRequired")
        assertEquals(emptyList<RxVideoEvent>(), events)

        restoreScreen()
        assertEquals(listOf(RxVideoEvent.Joined, RxVideoEvent.Failed(RxVideoFailure.TokenExpired)), events)
        text(R.string.rx_video_expired).assertIsDisplayed()

        removeScreen()
        restoreScreen()
        assertEquals("nothing is reported again", 2, events.size)
    }

    /**
     * After the process died during the call, the restored screen finds no call in the new
     * process. It cannot know how the call ended, so it reports nothing and offers to join again.
     */
    @Test
    fun callThisProcessDoesNotKnowGoesBackToTheStartWithoutAnEvent() {
        joinedCall()
        removeScreen()
        CallTracker.clear()

        restoreScreen()
        text(R.string.rx_video_join).assertIsDisplayed()
        assertEquals(emptyList<RxVideoEvent>(), events)
    }
}
