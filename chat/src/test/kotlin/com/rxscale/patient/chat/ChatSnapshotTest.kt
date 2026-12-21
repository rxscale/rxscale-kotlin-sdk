package com.rxscale.patient.chat

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.rxscale.patient.core.RxColors
import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxLogo
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleConfiguration
import com.rxscale.patient.core.RxTheme
import com.rxscale.patient.ui.RxScaleTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.time.Instant

/**
 * Screenshots of the chat screen in each state, light and dark. `./gradlew test` compares them with
 * the images in `src/test/snapshots`; `./gradlew :chat:recordRoborazziDebug` records new ones.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp-xhdpi")
class ChatSnapshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val theme = RxTheme(
        colors = RxColors(primary = 0xFF0B5FFF.toInt()),
        logo = RxLogo(android.R.drawable.star_big_on, contentDescription = "Example Health"),
    )

    private fun at(time: String, sequence: Long, sender: ChatSender, body: String, deleted: Boolean = false): ChatMessage =
        message(sequence, sender, body, deleted).copy(createdAt = Instant.parse(time))

    /** Both sides over two days, a deleted message, and a message that was not sent. */
    private val conversation = listOf(
        at("2027-01-14T15:30:00Z", 1, ChatSender.DOCTOR, "Good afternoon. How are you feeling today?"),
        at("2027-01-14T15:42:00Z", 2, ChatSender.PATIENT, "Much better, thank you."),
        at("2027-01-14T15:45:00Z", 3, ChatSender.DOCTOR, "", deleted = true),
        at("2027-01-15T08:01:00Z", 4, ChatSender.DOCTOR, "Good to hear. Let me know if anything changes."),
        at("2027-01-15T08:05:00Z", 5, ChatSender.PATIENT, "Thank you, see you tomorrow.")
            .copy(uid = null, sequenceNumber = null, clientMessageUuid = "00000000-0000-4000-8000-000000000001", delivery = ChatDelivery.FAILED),
    )

    private fun capture(snapshot: ChatSnapshot?, dark: Boolean, typing: Boolean = false) {
        val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom("https://api.example.com"), theme = theme))
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                RxScaleTheme(rx) {
                    ChatScreen(chatScreenState(snapshot, typing), draft = "", actions = ChatActions(), zone = BERLIN, today = MESSAGE_DAY)
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(roborazziOptions = OPTIONS)
    }

    /** A message from someone this SDK version does not name, between the doctor's and the patient's. */
    private val withSomeoneElse = listOf(
        at("2027-01-15T08:01:00Z", 1, ChatSender.DOCTOR, "Good morning."),
        at("2027-01-15T08:02:00Z", 2, ChatSender.OTHER, "Your appointment on 20 January at 10:00 is confirmed."),
        at("2027-01-15T08:03:00Z", 3, ChatSender.PATIENT, "Thank you."),
    )

    private val offline = ChatSnapshot(messages = null, readError = RxError.Network(IOException("offline")))
    private val loadFailed = ChatSnapshot(messages = null, failure = RxError.TokenProvider(IOException("backend")))
    private val unavailable = ChatSnapshot(messages = null, failure = RxError.FeatureUnavailable("chat"))
    private val unauthorized = ChatSnapshot(messages = null, failure = RxError.Unauthorized(null))

    @Test
    fun loading() = capture(null, dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun loadingDark() = capture(null, dark = true)

    @Test
    fun conversation() = capture(ChatSnapshot(conversation), dark = false, typing = true)

    @Test
    @Config(qualifiers = "+night")
    fun conversationDark() = capture(ChatSnapshot(conversation), dark = true, typing = true)

    @Test
    fun conversationWithSomeoneElse() = capture(ChatSnapshot(withSomeoneElse), dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun conversationWithSomeoneElseDark() = capture(ChatSnapshot(withSomeoneElse), dark = true)

    @Test
    fun empty() = capture(ChatSnapshot(emptyList()), dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun emptyDark() = capture(ChatSnapshot(emptyList()), dark = true)

    @Test
    fun offline() = capture(offline, dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun offlineDark() = capture(offline, dark = true)

    @Test
    fun loadFailed() = capture(loadFailed, dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun loadFailedDark() = capture(loadFailed, dark = true)

    @Test
    fun unavailable() = capture(unavailable, dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun unavailableDark() = capture(unavailable, dark = true)

    @Test
    fun unauthorized() = capture(unauthorized, dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun unauthorizedDark() = capture(unauthorized, dark = true)

    private companion object {
        /** Tolerates anti-aliasing differences between machines; a changed colour or layout still fails. */
        val OPTIONS = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001F))
    }
}
