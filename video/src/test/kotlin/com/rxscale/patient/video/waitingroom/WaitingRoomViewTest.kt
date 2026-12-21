package com.rxscale.patient.video.waitingroom

import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertiesAndroid
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.rxscale.patient.core.JoinPayload
import com.rxscale.patient.core.RxColors
import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxJoinPayloads
import com.rxscale.patient.core.RxLogo
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleConfiguration
import com.rxscale.patient.core.RxTheme
import com.rxscale.patient.video.CallTracker
import com.rxscale.patient.video.NOW
import com.rxscale.patient.video.PermissionRegistry
import com.rxscale.patient.video.RxVideoEvent
import com.rxscale.patient.video.RxVideoFailure
import com.rxscale.patient.video.TITLE
import com.rxscale.patient.video.WithPermissionRegistry
import com.rxscale.patient.video.joinToken
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * The waiting-room screen against a scripted server: the foreground, the device's elapsed time and
 * the polling clock are the test's, so a stay in the background is a value, not a wait.
 */
@RunWith(RobolectricTestRunner::class)
class WaitingRoomViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val server = ScriptedServer()
    private val foreground = MutableStateFlow(true)
    private val pollClock = TestTimeSource()
    private var elapsed = 5_000_000L
    private var videoNow = NOW
    private val events = mutableListOf<RxWaitingRoomEvent>()
    private val permissions = PermissionRegistry()
    private val entry = WaitingRoomEntry(QUEUE, visitReason = "Medication review")

    @Before
    fun startServer() {
        server.start()
        server.answer(PHONE_ROUTE, phoneJson(null))
        CallTracker.clear()
        WaitingRoomCalls.clear()
    }

    @After
    fun stopServer() {
        server.close()
        CallTracker.clear()
        WaitingRoomCalls.clear()
    }

    private fun show(modifier: Modifier = Modifier) {
        val theme = RxTheme(
            colors = RxColors(primary = 0xFF0B5FFF.toInt()),
            logo = RxLogo(android.R.drawable.star_big_on, contentDescription = "Example Health"),
        )
        val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom(server.url), theme = theme))
        val http = RxHttpClient(server.url, logger = null)
        val client = WaitingRoomClient(http, RxJoinPayloads(http, logger = null), foreground, timeSource = pollClock)
        compose.setContent {
            WithPermissionRegistry(permissions) {
                WaitingRoom(rx, entry, onEvent = { events += it }, client, elapsedRealtime = { elapsed }, videoClock = { videoNow }, online = { true }, modifier = modifier)
            }
        }
    }

    private fun tag(name: String) = compose.onNodeWithTag(name, useUnmergedTree = true)

    private fun awaitTag(name: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(name, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun exists(name: String): Boolean = compose.onAllNodesWithTag(name, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun text(name: String): String? = compose.onAllNodesWithTag(name, useUnmergedTree = true).fetchSemanticsNodes()
        .firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString()

    /**
     * The place in the queue, as UI automation reads it: the text of the node tagged
     * `rx_waiting_position` itself (the accessibility tree takes each node's own text).
     */
    private fun position(): String? = text("rx_waiting_position")

    private val politeLiveRegion = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    /** The app spends [seconds] in the background, by every clock the screen and the polling read. */
    private fun stayInTheBackground(seconds: Int) {
        foreground.value = false
        compose.waitForIdle()
        elapsed += seconds * 1_000L
        pollClock += seconds.seconds
    }

    private fun waitInTheQueue() {
        server.answer(STATUS_ROUTE, statusJson("WAITING", position = 3, waitMinutes = 30, doctors = 2))
        show()
        awaitTag("rx_waiting_state_waiting")
        assertEquals("3", position())
    }

    @Test
    fun theWaitingScreenShowsThePlaceTheWaitTheDoctorsAndTheVisitReason() {
        waitInTheQueue()

        tag("rx_waiting_title").assertTextEquals("Waiting room")
        tag("rx_waiting_estimated_wait").assertTextEquals("Estimated wait: 30 min")
        tag("rx_waiting_doctors_online").assertTextEquals("Doctors online: 2")
        tag("rx_waiting_visit_reason").assertTextEquals("Reason for your visit: Medication review")
        tag("rx_waiting_keep_open").assertIsDisplayed()
        // The phone row appears once the number is read, which can come after the waiting state.
        awaitTag("rx_waiting_phone_prompt")
        tag("rx_waiting_phone_prompt").assertTextEquals("Add a phone number so the practice can reach you if the video call fails.")
        assertFalse("no warning before the patient leaves the app", exists("rx_waiting_leave_warning"))
        assertEquals("Queue $QUEUE", server.requests.first { it.route == STATUS_ROUTE }.authorization)
        assertEquals(emptyList<RxWaitingRoomEvent>(), events)
    }

    @Test
    fun theLeaveAppWarningAppearsOnBackgrounding() {
        waitInTheQueue()

        foreground.value = false
        compose.waitForIdle()

        tag("rx_waiting_leave_warning").assertTextEquals(
            "You left the app. After about two minutes away, doctors no longer see you in the waiting room until you come back. " +
                "You keep your place in the queue.",
        ).assert(politeLiveRegion)
        assertFalse(exists("rx_waiting_keep_open"))
    }

    @Test
    @Config(qualifiers = "de")
    fun theLeaveAppWarningAppearsOnBackgroundingInGerman() {
        waitInTheQueue()

        foreground.value = false
        compose.waitForIdle()

        tag("rx_waiting_leave_warning").assertTextEquals(
            "Sie haben die App verlassen. Nach etwa zwei Minuten außerhalb der App sehen Ärztinnen und Ärzte Sie im " +
                "Wartezimmer erst wieder, wenn Sie zurückkommen. Ihr Platz in der Warteschlange bleibt erhalten.",
        )
        tag("rx_waiting_title").assertTextEquals("Wartezimmer")
    }

    @Test
    fun noRequestWhileTheAppIsInTheBackground() {
        waitInTheQueue()
        val before = server.routes().count { it == STATUS_ROUTE }

        stayInTheBackground(seconds = 600)
        compose.waitForIdle()

        assertEquals(before, server.routes().count { it == STATUS_ROUTE })
    }

    @Test
    fun afterMoreThan120SecondsInTheBackgroundTheFirstStatusTimedOutShowsTheRejoinStateNotAStalePosition() {
        waitInTheQueue()
        stayInTheBackground(seconds = 121)
        // The answer takes a moment, so the screen is seen between the return and the answer.
        server.answer(STATUS_ROUTE, statusJson("TIMED_OUT"), delayMillis = 1_500)

        foreground.value = true
        compose.waitForIdle()

        tag("rx_waiting_state_checking").assertExists()
        assertFalse("the stale position is not shown", exists("rx_waiting_position"))
        awaitTag("rx_waiting_state_timed_out")
        tag("rx_waiting_status").assertTextEquals("You lost your place in the queue")
        assertFalse(exists("rx_waiting_position"))
        assertEquals(listOf<RxWaitingRoomEvent>(RxWaitingRoomEvent.TimedOut), events)

        tag("rx_waiting_rejoin").assertIsDisplayed().performClick()
        assertEquals(listOf(RxWaitingRoomEvent.TimedOut, RxWaitingRoomEvent.RejoinRequested), events)
    }

    @Test
    fun backWithin120SecondsTheScreenKeepsThePositionUntilTheNextStatus() {
        waitInTheQueue()
        stayInTheBackground(seconds = 119)
        server.answer(STATUS_ROUTE, statusJson("WAITING", position = 2, waitMinutes = 15, doctors = 2), delayMillis = 1_500)

        foreground.value = true
        compose.waitForIdle()

        tag("rx_waiting_state_waiting").assertExists()
        assertEquals("3", position())
        tag("rx_waiting_leave_warning").assertIsDisplayed()
        compose.waitUntil(10_000) { position() == "2" }
    }

    @Test
    fun aDoctorTakingThePatientHandsOverToTheVideoCall() {
        server.answer(STATUS_ROUTE, statusJson("ALLOCATED"))
        server.answer(VIDEO_TOKEN_ROUTE, """{"token":"${joinToken(NOW.plusSeconds(7_200))}","video_room_id":"$WAITING_ROOM"}""")
        server.answer("GET /v1/patient/sdk-config", """{"video":{"provider":"jitsi","server_url":"https://meet.example.com"}}""")
        server.answer("GET /v1/patient/meeting-rooms/$WAITING_ROOM/display-title", """{"display_title":"$TITLE"}""")
        show()

        awaitTag("rx_video_state_ready")
        tag("rx_video_title").assertTextEquals(TITLE)
        tag("rx_video_join").assertIsDisplayed().assertIsEnabled()
        assertEquals(listOf<RxWaitingRoomEvent>(RxWaitingRoomEvent.Allocated), events)
        assertEquals("Queue $QUEUE", server.requests.first { it.route == VIDEO_TOKEN_ROUTE }.authorization)

        permissions.answer(camera = false, microphone = true)
        tag("rx_video_join").performClick()
        compose.waitForIdle()
        assertEquals(
            "the video call's events reach the app through the waiting room",
            listOf(RxWaitingRoomEvent.Allocated, RxWaitingRoomEvent.Video(RxVideoEvent.Failed(RxVideoFailure.CameraDenied))),
            events,
        )
    }

    @Test
    fun aCallThatCannotBeLoadedOffersToTryAgain() {
        server.answer(STATUS_ROUTE, statusJson("ALLOCATED"))
        server.answer(VIDEO_TOKEN_ROUTE, """{"error":"Bad request"}""", status = 503)
        show()

        awaitTag("rx_waiting_state_connect_failed")
        tag("rx_waiting_status").assertTextEquals("The video call could not be loaded")
        tag("rx_waiting_message").assertTextEquals("Try again in a moment. The doctor is waiting for you.")

        server.answer(VIDEO_TOKEN_ROUTE, """{"token":"${joinToken(NOW.plusSeconds(7_200))}","video_room_id":"$WAITING_ROOM"}""")
        tag("rx_waiting_retry").performClick()
        awaitTag("rx_video_state_ready")
        assertEquals("Allocated is reported once", listOf<RxWaitingRoomEvent>(RxWaitingRoomEvent.Allocated), events)
    }

    @Test
    fun aNetworkFailureLoadingTheCallAsksToCheckTheConnection() {
        server.allocate(tokenExpiresAt = NOW.plusSeconds(7_200))
        server.disconnect(VIDEO_TOKEN_ROUTE)
        show()

        awaitTag("rx_waiting_state_connect_failed")
        tag("rx_waiting_status").assertTextEquals("The video call could not be loaded")
        tag("rx_waiting_message").assertTextEquals("Check your connection, then try again. The doctor is waiting for you.")
        tag("rx_waiting_retry").assertIsDisplayed()
    }

    @Test
    fun anEntryWhoseCallIsNotFoundEndsAsUnavailable() {
        server.allocate(tokenExpiresAt = NOW.plusSeconds(7_200))
        server.answer(VIDEO_TOKEN_ROUTE, """{"error":"Resource not found"}""", status = 404)
        show()

        awaitTag("rx_waiting_state_unavailable")
        tag("rx_waiting_rejoin").assertIsDisplayed()
        assertEquals(2, events.size)
        assertEquals(RxWaitingRoomEvent.Allocated, events[0])
        assertTrue(events[1].let { it is RxWaitingRoomEvent.Failed && it.error is RxError.NotFound })
    }

    @Test
    fun anExpiredCallInMemoryIsReplacedByANewOne() {
        val expired = NOW.minusSeconds(60)
        WaitingRoomCalls[QUEUE] = JoinPayload(WAITING_ROOM, joinToken(expired), expired, "https://meet.example.com", TITLE)
        server.allocate(tokenExpiresAt = NOW.plusSeconds(7_200))
        show()

        awaitTag("rx_video_state_ready")
        assertEquals("a new video token", 1, server.routes().count { it == VIDEO_TOKEN_ROUTE })
        assertFalse(exists("rx_video_state_expired"))
        assertEquals(listOf<RxWaitingRoomEvent>(RxWaitingRoomEvent.Allocated), events)
    }

    @Test
    fun aCallLinkThatExpiresOnThePreJoinScreenIsLoadedAgain() {
        server.allocate(tokenExpiresAt = NOW.plusSeconds(60))
        show()
        awaitTag("rx_video_state_ready")

        server.allocate(tokenExpiresAt = NOW.plusSeconds(7_200))
        videoNow = NOW.plusSeconds(120)
        tag("rx_video_join").performClick()

        compose.waitUntil(10_000) { server.routes().count { it == VIDEO_TOKEN_ROUTE } == 2 }
        awaitTag("rx_video_state_ready")
        assertFalse("the waiting room loads a new link instead of the appointment's expired message", exists("rx_video_state_expired"))
        assertEquals(
            listOf(RxWaitingRoomEvent.Allocated, RxWaitingRoomEvent.Video(RxVideoEvent.Failed(RxVideoFailure.TokenExpired))),
            events,
        )
    }

    @Test
    fun aCallLinkThatHasExpiredWhenItArrivesSaysSoInTheWaitingRoomsWords() {
        server.allocate(tokenExpiresAt = NOW.minusSeconds(60))
        show()

        awaitTag("rx_waiting_state_connect_failed")
        tag("rx_waiting_status").assertTextEquals("The link to the video call has expired")
        tag("rx_waiting_message").assertTextEquals("Check the date and time of your device, then try again.")
        assertFalse(exists("rx_video_state_expired"))

        server.allocate(tokenExpiresAt = NOW.plusSeconds(7_200))
        tag("rx_waiting_retry").performClick()
        awaitTag("rx_video_state_ready")
    }

    @Test
    fun theTitleIsAHeadingAndThePlaceIsOneElementThatAnnouncesItsChanges() {
        waitInTheQueue()

        tag("rx_waiting_title").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        // UI automation finds the place by its tag and reads the number from that node itself.
        compose.onNodeWithTag("rx_waiting_position", useUnmergedTree = true).assertTextEquals("3")
        // A screen reader reads the number and its label as one element, and announces a new place.
        compose.onNode(hasText("Your place in the queue"))
            .assertTextEquals("3", "Your place in the queue")
            .assert(politeLiveRegion)
    }

    @Test
    fun aCallThatIsNotThereAnyMoreGoesBackToCheckingAndTheNextStatusDecides() {
        server.answer(STATUS_ROUTE, statusJson("ALLOCATED"))
        // As when the entry was cancelled after a doctor took the patient.
        server.answer(VIDEO_TOKEN_ROUTE, """{"error":"Not yet allocated to a doctor"}""", status = 400)
        show()

        compose.waitUntil(10_000) { server.routes().count { it == VIDEO_TOKEN_ROUTE } == 1 && exists("rx_waiting_state_checking") }
        assertFalse("no Try again that cannot succeed", exists("rx_waiting_retry"))
        assertFalse(exists("rx_waiting_state_connect_failed"))
        assertEquals("the next read keeps the 15 s rhythm, no loop", 1, server.routes().count { it == STATUS_ROUTE })

        server.answer(STATUS_ROUTE, statusJson("CANCELLED"))
        pollClock += 16.seconds
        compose.mainClock.advanceTimeBy(16_000)

        awaitTag("rx_waiting_state_cancelled")
        assertEquals(listOf(RxWaitingRoomEvent.Allocated, RxWaitingRoomEvent.Cancelled), events)
    }

    @Test
    fun aConnectionProblemIsShownAndAnnounced() {
        server.answer(STATUS_ROUTE, """{"error":"Bad gateway"}""", status = 502)
        show()

        awaitTag("rx_waiting_reconnecting")
        tag("rx_waiting_state_checking").assertExists()
        tag("rx_waiting_reconnecting").assertTextEquals("Connection problem. Trying again…").assert(politeLiveRegion)
    }

    @Test
    fun theApisFixedBadRequestOnAStatusReadKeepsThePlaceAndTheNextReadDecides() {
        waitInTheQueue()

        // The API's answer for a failure of its own, on a read that has no input that can be wrong.
        server.answer(STATUS_ROUTE, """{"error":"Bad request"}""", status = 400)
        pollClock += 16.seconds
        compose.mainClock.advanceTimeBy(16_000)
        awaitTag("rx_waiting_reconnecting")
        tag("rx_waiting_state_waiting").assertExists()
        assertEquals("the place stays", "3", position())
        assertFalse("no rejoin offered", exists("rx_waiting_rejoin"))

        server.answer(STATUS_ROUTE, statusJson("WAITING", position = 2, waitMinutes = 15, doctors = 2))
        pollClock += 16.seconds
        compose.mainClock.advanceTimeBy(16_000)
        compose.waitUntil(10_000) { position() == "2" }
        assertFalse(exists("rx_waiting_reconnecting"))
        assertEquals(3, server.routes().count { it == STATUS_ROUTE })
        assertEquals("no Failed: the wait goes on", emptyList<RxWaitingRoomEvent>(), events)
    }

    @Test
    fun aDoctorWhoIsReadyIsAnnounced() {
        // The video token comes late, so the screen is seen while the call loads.
        server.allocate(tokenExpiresAt = NOW.plusSeconds(7_200), delayMillis = 1_500)
        show()

        awaitTag("rx_waiting_state_connecting")
        tag("rx_waiting_status").assertTextEquals("A doctor is ready for you").assert(politeLiveRegion)
        tag("rx_waiting_message").assertTextEquals("Loading the video call…")
        awaitTag("rx_video_state_ready")
    }

    @Test
    fun leavingTheQueueDeletesTheEntryAndReportsLeft() {
        waitInTheQueue()
        server.answer(LEAVE_ROUTE, """{"message":"Registration cancelled"}""")

        tag("rx_waiting_leave").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performScrollTo().performClick()

        awaitTag("rx_waiting_state_left")
        assertEquals("Queue $QUEUE", server.requests.single { it.route == LEAVE_ROUTE }.authorization)
        assertEquals(listOf<RxWaitingRoomEvent>(RxWaitingRoomEvent.Left), events)
        tag("rx_waiting_rejoin").assertIsDisplayed()
    }

    @Test
    fun aFailedLeaveKeepsThePatientInTheQueueAndSaysSo() {
        waitInTheQueue()
        server.answer(LEAVE_ROUTE, """{"error":"Resource not found"}""", status = 404)

        tag("rx_waiting_leave").performScrollTo().performClick()

        awaitTag("rx_waiting_leave_failed")
        tag("rx_waiting_state_waiting").assertExists()
        tag("rx_waiting_leave").assertIsEnabled()
        assertEquals(emptyList<RxWaitingRoomEvent>(), events)
    }

    @Test
    fun aFinalStatusDuringALeaveThatFailsDoesNotEndTheHeartbeat() {
        waitInTheQueue()
        // The leave fails, but only after the next status read.
        server.answer(LEAVE_ROUTE, """{"error":"Bad request"}""", status = 500, delayMillis = 2_000)
        tag("rx_waiting_leave").performScrollTo().performClick()

        // Meanwhile the server reports the entry cancelled; while the leave is under way the screen
        // waits for the leave instead, and the polling ends with that final status.
        server.answer(STATUS_ROUTE, statusJson("CANCELLED"))
        pollClock += 16.seconds
        compose.mainClock.advanceTimeBy(16_000)
        compose.waitUntil(10_000) { server.routes().count { it == STATUS_ROUTE } == 2 }
        tag("rx_waiting_state_waiting").assertExists()

        server.answer(STATUS_ROUTE, statusJson("WAITING", position = 2, waitMinutes = 15, doctors = 2))
        awaitTag("rx_waiting_leave_failed")

        // The polling starts again, so the entry keeps its heartbeat and the next status decides.
        compose.waitUntil(10_000) { position() == "2" }
        assertEquals(3, server.routes().count { it == STATUS_ROUTE })
        assertEquals(emptyList<RxWaitingRoomEvent>(), events)
    }

    @Test
    fun allocatedAgainAfterACallThatWasNotThereIsReportedOnceAndReachesThePreJoinScreen() {
        server.answer(STATUS_ROUTE, statusJson("ALLOCATED"))
        server.answer(VIDEO_TOKEN_ROUTE, """{"error":"Not yet allocated to a doctor"}""", status = 400)
        show()
        compose.waitUntil(10_000) { server.routes().count { it == VIDEO_TOKEN_ROUTE } == 1 && exists("rx_waiting_state_checking") }

        // A doctor takes the patient (again), and this time the call loads.
        server.allocate(tokenExpiresAt = NOW.plusSeconds(7_200))
        pollClock += 16.seconds
        compose.mainClock.advanceTimeBy(16_000)

        awaitTag("rx_video_state_ready")
        assertEquals(listOf<RxWaitingRoomEvent>(RxWaitingRoomEvent.Allocated), events)
    }

    @Test
    fun aCancelledEntryReportsCancelled() {
        server.answer(STATUS_ROUTE, statusJson("CANCELLED"))
        show()

        awaitTag("rx_waiting_state_cancelled")
        tag("rx_waiting_status").assertTextEquals("Your place in the queue was cancelled")
        tag("rx_waiting_message").assertTextEquals("You are no longer in the queue.")
        assertEquals(listOf<RxWaitingRoomEvent>(RxWaitingRoomEvent.Cancelled), events)
    }

    @Test
    fun anEntryThatCannotBeReadReportsWhy() {
        show()

        awaitTag("rx_waiting_state_unavailable")
        assertEquals(1, events.size)
        assertTrue(events.single().let { it is RxWaitingRoomEvent.Failed && it.error is RxError.NotFound })
    }

    @Test
    fun aMissingPhoneNumberCanBeAddedWithPut() {
        waitInTheQueue()
        awaitTag("rx_waiting_phone_input")
        tag("rx_waiting_phone_save").assertIsNotEnabled()
        server.answer(SET_PHONE_ROUTE, """{"message":"Phone number updated"}""")

        tag("rx_waiting_phone_input").performTextInput("555-0100")
        server.answer(PHONE_ROUTE, phoneJson("***0100"))
        tag("rx_waiting_phone_save").performScrollTo().performClick()

        awaitTag("rx_waiting_phone_on_file")
        tag("rx_waiting_phone_on_file").assertTextEquals("The practice can reach you at ***0100.")
        val put = server.requests.single { it.route == SET_PHONE_ROUTE }
        assertEquals("""{"phone_number":"555-0100"}""", put.body)
        assertEquals("Queue $QUEUE", put.authorization)
    }

    @Test
    fun aNumberAlreadyOnFileShowsThatNumber() {
        waitInTheQueue()
        awaitTag("rx_waiting_phone_input")
        server.answer(SET_PHONE_ROUTE, """{"error":"A phone number is already on file"}""", status = 409)
        server.answer(PHONE_ROUTE, phoneJson("***0100"))

        tag("rx_waiting_phone_input").performTextInput("555-0199")
        tag("rx_waiting_phone_save").performScrollTo().performClick()

        awaitTag("rx_waiting_phone_on_file")
        assertFalse(exists("rx_waiting_phone_input"))
    }

    @Test
    fun aNumberTheServerRefusesSaysWhatIsExpected() {
        waitInTheQueue()
        awaitTag("rx_waiting_phone_input")
        server.answer(SET_PHONE_ROUTE, """{"error":{"phone_number":["Length must be between 5 and 20."]}}""", status = 400)

        tag("rx_waiting_phone_input").performTextInput("5550")
        tag("rx_waiting_phone_save").performScrollTo().performClick()

        awaitTag("rx_waiting_phone_error")
        tag("rx_waiting_phone_error").assertTextEquals("Enter a phone number with 5 to 20 characters.")
    }

    @Test
    fun theTagsAreExposedAsResourceIdsAndAHostTagKeepsTheStateTag() {
        server.answer(STATUS_ROUTE, statusJson("WAITING", position = 1, waitMinutes = 0, doctors = 0))
        show(modifier = Modifier.testTag("host"))
        awaitTag("rx_waiting_state_waiting")

        tag("host").assert(hasAnyDescendant(hasTestTag("rx_waiting_state_waiting")))
        tag("rx_waiting_state_waiting").assert(SemanticsMatcher.expectValue(SemanticsPropertiesAndroid.TestTagsAsResourceId, true))
        tag("rx_waiting_logo").assertIsDisplayed()
        tag("rx_waiting_estimated_wait").assertTextEquals("You are next.")
        tag("rx_waiting_doctors_online").assertTextEquals("No doctor is online at the moment.")
        tag("rx_waiting_leave").performScrollTo().assertIsDisplayed()
    }
}
