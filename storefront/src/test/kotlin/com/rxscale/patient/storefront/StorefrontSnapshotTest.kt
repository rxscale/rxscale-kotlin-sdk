package com.rxscale.patient.storefront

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

private val OPTIONS = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001F))

/**
 * Screenshots of each step of the storefront flow and of each status, light and dark.
 * `./gradlew test` compares them with the images in `src/test/snapshots`;
 * `./gradlew :storefront:recordRoborazziDebug` records new ones.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp-xhdpi")
class StorefrontSnapshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val theme = RxTheme(
        colors = RxColors(primary = 0xFF0B5FFF.toInt()),
        logo = RxLogo(android.R.drawable.star_big_on, contentDescription = "Example Health"),
    )
    private val configurator = exampleConfigurator(isTestMode = true)
    private val filled = StorefrontState(configurator = configurator, email = PATIENT_EMAIL, verifiedEmail = PATIENT_EMAIL)

    private fun capture(state: StorefrontState, dark: Boolean, canGoBack: Boolean = false) {
        val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom("https://api.example.com"), theme = theme))
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                RxScaleTheme(rx) {
                    StorefrontScreen(state, StorefrontActions(), canGoBack = canGoBack)
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(roborazziOptions = OPTIONS)
    }

    private fun status(status: StorefrontStatus?, problem: StatusProblem? = null): StorefrontState =
        StorefrontState(step = StorefrontStep.STATUS, status = status?.let(::requestStatus), statusProblem = problem)

    private val email = StorefrontState(step = StorefrontStep.EMAIL, configurator = configurator)
    private val emailProblem = email.copy(email = "not-an-address", problems = mapOf(EMAIL_FIELD to FieldProblem.EMAIL), notice = StorefrontNotice.RATE_LIMITED)
    private val code = filled.copy(step = StorefrontStep.CODE, verifiedEmail = null, code = "04213", problems = mapOf(CODE_FIELD to FieldProblem.CODE_REFUSED), notice = StorefrontNotice.CODE_SENT_AGAIN)
    /** The age rule, in a state that holds nothing else of a person. */
    private val details = StorefrontState(
        step = StorefrontStep.DETAILS,
        configurator = exampleConfigurator(profileFields = listOf(DATE_OF_BIRTH_FIELD, INSURANCE_FIELD), isTestMode = true),
        profile = mapOf("date_of_birth" to TODAY.minusYears(16).inGermanForm()),
        problems = mapOf(profileFieldKey("date_of_birth") to FieldProblem.TOO_YOUNG, profileFieldKey("insurance_company") to FieldProblem.REQUIRED),
    )
    private val address = filled.copy(
        step = StorefrontStep.ADDRESS,
        address = AddressDraft(firstName = "Example", lastName = "Patient", street = "street-placeholder", houseNumber = "1"),
        problems = mapOf(ZIP_CODE to FieldProblem.REQUIRED),
    )
    private val review = filled.copy(
        step = StorefrontStep.REVIEW,
        accepted = setOf("acknowledgment-text-0002"),
        problems = mapOf(acknowledgmentKey("acknowledgment-text-0001") to FieldProblem.NOT_CONFIRMED),
    )
    private val payment = StorefrontState(step = StorefrontStep.PAYMENT, configurator = configurator, status = requestStatus(StorefrontStatus.AWAITING_PAYMENT))

    @Test fun loading() = capture(StorefrontState(), dark = false)

    @Test fun loadingDark() = capture(StorefrontState(), dark = true)

    @Test fun loadFailed() = capture(StorefrontState(step = StorefrontStep.LOAD_FAILED, loadProblem = LoadProblem.OFFLINE), dark = false)

    @Test fun loadFailedDark() = capture(StorefrontState(step = StorefrontStep.LOAD_FAILED, loadProblem = LoadProblem.OFFLINE), dark = true)

    @Test fun unavailable() = capture(StorefrontState(step = StorefrontStep.UNAVAILABLE), dark = false)

    @Test fun unavailableDark() = capture(StorefrontState(step = StorefrontStep.UNAVAILABLE), dark = true)

    @Test fun refused() = capture(StorefrontState(step = StorefrontStep.REFUSED), dark = false)

    @Test fun refusedDark() = capture(StorefrontState(step = StorefrontStep.REFUSED), dark = true)

    @Test fun email() = capture(email, dark = false)

    @Test fun emailDark() = capture(email, dark = true)

    @Test fun emailWithProblems() = capture(emailProblem, dark = false)

    @Test fun emailWithProblemsDark() = capture(emailProblem, dark = true)

    @Test fun code() = capture(code, dark = false, canGoBack = true)

    @Test fun codeDark() = capture(code, dark = true, canGoBack = true)

    @Test fun details() = capture(details, dark = false, canGoBack = true)

    @Test fun detailsDark() = capture(details, dark = true, canGoBack = true)

    @Test fun address() = capture(address, dark = false, canGoBack = true)

    @Test fun addressDark() = capture(address, dark = true, canGoBack = true)

    @Test fun review() = capture(review, dark = false, canGoBack = true)

    @Test fun reviewDark() = capture(review, dark = true, canGoBack = true)

    @Test fun payment() = capture(payment, dark = false)

    @Test fun paymentDark() = capture(payment, dark = true)

    @Test fun statusChecking() = capture(status(null), dark = false)

    @Test fun statusCheckingDark() = capture(status(null), dark = true)

    @Test fun statusAwaitingPayment() = capture(status(StorefrontStatus.AWAITING_PAYMENT), dark = false)

    @Test fun statusAwaitingPaymentDark() = capture(status(StorefrontStatus.AWAITING_PAYMENT), dark = true)

    @Test fun statusAwaitingPaymentWithPage() = capture(status(StorefrontStatus.AWAITING_PAYMENT).copy(paymentPageKept = true), dark = false)

    @Test fun statusAwaitingPaymentWithPageDark() = capture(status(StorefrontStatus.AWAITING_PAYMENT).copy(paymentPageKept = true), dark = true)

    @Test fun statusPaymentFailed() = capture(status(StorefrontStatus.PAYMENT_FAILED), dark = false)

    @Test fun statusPaymentFailedDark() = capture(status(StorefrontStatus.PAYMENT_FAILED), dark = true)

    @Test fun statusAwaitingReview() = capture(status(StorefrontStatus.AWAITING_REVIEW), dark = false)

    @Test fun statusAwaitingReviewDark() = capture(status(StorefrontStatus.AWAITING_REVIEW), dark = true)

    @Test fun statusInReview() = capture(status(StorefrontStatus.IN_REVIEW), dark = false)

    @Test fun statusInReviewDark() = capture(status(StorefrontStatus.IN_REVIEW), dark = true)

    @Test fun statusSigned() = capture(status(StorefrontStatus.SIGNED), dark = false)

    @Test fun statusSignedDark() = capture(status(StorefrontStatus.SIGNED), dark = true)

    @Test fun statusDeclined() = capture(status(StorefrontStatus.DECLINED), dark = false)

    @Test fun statusDeclinedDark() = capture(status(StorefrontStatus.DECLINED), dark = true)

    @Test fun statusRefunded() = capture(status(StorefrontStatus.REFUNDED), dark = false)

    @Test fun statusRefundedDark() = capture(status(StorefrontStatus.REFUNDED), dark = true)

    @Test fun statusNeedsAttention() = capture(status(StorefrontStatus.NEEDS_ATTENTION), dark = false)

    @Test fun statusNeedsAttentionDark() = capture(status(StorefrontStatus.NEEDS_ATTENTION), dark = true)

    @Test fun statusUnknown() = capture(status(StorefrontStatus.UNKNOWN), dark = false)

    @Test fun statusUnknownDark() = capture(status(StorefrontStatus.UNKNOWN), dark = true)

    @Test fun statusNotUpdated() = capture(status(StorefrontStatus.IN_REVIEW, StatusProblem.STALE), dark = false)

    @Test fun statusNotUpdatedDark() = capture(status(StorefrontStatus.IN_REVIEW, StatusProblem.STALE), dark = true)

    @Test fun statusNotFound() = capture(status(null, StatusProblem.NOT_FOUND), dark = false)

    @Test fun statusNotFoundDark() = capture(status(null, StatusProblem.NOT_FOUND), dark = true)

    @Test fun statusFailed() = capture(status(null, StatusProblem.FAILED), dark = false)

    @Test fun statusFailedDark() = capture(status(null, StatusProblem.FAILED), dark = true)
}
