package com.rxscale.patient.video

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.rxscale.patient.core.JoinPayload
import com.rxscale.patient.core.RxColors
import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxLogo
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleConfiguration
import com.rxscale.patient.core.RxTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshots of the pre-join screen. `./gradlew test` compares them with the images in
 * `src/test/snapshots`; `./gradlew :video:recordRoborazziDebug` records new ones.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-xhdpi")
class PreJoinSnapshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val permissions = PermissionRegistry()
    private val brand = RxTheme(colors = RxColors(primary = 0xFF0B5FFF.toInt()))
    private val brandWithLogo = brand.copy(logo = RxLogo(android.R.drawable.star_big_on, contentDescription = "Example Health"))

    @Before
    @After
    fun forgetTheCall() {
        CallTracker.clear()
    }

    private fun screen(theme: RxTheme, dark: Boolean = false, payload: JoinPayload = joinPayload(), online: Boolean = true) {
        val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom("https://api.example.com"), theme = theme))
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                WithPermissionRegistry(permissions) {
                    VideoCall(rx, payload, onEvent = {}, modifier = Modifier, clock = { NOW }, online = { online })
                }
            }
        }
        compose.waitForIdle()
    }

    private fun capture() {
        compose.onRoot().captureRoboImage(roborazziOptions = OPTIONS)
    }

    @Test
    fun preJoinLight() {
        screen(brand)
        capture()
    }

    @Test
    @Config(qualifiers = "+night")
    fun preJoinDark() {
        screen(brand, dark = true)
        capture()
    }

    @Test
    fun preJoinLightWithLogo() {
        screen(brandWithLogo)
        capture()
    }

    @Test
    @Config(qualifiers = "+night")
    fun preJoinDarkWithLogo() {
        screen(brandWithLogo, dark = true)
        capture()
    }

    @Test
    fun cameraAndMicrophoneDenied() {
        permissions.answer(camera = false, microphone = false)
        screen(brandWithLogo)
        compose.onNodeWithText(app.getString(R.string.rx_video_join)).performClick()
        compose.waitForIdle()
        capture()
    }

    @Test
    @Config(qualifiers = "+night")
    fun cameraAndMicrophoneDeniedDark() {
        permissions.answer(camera = false, microphone = false)
        screen(brandWithLogo, dark = true)
        compose.onNodeWithText(app.getString(R.string.rx_video_join)).performClick()
        compose.waitForIdle()
        capture()
    }

    @Test
    fun tokenExpired() {
        screen(brandWithLogo, payload = joinPayload(exp = NOW.minusSeconds(60)))
        capture()
    }

    @Test
    @Config(qualifiers = "+night")
    fun tokenExpiredDark() {
        screen(brandWithLogo, dark = true, payload = joinPayload(exp = NOW.minusSeconds(60)))
        capture()
    }

    @Test
    fun offline() {
        screen(brandWithLogo, online = false)
        capture()
    }

    @Test
    @Config(qualifiers = "+night")
    fun offlineDark() {
        screen(brandWithLogo, dark = true, online = false)
        capture()
    }

    /** The screen while the call runs, under the video SDK's full-screen activity. */
    @Test
    fun inCall() {
        permissions.answer(camera = true, microphone = true)
        screen(brandWithLogo)
        compose.onNodeWithText(app.getString(R.string.rx_video_join)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.rx_video_in_call)).assertIsDisplayed()
        capture()
    }

    @Test
    @Config(qualifiers = "+night")
    fun inCallDark() {
        permissions.answer(camera = true, microphone = true)
        screen(brandWithLogo, dark = true)
        compose.onNodeWithText(app.getString(R.string.rx_video_join)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.rx_video_in_call)).assertIsDisplayed()
        capture()
    }

    private companion object {
        /** Tolerates anti-aliasing differences between machines; a changed colour or layout still fails. */
        val OPTIONS = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001F))
    }
}
