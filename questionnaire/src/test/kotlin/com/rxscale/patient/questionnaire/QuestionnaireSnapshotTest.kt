package com.rxscale.patient.questionnaire

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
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
 * Screenshots of the questionnaire screen's own chrome in each state, light and dark: the header
 * with the logo, the progress and "Close", and the states over the page. The page itself is the
 * WebView's, empty here. `./gradlew test` compares them with the images in `src/test/snapshots`;
 * `./gradlew :questionnaire:recordRoborazziDebug` records new ones.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-xhdpi")
class QuestionnaireSnapshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val theme = RxTheme(
        colors = RxColors(primary = 0xFF0B5FFF.toInt()),
        logo = RxLogo(android.R.drawable.star_big_on, contentDescription = "Example Health"),
    )

    private fun capture(state: QuestionnaireState, dark: Boolean) {
        val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom("https://api.example.com"), theme = theme))
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                RxScaleTheme(rx) {
                    QuestionnaireScreen(state, onClose = {}, onRetry = {}) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(roborazziOptions = OPTIONS)
    }

    private val loading = QuestionnaireState()
    private val ready = QuestionnaireState(QuestionnairePhase.READY, pageIndex = 1, pageCount = 4)
    private val submitting = QuestionnaireState(QuestionnairePhase.SUBMITTING, pageIndex = 3, pageCount = 4)
    private val sent = QuestionnaireState(QuestionnairePhase.SENT)
    private val offline = QuestionnaireState(QuestionnairePhase.LOAD_FAILED, loadFailure = LoadFailure.NETWORK)
    private val loadFailed = QuestionnaireState(QuestionnairePhase.LOAD_FAILED, loadFailure = LoadFailure.OTHER)
    private val unavailable = QuestionnaireState(QuestionnairePhase.UNAVAILABLE)

    @Test
    fun loading() = capture(loading, dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun loadingDark() = capture(loading, dark = true)

    @Test
    fun ready() = capture(ready, dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun readyDark() = capture(ready, dark = true)

    @Test
    fun submitting() = capture(submitting, dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun submittingDark() = capture(submitting, dark = true)

    @Test
    fun sent() = capture(sent, dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun sentDark() = capture(sent, dark = true)

    @Test
    fun loadFailedOffline() = capture(offline, dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun loadFailedOfflineDark() = capture(offline, dark = true)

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

    private companion object {
        val OPTIONS = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001F))
    }
}
