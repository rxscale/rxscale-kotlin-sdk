package com.rxscale.patient.video.waitingroom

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

/**
 * Screenshots of the waiting-room screen in each state, light and dark. `./gradlew test` compares
 * them with the images in `src/test/snapshots`; `./gradlew :video:recordRoborazziDebug` records
 * new ones.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp-xhdpi")
class WaitingRoomSnapshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val theme = RxTheme(
        colors = RxColors(primary = 0xFF0B5FFF.toInt()),
        logo = RxLogo(android.R.drawable.star_big_on, contentDescription = "Example Health"),
    )
    private val third = WaitingRoomStatus.Waiting(position = 3, estimatedWaitMinutes = 30, doctorsOnline = 2)

    private fun capture(state: WaitingRoomState, dark: Boolean, phone: PhoneUi = PhoneUi.Hidden, visitReason: String? = "Medication review") {
        val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom("https://api.example.com"), theme = theme))
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                RxScaleTheme(rx) {
                    WaitingRoomScreen(state, visitReason, phone, phoneInput = "", actions = WaitingRoomActions())
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(roborazziOptions = OPTIONS)
    }

    private val inQueue = WaitingRoomState().received(third)
    private val backFromTheBackground = inQueue.backgrounded(elapsed = 1_000).foregrounded(elapsed = 2_000).readFailed()

    @Test
    fun checking() = capture(WaitingRoomState(), dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun checkingDark() = capture(WaitingRoomState(), dark = true)

    @Test
    fun waiting() = capture(inQueue, dark = false, phone = PhoneUi.Missing())

    @Test
    @Config(qualifiers = "+night")
    fun waitingDark() = capture(inQueue, dark = true, phone = PhoneUi.Missing())

    /** Back from the background: the warning, a failed read, and the number on file. */
    @Test
    fun waitingAfterLeavingTheApp() = capture(backFromTheBackground, dark = false, phone = PhoneUi.OnFile("***0100"))

    @Test
    @Config(qualifiers = "+night")
    fun waitingAfterLeavingTheAppDark() = capture(backFromTheBackground, dark = true, phone = PhoneUi.OnFile("***0100"))

    @Test
    fun connecting() = capture(inQueue.received(WaitingRoomStatus.Allocated), dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun connectingDark() = capture(inQueue.received(WaitingRoomStatus.Allocated), dark = true)

    @Test
    fun connectFailed() = capture(inQueue.received(WaitingRoomStatus.Allocated).connectFailed(ConnectFailure.NETWORK), dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun connectFailedDark() = capture(inQueue.received(WaitingRoomStatus.Allocated).connectFailed(ConnectFailure.NETWORK), dark = true)

    @Test
    fun timedOut() = capture(inQueue.received(WaitingRoomStatus.TimedOut), dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun timedOutDark() = capture(inQueue.received(WaitingRoomStatus.TimedOut), dark = true)

    @Test
    fun cancelled() = capture(inQueue.received(WaitingRoomStatus.Cancelled), dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun cancelledDark() = capture(inQueue.received(WaitingRoomStatus.Cancelled), dark = true)

    @Test
    fun left() = capture(inQueue.leaveStarted().leaveSucceeded(), dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun leftDark() = capture(inQueue.leaveStarted().leaveSucceeded(), dark = true)

    @Test
    fun unavailable() = capture(WaitingRoomState().unavailable(), dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun unavailableDark() = capture(WaitingRoomState().unavailable(), dark = true)

    private companion object {
        /** Tolerates anti-aliasing differences between machines; a changed colour or layout still fails. */
        val OPTIONS = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001F))
    }
}
