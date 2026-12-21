package com.rxscale.patient.chat

import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.rxscale.patient.core.RxColors
import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxLogo
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleConfiguration
import com.rxscale.patient.core.RxTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import mockwebserver3.MockResponse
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")

/** The day of the fixtures' messages (Unix times around 1 800 000 000) in Berlin. */
internal val MESSAGE_DAY: LocalDate = LocalDate.of(2027, 1, 15)

/** The screen's first wait before it tries again by itself, in the tests of those tries: their poll interval. */
private const val RESTART_MILLIS = 300L

/** What a timer may round a wait down by. */
private const val TIMER_SLACK_MILLIS = 5L

/** The chat screen against a scripted server, in real time with short intervals. */
@RunWith(RobolectricTestRunner::class)
class ChatViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val server = ChatServer()
    private val events = CopyOnWriteArrayList<RxChatEvent>()
    private val foreground = MutableStateFlow(true)

    @Before
    fun startServer() {
        server.start()
        server.messages(message(1, body = "Good morning."), message(2, ChatSender.PATIENT, body = "Much better, thank you."))
        server.answer(TYPING_ROUTE, """{"ok":true}""")
        server.answer(TYPING_STATUS_ROUTE, """{"typing":false,"poll_interval_ms":5000}""")
        server.answer(READ_ROUTE, """{"ok":true}""")
    }

    @After
    fun stopServer() {
        server.close()
    }

    private val rx = RxScale(
        app,
        RxScaleConfiguration(
            environment = RxEnvironment.custom("https://api.example.com"),
            theme = RxTheme(colors = RxColors(primary = 0xFF0B5FFF.toInt()), logo = RxLogo(android.R.drawable.star_big_on, contentDescription = "Example Health")),
        ),
    )

    private fun show(client: ChatClient = server.client(foreground = foreground), modifier: Modifier = Modifier) {
        compose.setContent {
            ChatView(rx, CONVERSATION, onEvent = { events += it }, client = client, zone = BERLIN, today = { MESSAGE_DAY }, modifier = modifier)
        }
    }

    private fun nodes(tag: String): List<SemanticsNode> = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()

    private fun exists(tag: String): Boolean = nodes(tag).isNotEmpty()

    private fun awaitTag(tag: String) {
        compose.waitUntil(10_000) { exists(tag) }
    }

    private fun text(tag: String): String = nodes(tag).single().config.getOrNull(SemanticsProperties.Text)!!.joinToString { it.text }

    private fun descriptions(): List<String> = compose.onAllNodesWithTag(ChatTags.MESSAGE).fetchSemanticsNodes()
        .map { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.single() }

    @Test
    fun itLoadsAndThenShowsTheConversationWithBothSides() {
        server.answer(MESSAGES_ROUTE, "[" + message(1, body = "Good morning.").toServerJson() + "]", delayMillis = 500)
        show()
        assertTrue(exists("rx_chat_state_loading"))
        assertEquals("Loading the conversation…", text(ChatTags.STATUS))
        server.messages(message(1, body = "Good morning."), message(2, ChatSender.PATIENT, body = "Much better, thank you."))
        awaitTag("rx_chat_state_ready")
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE).size == 2 }

        assertEquals(listOf("Good morning.", "Much better, thank you."), nodes(ChatTags.MESSAGE_TEXT).map { it.config.getOrNull(SemanticsProperties.Text)!!.single().text }.reversed())
        assertEquals("Today", text(ChatTags.DAY))
        assertEquals(listOf(RxChatEvent.Opened), events)
    }

    @Test
    fun eachMessageIsOneElementWithItsSenderAndTime() {
        show()
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE).size == 2 }
        val described = descriptions()
        assertTrue(described.toString(), described.any { it.startsWith("Your doctor, 9:01") && it.endsWith(": Good morning.") })
        assertTrue(described.toString(), described.any { it.startsWith("You, 9:02") && it.endsWith(": Much better, thank you.") })
        assertTrue("the title is a heading", nodes(ChatTags.TITLE).single().config.contains(SemanticsProperties.Heading))
    }

    @Test
    fun timesFollowTheDevicesTwentyFourHourSetting() {
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        show()
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE).size == 2 }
        assertTrue(descriptions().toString(), descriptions().any { it.startsWith("Your doctor, 09:01:") })
        assertEquals(listOf("09:01", "09:02"), nodes(ChatTags.MESSAGE_TIME).map { it.config.getOrNull(SemanticsProperties.Text)!!.single().text }.sorted())
    }

    @Test
    fun aChangeOfTheTwentyFourHourSettingShowsWhenTheAppComesBack() {
        show()
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE_TIME).size == 2 }
        assertTrue(times().toString(), times().all { it.endsWith("AM") })
        // The patient changes the setting in the system settings, outside the app.
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitUntil(10_000) { times() == listOf("09:01", "09:02") }
    }

    private fun times(): List<String> = nodes(ChatTags.MESSAGE_TIME).map { it.config.getOrNull(SemanticsProperties.Text)!!.single().text }.sorted()

    @Test
    fun aMessageThatArrivesWhileTheScreenShowsIsAnnouncedPolitelyAndTheFirstOnesAreNot() {
        show()
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE).size == 2 }
        // One node that is always there and changes its text: a node that appears with the message
        // is not announced.
        val before = nodes(ChatTags.ANNOUNCEMENT).single()
        assertEquals(LiveRegionMode.Polite, before.config.getOrNull(SemanticsProperties.LiveRegion))
        assertEquals("the first messages are not announced", null, before.config.getOrNull(SemanticsProperties.ContentDescription))

        server.answer(MESSAGES_ROUTE) { request ->
            val body = if (request.url.queryParameter("after_sequence") == "2") "[" + message(3, body = "See you soon.").toServerJson() + "]" else "[]"
            MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body(body).build()
        }
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE).size == 3 }
        compose.waitForIdle()
        val after = nodes(ChatTags.ANNOUNCEMENT).single()
        assertEquals("the same node", before.id, after.id)
        assertEquals(LiveRegionMode.Polite, after.config.getOrNull(SemanticsProperties.LiveRegion))
        val announced = after.config.getOrNull(SemanticsProperties.ContentDescription)!!.single()
        assertTrue(announced, announced.startsWith("Your doctor, 9:03") && announced.endsWith(": See you soon."))
        assertTrue("no message is a live region of its own", compose.onAllNodesWithTag(ChatTags.MESSAGE).fetchSemanticsNodes().none { it.config.contains(SemanticsProperties.LiveRegion) })
        assertTrue("it draws nothing in the way", after.boundsInRoot.height <= 4f)
    }

    @Test
    fun aMessageOnANewDayComesIntoViewWithItsSeparator() {
        show()
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE).size == 2 }
        val tomorrow = message(3, body = "Good morning again.").copy(createdAt = Instant.parse("2027-01-16T08:00:00Z"))
        server.answer(MESSAGES_ROUTE) { request ->
            val body = if (request.url.queryParameter("after_sequence") == "2") "[" + tomorrow.toServerJson() + "]" else "[]"
            MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body(body).build()
        }
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE_TEXT).any { it.config.getOrNull(SemanticsProperties.Text)!!.single().text == "Good morning again." } }
        val list = nodes(ChatTags.MESSAGES).single().boundsInRoot
        val arrived = nodes(ChatTags.MESSAGE_TEXT).single { it.config.getOrNull(SemanticsProperties.Text)!!.single().text == "Good morning again." }.boundsInRoot
        assertTrue("the new message is in view: $arrived in $list", arrived.top >= list.top && arrived.bottom <= list.bottom && arrived.height > 0)
        assertTrue("its day's separator shows too", nodes(ChatTags.DAY).any { it.config.getOrNull(SemanticsProperties.Text)!!.single().text == "January 16, 2027" })
    }

    @Test
    fun aNewMessageDoesNotPullTheListDownWhileThePatientReadsOlderOnes() {
        server.messages(*(1L..30L).map { message(it) }.toTypedArray())
        show()
        compose.waitUntil(10_000) { "Message 30" in texts() }
        // The list runs from the bottom up: the oldest message and its day's separator have the highest indices.
        compose.onNodeWithTag(ChatTags.MESSAGES).performScrollToIndex(30)
        compose.waitUntil(10_000) { "Message 1" in texts() }
        server.answer(MESSAGES_ROUTE) { request ->
            val body = if (request.url.queryParameter("after_sequence") == "30") "[" + message(31).toServerJson() + "]" else "[]"
            MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body(body).build()
        }
        // The read after the new message asks for what came after it.
        compose.waitUntil(10_000) { server.requests.any { it.query == "after_sequence=31&limit=100" } }
        compose.waitForIdle()
        assertTrue("the patient still reads the oldest message", "Message 1" in texts())
        assertFalse("the new message waits below", "Message 31" in texts())
    }

    private fun dayTexts(): List<String> = nodes(ChatTags.DAY).map { it.config.getOrNull(SemanticsProperties.Text)!!.single().text }

    @Test
    fun everyMessageShowsWhenASendFromTheEveningBeforeFailedAndTheDoctorWroteTheNextDay() {
        val evening = message(1, body = "Please write if it gets worse.").copy(createdAt = Instant.parse("2027-01-14T10:00:00Z"))
        server.messages(evening, message(2, body = "How are you today?"))
        server.answer(SEND_ROUTE, "<html>Bad Gateway</html>", status = 502)
        show(server.client(foreground = foreground, clock = { Instant.parse("2027-01-14T21:30:00Z") }))
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE).size == 2 }
        compose.onNodeWithTag(ChatTags.INPUT).performTextInput("It got worse.")
        compose.onNodeWithTag(ChatTags.SEND).performClick()

        awaitTag(ChatTags.SEND_AGAIN)
        compose.waitForIdle()
        assertEquals(listOf("Please write if it gets worse.", "How are you today?", "It got worse."), texts().reversed())
        assertEquals("the unsent message joins today", listOf("Today"), dayTexts())
        // From the bottom up: the unsent message, today's message, today, yesterday's message, yesterday.
        compose.onNodeWithTag(ChatTags.MESSAGES).performScrollToIndex(4)
        compose.waitForIdle()
        assertTrue(dayTexts().toString(), "Yesterday" in dayTexts())
    }

    @Test
    fun withADeviceClockADayBehindAMessageBeingSentStaysUnderToday() {
        server.accepts(3, delayMillis = 1_500)
        show(server.client(foreground = foreground, clock = { message(2).createdAt.minus(Duration.ofDays(1)) }))
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE).size == 2 }
        compose.onNodeWithTag(ChatTags.INPUT).performTextInput("Thank you.")
        compose.onNodeWithTag(ChatTags.SEND).performClick()

        awaitTag(ChatTags.MESSAGE_SENDING)
        assertEquals(listOf("Good morning.", "Much better, thank you.", "Thank you."), texts().reversed())
        assertEquals(listOf("Today"), dayTexts())
    }

    @Test
    fun thePatientsOwnMessageBringsTheListDownAlsoWhenTheyHadScrolledUp() {
        server.messages(*(1L..30L).map { message(it) }.toTypedArray())
        server.accepts(31, delayMillis = 800)
        show()
        compose.waitUntil(10_000) { "Message 30" in texts() }
        compose.onNodeWithTag(ChatTags.MESSAGES).performScrollToIndex(30)
        compose.waitUntil(10_000) { "Message 1" in texts() }
        compose.onNodeWithTag(ChatTags.INPUT).performTextInput("Thank you.")
        compose.onNodeWithTag(ChatTags.SEND).performClick()

        awaitTag(ChatTags.MESSAGE_SENDING)
        compose.waitForIdle()
        val list = nodes(ChatTags.MESSAGES).single().boundsInRoot
        val sent = nodes(ChatTags.MESSAGE_TEXT).single { it.config.getOrNull(SemanticsProperties.Text)!!.single().text == "Thank you." }.boundsInRoot
        assertTrue("the own message is in view: $sent in $list", sent.top >= list.top && sent.bottom <= list.bottom && sent.height > 0)
    }

    private fun assertWrapsInsideItsBubble(body: String) {
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE_TEXT).any { it.config.getOrNull(SemanticsProperties.Text)!!.single().text == body } }
        val list = nodes(ChatTags.MESSAGES).single().boundsInRoot
        val bubble = compose.onAllNodesWithTag(ChatTags.MESSAGE).fetchSemanticsNodes()
            .single { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.single().endsWith(body) }.boundsInRoot
        val text = nodes(ChatTags.MESSAGE_TEXT).single { it.config.getOrNull(SemanticsProperties.Text)!!.single().text == body }.boundsInRoot
        assertTrue("the bubble stays inside the list: $bubble in $list", bubble.left >= list.left && bubble.right <= list.right)
        assertTrue("the text stays inside its bubble: $text in $bubble", text.left >= bubble.left && text.right <= bubble.right)
        assertTrue("the text wraps over several lines: $text", text.height > text.width / 2)
    }

    @Test
    // Text is measured for real only in native graphics.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anUnbrokenLongWordWrapsInsideItsBubble() {
        val word = "Pneumonoultramicroscopicsilicovolcanoconiosis".repeat(4)
        server.messages(message(1, body = word))
        show()
        assertWrapsInsideItsBubble(word)
    }

    @Test
    // Text is measured for real only in native graphics.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLongTextWrapsInsideItsBubble() {
        val text = "Please take the tablets with a glass of water after breakfast. ".repeat(4).trim()
        server.messages(message(1, ChatSender.PATIENT, body = text))
        show()
        assertWrapsInsideItsBubble(text)
    }

    private fun texts(): List<String> = nodes(ChatTags.MESSAGE_TEXT).map { it.config.getOrNull(SemanticsProperties.Text)!!.single().text }

    @Test
    fun aConversationWithoutMessagesSaysSo() {
        server.answer(MESSAGES_ROUTE, "[]")
        show()
        awaitTag("rx_chat_state_empty")
        assertEquals("No messages yet. Write to your doctor here.", text(ChatTags.EMPTY))
        assertTrue(exists(ChatTags.INPUT))
    }

    @Test
    fun aSentMessageShowsAtOnceAndThenItsTime() {
        show()
        awaitTag("rx_chat_state_ready")
        server.accepts(3, delayMillis = 800)
        compose.onNodeWithTag(ChatTags.SEND).assertIsNotEnabled()
        compose.onNodeWithTag(ChatTags.INPUT).performTextInput("  Thank you.  ")
        compose.onNodeWithTag(ChatTags.SEND).assertIsEnabled().performClick()

        awaitTag(ChatTags.MESSAGE_SENDING)
        assertEquals("Sending…", text(ChatTags.MESSAGE_SENDING))
        assertEquals("the field is empty again", "", nodes(ChatTags.INPUT).single().config.getOrNull(SemanticsProperties.EditableText)!!.text)
        compose.waitUntil(10_000) { !exists(ChatTags.MESSAGE_SENDING) && nodes(ChatTags.MESSAGE).size == 3 }
        compose.waitUntil(10_000) { events.contains(RxChatEvent.MessageSent) }
        assertTrue(server.requests.single { it.route == SEND_ROUTE }.body.contains("\"body\":\"Thank you.\""))
    }

    @Test
    fun aMessageThatWasNotSentOffersToSendItAgain() {
        show()
        awaitTag("rx_chat_state_ready")
        server.answer(SEND_ROUTE, "<html>Bad Gateway</html>", status = 502)
        compose.onNodeWithTag(ChatTags.INPUT).performTextInput("Thank you.")
        compose.onNodeWithTag(ChatTags.SEND).performClick()

        awaitTag(ChatTags.SEND_AGAIN)
        assertEquals("Not sent", text(ChatTags.MESSAGE_FAILED))
        assertTrue("the new message is in view", nodes(ChatTags.SEND_AGAIN).single().boundsInRoot.height > 0)
        compose.waitUntil(10_000) { events.any { it is RxChatEvent.SendFailed } }
        assertEquals(RxError.Server::class, (events.single { it is RxChatEvent.SendFailed } as RxChatEvent.SendFailed).error::class)
        assertTrue(descriptions().any { it.startsWith("You, Not sent: Thank you.") })

        server.accepts(3)
        compose.onNodeWithTag(ChatTags.SEND_AGAIN, useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) { !exists(ChatTags.SEND_AGAIN) && events.contains(RxChatEvent.MessageSent) }
        val sends = server.requests.filter { it.route == SEND_ROUTE }.map { it.body }
        assertEquals("one message, sent again as it was", 1, sends.toSet().size)
    }

    @Test
    fun aTextThatIsTooLongCannotBeSent() {
        show()
        awaitTag("rx_chat_state_ready")
        compose.onNodeWithTag(ChatTags.INPUT).performTextReplacement("x".repeat(8193))
        compose.onNodeWithTag(ChatTags.SEND).assertIsNotEnabled()
        assertEquals("This message is too long to send.", text(ChatTags.TOO_LONG))
        compose.onNodeWithTag(ChatTags.INPUT).performTextReplacement("x".repeat(8192))
        compose.onNodeWithTag(ChatTags.SEND).assertIsEnabled()
        assertFalse(exists(ChatTags.TOO_LONG))
    }

    @Test
    fun deletedMessagesAndMessagesWithoutTextShowTheirPlaceholders() {
        server.messages(message(1, deleted = true), message(2, body = ""))
        show()
        awaitTag("rx_chat_state_ready")
        assertEquals("This message was deleted.", text(ChatTags.MESSAGE_DELETED))
        assertEquals("This message cannot be shown.", text(ChatTags.MESSAGE_UNAVAILABLE))
        assertTrue(descriptions().any { it.startsWith("Your doctor, ") && it.endsWith(": This message was deleted.") })
    }

    @Test
    fun aMessageFromASenderThisVersionDoesNotNameShowsApartWithItsLabelAndWithoutNamingTheDoctor() {
        val assistant = message(2, body = "Your appointment is confirmed.").toServerJson().replace("\"sender_type\":\"DOCTOR\"", "\"sender_type\":\"ASSISTANT\"")
        server.answer(
            MESSAGES_ROUTE,
            "[${message(1, body = "Good morning.").toServerJson()},$assistant,${message(3, ChatSender.PATIENT, body = "Thank you.").toServerJson()}]",
        )
        show()
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE).size == 3 }
        val bubbles = compose.onAllNodesWithTag(ChatTags.MESSAGE).fetchSemanticsNodes()
        fun bubble(prefix: String) = bubbles.single { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.single().startsWith(prefix) }.boundsInRoot
        val doctor = bubble("Your doctor, 9:01")
        val other = bubble("Message, 9:02")
        val own = bubble("You, 9:03")
        val list = nodes(ChatTags.MESSAGES).single().boundsInRoot
        assertEquals(1, descriptions().count { it.startsWith("Your doctor") })
        assertTrue("apart from both sides, in the middle: $other in $list", other.left > doctor.left && other.right < own.right && kotlin.math.abs((other.left - list.left) - (list.right - other.right)) < 2f)
        val label = nodes(ChatTags.MESSAGE_SENDER).single()
        assertEquals("its label shows", "Message", label.config.getOrNull(SemanticsProperties.Text)!!.single().text)
        assertTrue("inside its bubble", label.boundsInRoot.top >= other.top && label.boundsInRoot.bottom <= other.bottom)
        assertEquals(listOf("Good morning.", "Your appointment is confirmed.", "Thank you."), texts().reversed())
    }

    @Test
    fun aMessageThatIsNotTextShowsThatItCannotBeShown() {
        val image = message(1, body = "https://files.example.com/photo.jpg").toServerJson().replace("\"message_type\":\"TEXT\"", "\"message_type\":\"IMAGE\"")
        server.answer(MESSAGES_ROUTE, "[$image,${message(2, body = "Good morning.").toServerJson()}]")
        show()
        compose.waitUntil(10_000) { nodes(ChatTags.MESSAGE).size == 2 }
        assertEquals("This message cannot be shown.", text(ChatTags.MESSAGE_UNAVAILABLE))
        assertEquals(listOf("Good morning."), texts())
    }

    @Test
    fun theDoctorTypingShowsInAPoliteLiveRegion() {
        server.answer(TYPING_STATUS_ROUTE, """{"typing":true,"poll_interval_ms":1500}""")
        show()
        awaitTag(ChatTags.TYPING)
        assertEquals("Your doctor is typing…", text(ChatTags.TYPING))
        val region = compose.onNodeWithTag(ChatTags.TYPING, useUnmergedTree = true).fetchSemanticsNode().parent!!
        assertEquals(LiveRegionMode.Polite, region.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test
    fun typingTellsTheDoctorAndReadingMarksTheNewestMessage() {
        show()
        awaitTag("rx_chat_state_ready")
        compose.waitUntil(10_000) { server.count(READ_ROUTE) == 1 }
        assertEquals("{\"up_to_sequence\":2}", server.requests.single { it.route == READ_ROUTE }.body)
        compose.onNodeWithTag(ChatTags.INPUT).performTextInput("T")
        compose.onNodeWithTag(ChatTags.INPUT).performTextInput("h")
        compose.waitUntil(10_000) { server.count(TYPING_ROUTE) == 1 }
        Thread.sleep(300)
        assertEquals("typing is throttled", 1, server.count(TYPING_ROUTE))
    }

    @Test
    fun aMessageBelowTheFoldIsNotMarkedRead() {
        server.messages(*(1L..30L).map { message(it) }.toTypedArray())
        show()
        compose.waitUntil(10_000) { server.requests.any { it.route == READ_ROUTE && it.body.contains("\"up_to_sequence\":30") } }
        // The list runs from the bottom up: the oldest message has the highest index.
        compose.onNodeWithTag(ChatTags.MESSAGES).performScrollToIndex(30)
        compose.waitUntil(10_000) { "Message 1" in texts() }
        server.answer(MESSAGES_ROUTE) { request ->
            val body = if (request.url.queryParameter("after_sequence") == "30") "[" + message(31).toServerJson() + "]" else "[]"
            MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body(body).build()
        }
        compose.waitUntil(10_000) { server.requests.any { it.query == "after_sequence=31&limit=100" } }
        compose.waitForIdle()
        Thread.sleep(300)
        assertFalse("the new message waits below", "Message 31" in texts())
        assertFalse(
            "a message the list has not reached is not marked",
            server.requests.any { it.route == READ_ROUTE && it.body.contains("\"up_to_sequence\":31") },
        )
    }

    @Test
    fun aStoppedScreenDoesNotMarkRead() {
        show()
        compose.waitUntil(10_000) { server.count(READ_ROUTE) == 1 }
        assertEquals("{\"up_to_sequence\":2}", server.requests.single { it.route == READ_ROUTE }.body)
        // Stopped behind another screen of this app. The client's foreground flow stays true, so
        // the conversation keeps being read; the screen itself is not resumed.
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        server.answer(MESSAGES_ROUTE) { request ->
            val body = if (request.url.queryParameter("after_sequence") == "2") "[" + message(3).toServerJson() + "]" else "[]"
            MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body(body).build()
        }
        compose.waitUntil(10_000) { server.requests.any { it.query == "after_sequence=3&limit=100" } }
        Thread.sleep(300)
        assertEquals(1, server.count(READ_ROUTE))
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitUntil(10_000) { server.count(READ_ROUTE) == 2 }
        assertEquals("{\"up_to_sequence\":3}", server.requests.last { it.route == READ_ROUTE }.body)
    }

    @Test
    fun aFailedMarkReadIsRetried() {
        val reads = AtomicInteger()
        server.answer(READ_ROUTE) { _ ->
            val attempt = reads.incrementAndGet()
            if (attempt == 1) {
                MockResponse.Builder().code(503).setHeader("Content-Type", "text/html").body("<html>unavailable</html>").build()
            } else {
                MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body("""{"ok":true}""").build()
            }
        }
        show()
        compose.waitUntil(10_000) { server.count(READ_ROUTE) >= 2 }
        val bodies = server.requests.filter { it.route == READ_ROUTE }.map { it.body }
        assertEquals(listOf("""{"up_to_sequence":2}""", """{"up_to_sequence":2}"""), bodies.take(2))
    }

    @Test
    fun withoutChatForTheOrganisationTheChatIsNotAvailable() {
        server.answer(MESSAGES_ROUTE, """{"error":"Feature not available in your plan","feature":"chat"}""", status = 403)
        show()
        awaitTag("rx_chat_state_unavailable")
        assertEquals("This chat is not available", text(ChatTags.STATUS))
        assertFalse("nothing to try again", exists(ChatTags.TRY_AGAIN))
        compose.waitUntil(10_000) { events.isNotEmpty() }
        val failed = events.single() as RxChatEvent.Failed
        assertEquals("chat", (failed.error as RxError.FeatureUnavailable).feature)
    }

    @Test
    fun refusedAccessOffersToTryAgainWhichAsksTheProviderAgain() {
        server.answer(REDEEM_ROUTE, """{"error":"Invalid token"}""", status = 400)
        show()
        awaitTag("rx_chat_state_unauthorized")
        assertEquals("Your access to this chat has ended", text(ChatTags.STATUS))
        assertEquals("the headline is announced", LiveRegionMode.Polite, nodes(ChatTags.STATUS).single().config.getOrNull(SemanticsProperties.LiveRegion))
        compose.waitUntil(10_000) { events.any { it is RxChatEvent.Failed } }
        assertEquals(2, server.invitesHandedOut())

        server.answer(REDEEM_ROUTE, """{"session_token":"$SESSION_TOKEN","conversation_uid":"$CONVERSATION"}""")
        compose.onNodeWithTag(ChatTags.TRY_AGAIN).performClick()
        awaitTag("rx_chat_state_ready")
        assertEquals(3, server.invitesHandedOut())
        assertEquals("reported once", 1, events.count { it is RxChatEvent.Failed })
    }

    @Test
    fun offlineItSaysSoAndLoadsByItselfOnceTheConnectionIsBack() {
        server.disconnect(MESSAGES_ROUTE)
        show()
        awaitTag("rx_chat_state_offline")
        assertEquals("You are offline", text(ChatTags.STATUS))
        assertTrue(exists(ChatTags.TRY_AGAIN))
        assertTrue("offline is not a failure", events.none { it is RxChatEvent.Failed })

        server.messages(message(1))
        awaitTag("rx_chat_state_ready")
    }

    @Test
    fun aScreenThatComesBackWithItsSavedStateHearsNothingFromTheTimeItWasGone() {
        // As navigation brings a screen back: its saved state, and so its view model, come back.
        var visible by mutableStateOf(true)
        val client = server.client(foreground = foreground)
        compose.setContent {
            val saved = rememberSaveableStateHolder()
            if (visible) {
                saved.SaveableStateProvider("chat") {
                    ChatView(rx, CONVERSATION, onEvent = { events += it }, client = client, zone = BERLIN, today = { MESSAGE_DAY })
                }
            }
        }
        awaitTag("rx_chat_state_ready")
        server.accepts(3, delayMillis = 1_000)
        compose.onNodeWithTag(ChatTags.INPUT).performTextInput("Thank you.")
        compose.onNodeWithTag(ChatTags.SEND).performClick()
        awaitTag(ChatTags.MESSAGE_SENDING)

        visible = false
        compose.waitForIdle()
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            client.pendingMessages(CONVERSATION).isEmpty()
        }
        visible = true
        awaitTag("rx_chat_state_ready")
        compose.waitForIdle()
        assertEquals("the send's event does not wait for its return, and Opened does not come again", listOf(RxChatEvent.Opened), events.toList())
    }

    @Test
    fun openedIsReportedOnceAlsoAfterAFailureAndTryAgain() {
        show()
        awaitTag("rx_chat_state_ready")
        compose.waitUntil(10_000) { events.contains(RxChatEvent.Opened) }
        // The session is refused, and so are both invites.
        server.answer(MESSAGES_ROUTE, """{"code":"invalid_token","description":"Invalid chat session token"}""", status = 401)
        server.answer(REDEEM_ROUTE, """{"error":"Invalid token"}""", status = 400)
        awaitTag("rx_chat_state_unauthorized")
        server.answer(REDEEM_ROUTE, """{"session_token":"$SESSION_TOKEN","conversation_uid":"$CONVERSATION"}""")
        server.messages(message(1, body = "Good morning."))
        compose.onNodeWithTag(ChatTags.TRY_AGAIN).performClick()
        awaitTag("rx_chat_state_ready")
        compose.waitForIdle()
        assertEquals(listOf(RxChatEvent.Opened::class, RxChatEvent.Failed::class), events.map { it::class })
    }

    @Test
    fun typingTellsTheDoctorOnlyForText() {
        show()
        awaitTag("rx_chat_state_ready")
        // White space as the API counts it, U+0085 included.
        compose.onNodeWithTag(ChatTags.INPUT).performTextInput(" \u0085\u00A0\n")
        compose.waitForIdle()
        Thread.sleep(300)
        assertEquals(0, server.count(TYPING_ROUTE))
        compose.onNodeWithTag(ChatTags.INPUT).performTextInput("I")
        compose.waitUntil(10_000) { server.count(TYPING_ROUTE) == 1 }
    }

    @Test
    fun aChatThatCouldNotBeLoadedTriesAgainByItself() {
        val asked = AtomicInteger()
        val provider: suspend (String) -> String = {
            if (asked.incrementAndGet() <= 2) throw IOException("The app's backend did not answer") else "invite-%04d".format(asked.get())
        }
        show(server.client(timings = FAST.copy(poll = 300.milliseconds), foreground = foreground, provider = provider))
        awaitTag("rx_chat_state_load_failed")
        assertEquals("Try again in a moment.", text(ChatTags.STATUS_DETAIL))
        awaitTag("rx_chat_state_ready")
        assertEquals(3, asked.get())
        assertEquals("reported once while it tries again", listOf(RxChatEvent.Failed::class, RxChatEvent.Opened::class), events.map { it::class })
    }

    @Test
    fun aFirstReadThatFailsOnTheServersSideIsReportedOnceWhileItReadsAgainByItself() {
        server.answer(MESSAGES_ROUTE, "<html>Service Unavailable</html>", status = 503)
        show()
        awaitTag("rx_chat_state_load_failed")
        val before = server.count(MESSAGES_ROUTE)
        compose.waitUntil(10_000) { server.count(MESSAGES_ROUTE) >= before + 3 }
        server.messages(message(1))
        awaitTag("rx_chat_state_ready")
        compose.waitUntil(10_000) { events.contains(RxChatEvent.Opened) }
        assertEquals(listOf(RxChatEvent.Failed::class, RxChatEvent.Opened::class), events.map { it::class })
        assertEquals(503, ((events.first() as RxChatEvent.Failed).error as RxError.Server).status)
    }

    @Test
    fun whileItTriesAgainByItselfTheScreenKeepsSayingItCouldNotBeLoaded() {
        val asked = AtomicInteger()
        val provider: suspend (String) -> String = {
            asked.incrementAndGet()
            delay(300)
            throw IOException("The app's backend did not answer")
        }
        show(server.client(foreground = foreground, provider = provider))
        awaitTag("rx_chat_state_load_failed")
        var sawLoading = false
        compose.waitUntil(10_000) {
            sawLoading = sawLoading || exists("rx_chat_state_loading")
            asked.get() >= 3
        }
        assertFalse("no \"Loading…\" while it tries again", sawLoading)
        assertEquals(1, events.count { it is RxChatEvent.Failed })
    }

    /**
     * Watches the screen for [millis] after it says the chat could not be loaded: the times of the
     * tries [tries] gives, and whether the conversation showed again in between.
     */
    private fun watchTheRestarts(millis: Long, tries: () -> List<Long>): Pair<List<Long>, Boolean> {
        awaitTag("rx_chat_state_load_failed")
        val until = System.nanoTime() + millis * 1_000_000
        var sawTheConversation = false
        compose.waitUntil(millis + 5_000) {
            sawTheConversation = sawTheConversation || exists("rx_chat_state_ready")
            System.nanoTime() >= until
        }
        return tries() to sawTheConversation
    }

    /**
     * Each wait between two tries is at least the screen's, which doubles: 0.3, 0.6, 1.2, 2.4 s on the
     * test's shorter interval, as 4, 8, 16, 32 s in the app. The time the machine takes only adds to a
     * wait, so a busy machine cannot fail this, and a wait that does not double does.
     */
    private fun assertTheWaitsDouble(tries: List<Long>) {
        val waits = tries.zipWithNext { a, b -> (b - a) / 1_000_000 }
        assertTrue("several tries: $waits", waits.size >= 3)
        waits.forEachIndexed { index, wait ->
            val least = RESTART_MILLIS shl index
            assertTrue("wait ${index + 1} is at least $least ms: $waits", wait >= least - TIMER_SLACK_MILLIS)
        }
    }

    @Test
    fun afterTheConversationShowedAnAnswerItCannotReadIsTriedAgainLessAndLessOftenAndReportedOnce() {
        show(server.client(timings = FAST.copy(poll = RESTART_MILLIS.milliseconds), foreground = foreground))
        awaitTag("rx_chat_state_ready")
        compose.waitUntil(10_000) { events.contains(RxChatEvent.Opened) }
        val since = System.nanoTime()
        server.answer(MESSAGES_ROUTE, """{"unexpected":true}""")
        val (reads, showed) = watchTheRestarts(6_000) { server.requests.filter { it.route == MESSAGES_ROUTE && it.at > since }.map { it.at } }
        assertFalse("the conversation does not flash up between the tries", showed)
        // 0, 0.3, 0.9, 2.1, 4.5 s: five reads, not one every few hundred milliseconds.
        assertTrue("reads in 6 s: ${reads.size}", reads.size in 4..6)
        assertTheWaitsDouble(reads)
        assertEquals(listOf(RxChatEvent.Opened::class, RxChatEvent.Failed::class), events.map { it::class })
    }

    @Test
    fun afterTheConversationShowedARefusedSessionWithAFailingProviderIsTriedAgainLessAndLessOftenAndReportedOnce() {
        val failing = AtomicBoolean(false)
        val calls = CopyOnWriteArrayList<Long>()
        val asked = AtomicInteger()
        val provider: suspend (String) -> String = {
            asked.incrementAndGet()
            if (failing.get()) {
                calls += System.nanoTime()
                throw IOException("The app's backend did not answer")
            }
            "invite-%04d".format(asked.get())
        }
        show(server.client(timings = FAST.copy(poll = RESTART_MILLIS.milliseconds), foreground = foreground, provider = provider))
        awaitTag("rx_chat_state_ready")
        compose.waitUntil(10_000) { events.contains(RxChatEvent.Opened) }
        failing.set(true)
        server.answer(MESSAGES_ROUTE, """{"code":"invalid_token","description":"Invalid chat session token"}""", status = 401)
        val (tries, showed) = watchTheRestarts(6_000) { calls.toList() }
        assertFalse("the conversation does not flash up between the tries", showed)
        assertTrue("provider calls in 6 s: ${tries.size}", tries.size in 4..6)
        assertTheWaitsDouble(tries)
        assertEquals(listOf(RxChatEvent.Opened::class, RxChatEvent.Failed::class), events.map { it::class })
        assertTrue((events.last() as RxChatEvent.Failed).error is RxError.TokenProvider)
    }

    @Test
    fun aRestartWhoseReadFailsForAMomentIsNoReadThatWorkedSoTheNextEndIsNotReportedAgainAndWaitsLonger() {
        show(server.client(timings = FAST.copy(poll = RESTART_MILLIS.milliseconds), foreground = foreground))
        awaitTag("rx_chat_state_ready")
        compose.waitUntil(10_000) { events.contains(RxChatEvent.Opened) }
        val reads = CopyOnWriteArrayList<Long>()
        // The reads end on an answer the SDK cannot read; the restart's read fails with an error that
        // passes (a 500, which the HTTP stack does not repeat), so the kept conversation shows with the
        // notice; the next read ends them again, and so on.
        server.answer(MESSAGES_ROUTE) {
            reads += System.nanoTime() / 1_000_000
            if (reads.size == 2) {
                MockResponse.Builder().code(500).setHeader("Content-Type", "text/html").body("<html>Internal Server Error</html>").build()
            }
            else {
                MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body("""{"unexpected":true}""").build()
            }
        }
        awaitTag("rx_chat_state_load_failed")
        var sawTheNotice = false
        compose.waitUntil(10_000) {
            sawTheNotice = sawTheNotice || exists(ChatTags.RECONNECTING)
            reads.size >= 5
        }
        compose.waitUntil(10_000) { exists("rx_chat_state_load_failed") }
        val at = reads.toList()
        // 0: the reads end; 0.3 s: the restart reads, 500; 0.6 s: the reads end again; 1.2 s: the
        // second restart, which waits twice as long as the first because no read worked in between.
        val firstRestart = at[1] - at[0]
        val secondRestart = at[3] - at[2]
        assertTrue("the restart's read showed the kept conversation with the notice", sawTheNotice)
        assertTrue("the first restart waits at least $RESTART_MILLIS ms: $firstRestart ms", firstRestart >= RESTART_MILLIS - TIMER_SLACK_MILLIS)
        assertTrue(
            "the second restart waits at least twice as long, ${2 * RESTART_MILLIS} ms: $firstRestart ms, then $secondRestart ms",
            secondRestart >= 2 * RESTART_MILLIS - TIMER_SLACK_MILLIS,
        )
        assertEquals(listOf(RxChatEvent.Opened::class, RxChatEvent.Failed::class), events.map { it::class })
    }

    @Test
    fun backInTheForegroundAChatThatCouldNotBeLoadedTriesAgainAtOnce() {
        val asked = AtomicInteger()
        val provider: suspend (String) -> String = {
            if (asked.incrementAndGet() <= 1) throw IOException("The app's backend did not answer") else "invite-%04d".format(asked.get())
        }
        show(server.client(timings = FAST.copy(poll = 60.seconds), foreground = foreground, provider = provider))
        awaitTag("rx_chat_state_load_failed")
        foreground.value = false
        compose.waitForIdle()
        Thread.sleep(300)
        compose.waitForIdle()
        assertEquals("nothing in the background", 1, asked.get())
        foreground.value = true
        awaitTag("rx_chat_state_ready")
        assertEquals(2, asked.get())
    }

    @Test
    fun refusedAccessAndAChatThatIsNotAvailableDoNotTryAgainByThemselves() {
        server.answer(REDEEM_ROUTE, """{"error":"Invalid token"}""", status = 400)
        show()
        awaitTag("rx_chat_state_unauthorized")
        // A chat that could not be loaded would have started over a few times by now (every 100 to 800 ms).
        Thread.sleep(1_500)
        compose.waitForIdle()
        assertEquals(2, server.invitesHandedOut())
        assertTrue(exists("rx_chat_state_unauthorized"))
    }

    @Test
    fun aSendGoesOnWhenThePatientLeavesTheScreenAndNothingIsReportedAfterwards() {
        var visible by mutableStateOf(true)
        val client = server.client(foreground = foreground)
        compose.setContent {
            if (visible) {
                ChatView(rx, CONVERSATION, onEvent = { events += it }, client = client, zone = BERLIN, today = { MESSAGE_DAY })
            }
        }
        awaitTag("rx_chat_state_ready")
        server.accepts(3, delayMillis = 1_000)
        compose.onNodeWithTag(ChatTags.INPUT).performTextInput("Thank you.")
        compose.onNodeWithTag(ChatTags.SEND).performClick()
        awaitTag(ChatTags.MESSAGE_SENDING)

        visible = false
        compose.waitForIdle()
        assertFalse(exists(ChatTags.INPUT))
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            client.pendingMessages(CONVERSATION).isEmpty()
        }
        Thread.sleep(200)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the send went on", 1, server.count(SEND_ROUTE))
        assertEquals("and reported nothing once the screen was gone", listOf(RxChatEvent.Opened), events.toList())
    }

    @Test
    fun aReadThatFailsWhileTheConversationShowsIsANotice() {
        show()
        awaitTag("rx_chat_state_ready")
        server.answer(MESSAGES_ROUTE, "<html>Service Unavailable</html>", status = 503)
        awaitTag(ChatTags.RECONNECTING)
        assertEquals("Connection problem. Trying again…", text(ChatTags.RECONNECTING))
        assertTrue("the conversation stays", exists("rx_chat_state_ready"))
        server.messages(message(1), message(2, ChatSender.PATIENT))
        compose.waitUntil(10_000) { !exists(ChatTags.RECONNECTING) }
    }

    @Test
    fun aTagTheAppSetsDoesNotReplaceTheStateTag() {
        show(modifier = Modifier.testTag("host_chat"))
        awaitTag("rx_chat_state_ready")
        assertTrue(exists("host_chat"))
        assertTrue(exists(ChatTags.LOGO))
        assertTrue(exists(ChatTags.TITLE))
        assertTrue(exists(ChatTags.MESSAGES))
    }
}

/** The chat screen across an activity's recreation, as on a rotation. */
@RunWith(RobolectricTestRunner::class)
class ChatRecreationTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = RuntimeEnvironment.getApplication()
    private val server = ChatServer()
    private val events = CopyOnWriteArrayList<RxChatEvent>()
    private val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom("https://api.example.com")))

    @Before
    fun startServer() {
        server.start()
        server.messages(message(1))
        server.answer(TYPING_ROUTE, """{"ok":true}""")
        server.answer(TYPING_STATUS_ROUTE, """{"typing":false,"poll_interval_ms":5000}""")
        server.answer(READ_ROUTE, """{"ok":true}""")
    }

    @After
    fun stopServer() {
        server.close()
    }

    private fun exists(tag: String): Boolean = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun awaitTag(tag: String) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            exists(tag)
        }
    }

    /**
     * Shows the chat, recreates the activity after [before], runs [between] while no screen
     * shows, shows it again and runs [after].
     */
    private fun acrossARecreation(client: ChatClient = server.client(), before: () -> Unit, between: () -> Unit = {}, after: () -> Unit) {
        fun ComponentActivity.showChat() = setContent {
            ChatView(rx, CONVERSATION, onEvent = { events += it }, client = client, zone = BERLIN, today = { MESSAGE_DAY })
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.showChat() }
            before()
            scenario.recreate()
            between()
            scenario.onActivity { it.showChat() }
            after()
        }
    }

    private fun settle() {
        Thread.sleep(500)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    @Test
    fun aRotationKeepsTheDraft() {
        acrossARecreation(
            before = {
                awaitTag(ChatTags.INPUT)
                compose.onNodeWithTag(ChatTags.INPUT).performTextInput("Half a sentence")
            },
            after = {
                awaitTag(ChatTags.INPUT)
                val text = compose.onNodeWithTag(ChatTags.INPUT).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)!!.text
                assertEquals("Half a sentence", text)
            },
        )
    }

    @Test
    fun aRotationDoesNotReportOpenedAgain() {
        acrossARecreation(
            before = {
                awaitTag("rx_chat_state_ready")
                compose.waitUntil(10_000) { events.isNotEmpty() }
            },
            after = {
                awaitTag("rx_chat_state_ready")
                settle()
                assertEquals(listOf(RxChatEvent.Opened), events.toList())
            },
        )
    }

    @Test
    fun aRotationOfARefusedChatNeitherAsksTheProviderAgainNorReportsItAgain() {
        server.answer(REDEEM_ROUTE, """{"error":"Invalid token"}""", status = 400)
        acrossARecreation(
            before = {
                awaitTag("rx_chat_state_unauthorized")
                compose.waitUntil(10_000) { events.isNotEmpty() }
                assertEquals(2, server.invitesHandedOut())
            },
            after = {
                awaitTag("rx_chat_state_unauthorized")
                settle()
                assertEquals("the provider is not asked again", 2, server.invitesHandedOut())
                assertEquals(listOf(RxChatEvent.Failed::class), events.map { it::class })
            },
        )
    }

    @Test
    fun aSendThatEndsWhileTheActivityIsRecreatedIsReportedOnce() {
        server.accepts(2, delayMillis = 1_500)
        val client = server.client()
        acrossARecreation(
            client = client,
            before = {
                awaitTag("rx_chat_state_ready")
                compose.onNodeWithTag(ChatTags.INPUT).performTextInput("Thank you.")
                compose.onNodeWithTag(ChatTags.SEND).performClick()
                awaitTag(ChatTags.MESSAGE_SENDING)
            },
            // The send's answer lands on the main thread while no screen shows.
            between = {
                compose.waitUntil(10_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    client.pendingMessages(CONVERSATION).isEmpty()
                }
            },
            after = {
                compose.waitUntil(10_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    events.contains(RxChatEvent.MessageSent)
                }
                settle()
                assertEquals(listOf(RxChatEvent.Opened, RxChatEvent.MessageSent), events.toList())
            },
        )
    }
}
