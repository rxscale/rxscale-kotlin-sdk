package com.rxscale.patient.video

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertiesAndroid
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.time.Instant

/**
 * The pre-join screen's test tags are a contract for UI automation (UI Automator, Maestro): they
 * are stable names, and the screen exposes them as resource ids.
 */
@RunWith(RobolectricTestRunner::class)
class PreJoinTagsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val permissions = PermissionRegistry()
    private val theme = RxTheme(
        colors = RxColors(primary = 0xFF0B5FFF.toInt()),
        logo = RxLogo(android.R.drawable.star_big_on, contentDescription = "Example Health"),
    )

    @Before
    @After
    fun forgetTheCall() {
        CallTracker.clear()
    }

    private fun show(payload: JoinPayload = joinPayload(), online: Boolean = true, theme: RxTheme = this.theme) {
        val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom("https://api.example.com"), theme = theme))
        compose.setContent {
            WithPermissionRegistry(permissions) {
                VideoCall(rx, payload, onEvent = {}, clock = { NOW }, online = { online }, modifier = Modifier)
            }
        }
        compose.waitForIdle()
    }

    private fun tag(name: String) = compose.onNodeWithTag(name, useUnmergedTree = true)

    private val exposedAsResourceIds = SemanticsMatcher.expectValue(SemanticsPropertiesAndroid.TestTagsAsResourceId, true)

    private val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    @Test
    fun startScreenTagsItsLogoTitleMessageAndJoinButton() {
        show()

        tag("rx_video_state_ready").assert(exposedAsResourceIds)
        tag("rx_video_logo").assertIsDisplayed()
        tag("rx_video_title").assertIsDisplayed()
        tag("rx_video_message").assertIsDisplayed()
        tag("rx_video_join").assertIsDisplayed().assertIsEnabled().assert(isButton).assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
    }

    @Test
    fun aTestTagTheHostPassesKeepsTheStateTag() {
        // The public composable, the way a host calls it: the device's own clock and connectivity.
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val online = ShadowNetworkCapabilities.newInstance()
        shadowOf(online).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, online)
        val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom("https://api.example.com"), theme = theme))
        compose.setContent {
            RxVideoCallView(rx, joinPayload(exp = Instant.now().plusSeconds(3600)), onEvent = {}, modifier = Modifier.testTag("host"))
        }
        compose.waitForIdle()

        tag("host").assertIsDisplayed().assert(hasAnyDescendant(hasTestTag("rx_video_state_ready")))
        tag("rx_video_state_ready").assertIsDisplayed().assert(exposedAsResourceIds)
        tag("rx_video_join").assertIsDisplayed().assert(isButton)
    }

    @Test
    fun withoutALogoThereIsNoLogoElement() {
        show(theme = RxTheme())

        tag("rx_video_title").assertIsDisplayed()
        tag("rx_video_logo").assertDoesNotExist()
    }

    @Test
    fun deniedStateTagsItsStatusAndBothButtons() {
        permissions.answer(camera = false, microphone = true)
        show()
        tag("rx_video_join").performClick()
        compose.waitForIdle()

        tag("rx_video_state_camera_denied").assert(exposedAsResourceIds)
        tag("rx_video_status").assertIsDisplayed()
        tag("rx_video_open_settings").assertIsDisplayed()
        tag("rx_video_try_again").assertIsDisplayed()
        tag("rx_video_join").assertDoesNotExist()
    }

    @Test
    fun eachDeniedCombinationHasItsOwnStateTag() {
        permissions.answer(camera = true, microphone = false)
        show()
        tag("rx_video_join").performClick()
        compose.waitForIdle()
        tag("rx_video_state_microphone_denied").assertExists()
    }

    @Test
    fun bothDeniedHasItsOwnStateTag() {
        permissions.answer(camera = false, microphone = false)
        show()
        tag("rx_video_join").performClick()
        compose.waitForIdle()
        tag("rx_video_state_camera_and_microphone_denied").assertExists()
    }

    @Test
    fun expiredStateHasNoButton() {
        show(joinPayload(exp = NOW.minusSeconds(60)))

        tag("rx_video_state_expired").assert(exposedAsResourceIds)
        tag("rx_video_status").assertIsDisplayed()
        tag("rx_video_join").assertDoesNotExist()
        tag("rx_video_try_again").assertDoesNotExist()
        tag("rx_video_retry_connection").assertDoesNotExist()
    }

    @Test
    fun offlineStateTagsItsRetryButton() {
        show(online = false)

        tag("rx_video_state_offline").assert(exposedAsResourceIds)
        tag("rx_video_status").assertIsDisplayed()
        tag("rx_video_retry_connection").assertIsDisplayed()
    }

    @Test
    fun callInProgressHasItsOwnStateTag() {
        permissions.answer(camera = true, microphone = true)
        show()
        tag("rx_video_join").performClick()
        compose.waitForIdle()

        tag("rx_video_state_in_call").assert(exposedAsResourceIds)
        tag("rx_video_message").assertIsDisplayed()
    }
}
