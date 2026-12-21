@file:OptIn(ExperimentalCoroutinesApi::class)

package com.rxscale.patient.storefront

import com.rxscale.patient.core.RxError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

internal const val CHECKOUT = "https://payments.example.com/checkout/0001"
internal const val TRACKING = "tracking-token-0001"
internal const val VERIFICATION = "verification-token-0001"

internal val QUESTIONNAIRE_MODEL: JsonObject = Json.parseToJsonElement(
    """{"pages":[{"name":"about_you","elements":[{"type":"text","name":"height_cm","title":"Your height in cm","isRequired":true}]}]}""",
).jsonObject

internal val ANSWERS: JsonObject = buildJsonObject { put("height_cm", "172") }

internal const val PATIENT_EMAIL = "patient@example.com"

internal val INSURANCE_FIELD = StorefrontProfileField("insurance_company", "Health insurance", "string")

/** The field the age rule needs; only where a test needs that rule, and never next to a name or an address. */
internal val DATE_OF_BIRTH_FIELD = StorefrontProfileField("date_of_birth", "Date of birth", "date_of_birth")

/**
 * The tests' fixed day. A date of birth in a test is always computed from it (`TODAY.minusYears(18)`),
 * never written out, so that no test holds a person's birth date.
 */
internal val TODAY: LocalDate = LocalDate.of(2027, 1, 15)

/** [this] as a patient types it in the German form, `DD.MM.YYYY`. */
internal fun LocalDate.inGermanForm(): String = format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))

internal fun exampleConfigurator(
    profileFields: List<StorefrontProfileField> = listOf(INSURANCE_FIELD),
    acknowledgments: List<StorefrontAcknowledgment> = listOf(
        StorefrontAcknowledgment("review_not_prescription", true, "acknowledgment-text-0001", 3, "You pay for a doctor's review. The doctor may decline the request."),
        StorefrontAcknowledgment("product_news", false, "acknowledgment-text-0002", 1, "Send me news about Example Shop."),
    ),
    model: JsonObject = QUESTIONNAIRE_MODEL,
    isTestMode: Boolean = false,
): StorefrontConfigurator = StorefrontConfigurator(
    slug = "example-shop",
    displayName = "Example Shop",
    supportEmail = "support@example.com",
    continueUrl = null,
    isTestMode = isTestMode,
    reviewFee = StorefrontMoney(2900, "EUR"),
    questionnaire = StorefrontQuestionnaire(model, theme = null),
    acknowledgments = acknowledgments,
    profileFields = profileFields,
)

/** A storefront whose answers the test decides, recording every call. */
internal class FakeStorefront {
    var configurator: suspend () -> StorefrontConfigurator = { exampleConfigurator() }
    var configuratorReads = 0
    val codeRequests = mutableListOf<String>()
    var requestCode: suspend (String) -> Unit = {}
    val confirmations = mutableListOf<Pair<String, String>>()
    var confirm: suspend (String, String) -> String = { _, _ -> VERIFICATION }
    val submitted = mutableListOf<StorefrontRequest>()
    var submit: suspend (StorefrontRequest) -> SubmittedRequest = { SubmittedRequest(CHECKOUT, TRACKING) }

    /** The answers of the status reads in order: a [StorefrontStatus] or an [RxError]; then `AWAITING_PAYMENT`. */
    val statuses = ArrayDeque<Any>()
    val statusReads = mutableListOf<String>()

    /** The kept request, as the client keeps it: written with each submitted request. */
    var kept: KeptRequest? = null
    var keptFails: RxError? = null
    var checkoutDrops = 0

    fun calls(): StorefrontCalls = StorefrontCalls(
        configurator = {
            configuratorReads++
            configurator()
        },
        requestCode = {
            codeRequests += it
            requestCode(it)
        },
        confirm = { email, code ->
            confirmations += email to code
            confirm(email, code)
        },
        submit = {
            submitted += it
            submit(it).also { answer -> kept = KeptRequest(answer.trackingToken, answer.checkoutUrl) }
        },
        status = {
            statusReads += it
            when (val next = statuses.removeFirstOrNull() ?: StorefrontStatus.AWAITING_PAYMENT) {
                is StorefrontStatus -> requestStatus(next)
                is RxError -> throw next
                else -> error("unexpected status answer $next")
            }
        },
        keptRequest = {
            keptFails?.let { throw it }
            kept
        },
        dropCheckout = {
            checkoutDrops++
            kept = kept?.copy(checkoutUrl = null)
        },
    )
}

class StorefrontFlowTest {
    private val scope = TestScope(UnconfinedTestDispatcher())
    private val storefront = FakeStorefront()
    private val foreground = MutableStateFlow(true)
    private val events = mutableListOf<RxStorefrontEvent>()
    private val today = TODAY
    private val time = TestTimeSource()

    @After
    fun stop() {
        flows.forEach { it.release() }
    }

    private val flows = mutableListOf<StorefrontFlow>()

    /** The device's time since boot, on the test's clock: it goes on across a process's death. */
    private val booted = time.markNow()
    private fun sinceBoot(): Duration = booted.elapsedNow() + 3.hours

    /** A flow in a scope of its own on the test's clock, as each screen has: releasing one leaves the others. */
    private fun flow(apiBaseUrl: String = "https://api.rxscale.com", restored: SavedProgress? = null): StorefrontFlow = StorefrontFlow(
        storefront.calls(),
        CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job)),
        foreground,
        StatusTimings(),
        today = { today },
        apiBaseUrl = apiBaseUrl,
        time = time,
        sinceBoot = ::sinceBoot,
        restored = restored,
    ).also {
        flows += it
        it.listen { event -> events += event }
        it.start()
        scope.runCurrent()
    }

    /** Lets [wait] pass on both of the flow's clocks. */
    private fun pass(wait: Duration) {
        time += wait
        scope.advanceTimeBy(wait.inWholeMilliseconds + 1)
    }

    private fun StorefrontFlow.atCode(): StorefrontFlow = apply {
        setEmail(PATIENT_EMAIL)
        sendCode()
    }

    private fun StorefrontFlow.atQuestionnaire(): StorefrontFlow = atCode().apply {
        setCode("042137")
        confirmCode()
    }

    private fun StorefrontFlow.atDetails(): StorefrontFlow = atQuestionnaire().apply {
        collectAnswers(ANSWERS)
        questionnaireCompleted()
    }

    private fun StorefrontFlow.atAddress(): StorefrontFlow = atDetails().apply {
        setProfile("insurance_company", " Example Insurance ")
        continueDetails()
    }

    private fun StorefrontFlow.atReview(): StorefrontFlow = atAddress().apply {
        mapOf(FIRST_NAME to "Example", LAST_NAME to "Patient", STREET to "street-placeholder", HOUSE_NUMBER to "1", ZIP_CODE to "00000", CITY to "city-placeholder", COUNTRY to "de")
            .forEach { (field, value) -> setAddress(field, value) }
        setPharmacyEmail(" pharmacy@example.org ")
        continueAddress()
    }

    private fun StorefrontFlow.atPayment(): StorefrontFlow = atReview().apply {
        toggleAcknowledgment("acknowledgment-text-0001")
        pay()
        scope.runCurrent()
    }

    @Test
    fun theFlowStartsWithTheEmailStepOnceTheStorefrontIsLoaded() {
        val answer = CompletableDeferred<StorefrontConfigurator>()
        storefront.configurator = { answer.await() }
        val flow = flow()
        assertEquals(StorefrontStep.LOADING, flow.state.step)
        answer.complete(exampleConfigurator())
        scope.runCurrent()
        assertEquals(StorefrontStep.EMAIL, flow.state.step)
        assertEquals("Example Shop", flow.state.configurator?.displayName)
        assertFalse("system back on the first step is the app's", flow.back())
        assertEquals(emptyList<RxStorefrontEvent>(), events)
    }

    @Test
    fun aKeptTrackingTokenOpensItsRequestsStatusWithoutLoadingTheStorefront() {
        storefront.kept = KeptRequest(TRACKING, null)
        storefront.statuses += StorefrontStatus.IN_REVIEW
        val flow = flow()
        assertEquals(StorefrontStep.STATUS, flow.state.step)
        assertEquals(StorefrontStatus.IN_REVIEW, flow.state.status?.status)
        assertEquals(listOf(TRACKING), storefront.statusReads)
        assertEquals(0, storefront.configuratorReads)
        assertEquals(listOf(RxStorefrontEvent.StatusChanged(StorefrontStatus.IN_REVIEW)), events)
    }

    @Test
    fun aQuestionnaireWithFileQuestionsIsRefusedBeforeThePatientStarts() {
        val withFiles = Json.parseToJsonElement("""{"pages":[{"elements":[{"type":"signaturepad","name":"signature"}]}]}""").jsonObject
        storefront.configurator = { exampleConfigurator(model = withFiles) }
        val flow = flow()
        assertEquals(StorefrontStep.REFUSED, flow.state.step)
        assertEquals(1, events.size)
        val error = (events.single() as RxStorefrontEvent.Failed).error
        assertEquals("file_questions", (error as RxError.FeatureUnavailable).feature)
        flow.setEmail(PATIENT_EMAIL)
        flow.sendCode()
        assertEquals("the patient cannot start", emptyList<String>(), storefront.codeRequests)
    }

    @Test
    fun aStorefrontThatCannotBeLoadedSaysWhyReportsItAndLoadsAgainOnTryAgain() {
        val cases = listOf(
            RxError.NotFound() to (StorefrontStep.UNAVAILABLE to null),
            RxError.FeatureUnavailable("storefront") to (StorefrontStep.UNAVAILABLE to null),
            RxError.Server(200) to (StorefrontStep.UNAVAILABLE to null),
            RxError.Network(IOException("offline")) to (StorefrontStep.LOAD_FAILED to LoadProblem.OFFLINE),
            RxError.Timeout() to (StorefrontStep.LOAD_FAILED to LoadProblem.OFFLINE),
            RxError.Server(503) to (StorefrontStep.LOAD_FAILED to LoadProblem.SERVER),
            RxError.Validation(emptyMap(), listOf("This storefront cannot take payments right now")) to (StorefrontStep.LOAD_FAILED to LoadProblem.CANNOT_PAY),
        )
        for ((error, expected) in cases) {
            events.clear()
            storefront.configurator = { throw error }
            val flow = flow()
            assertEquals("$error", expected.first, flow.state.step)
            assertEquals("$error", expected.second, flow.state.loadProblem)
            assertEquals("$error", listOf(RxStorefrontEvent.Failed(error)), events)
        }
        storefront.configurator = { exampleConfigurator() }
        val last = flows.last()
        last.tryAgain()
        scope.runCurrent()
        assertEquals(StorefrontStep.EMAIL, last.state.step)
    }

    @Test
    fun noStorefrontInTheConfigurationEndsTheFlowAtOnce() {
        val error = RxError.FeatureUnavailable("storefront")
        storefront.keptFails = error
        val flow = flow()
        assertEquals(StorefrontStep.UNAVAILABLE, flow.state.step)
        assertEquals(listOf(RxStorefrontEvent.Failed(error)), events)
    }

    @Test
    fun anAddressThatIsNoAddressIsNotSent() {
        val flow = flow()
        flow.setEmail("not-an-address")
        flow.sendCode()
        assertEquals(mapOf(EMAIL_FIELD to FieldProblem.EMAIL), flow.state.problems)
        assertEquals(emptyList<String>(), storefront.codeRequests)
        flow.setEmail(PATIENT_EMAIL)
        assertEquals("typing clears the field's problem", emptyMap<String, FieldProblem>(), flow.state.problems)
    }

    @Test
    fun aCodeIsSentToTheTrimmedAddressAndTheCodeStepFollows() {
        val flow = flow()
        flow.setEmail(" patient@example.com ")
        flow.sendCode()
        assertEquals(listOf(PATIENT_EMAIL), storefront.codeRequests)
        assertEquals(StorefrontStep.CODE, flow.state.step)
        assertTrue(flow.back())
        assertEquals(StorefrontStep.EMAIL, flow.state.step)
        assertEquals("the address stays", " patient@example.com ", flow.state.email)
    }

    @Test
    fun aCodeRequestThatFailsSaysWhyAndStaysOnTheEmailStep() {
        for ((error, outcome) in listOf(
            RxError.RateLimited(null) to (null to StorefrontNotice.RATE_LIMITED),
            RxError.Network(IOException("offline")) to (null to StorefrontNotice.OFFLINE),
            RxError.Server(502) to (null to StorefrontNotice.SERVER),
            RxError.Validation(emptyMap(), listOf("That is not a valid email address.")) to (FieldProblem.EMAIL to null),
        )) {
            storefront.requestCode = { throw error }
            val flow = flow().atCode()
            assertEquals("$error", StorefrontStep.EMAIL, flow.state.step)
            assertEquals("$error", outcome.second, flow.state.notice)
            assertEquals("$error", outcome.first, flow.state.problems[EMAIL_FIELD])
            assertFalse("$error", flow.state.busy)
        }
    }

    @Test
    fun aCodeThatIsNotSixDigitsIsNotSent() {
        val flow = flow().atCode()
        flow.setCode("12345")
        flow.confirmCode()
        assertEquals(mapOf(CODE_FIELD to FieldProblem.CODE), flow.state.problems)
        assertEquals(emptyList<Pair<String, String>>(), storefront.confirmations)
    }

    @Test
    fun theConfirmedCodeOpensTheQuestionnaireAndIsReportedOnce() {
        val flow = flow().atQuestionnaire()
        assertEquals(listOf(PATIENT_EMAIL to "042137"), storefront.confirmations)
        assertEquals(StorefrontStep.QUESTIONNAIRE, flow.state.step)
        assertEquals(PATIENT_EMAIL, flow.state.verifiedEmail)
        assertEquals(listOf(RxStorefrontEvent.Verified), events)
    }

    @Test
    fun aRefusedCodeSaysSoAndANewCodeCanBeSent() {
        storefront.confirm = { _, _ -> throw RxError.Validation(emptyMap(), listOf("Invalid or expired code")) }
        val flow = flow().atQuestionnaire()
        assertEquals(StorefrontStep.CODE, flow.state.step)
        assertEquals(mapOf(CODE_FIELD to FieldProblem.CODE_REFUSED), flow.state.problems)
        pass(60.seconds)
        flow.resendCode()
        assertEquals(listOf(PATIENT_EMAIL, PATIENT_EMAIL), storefront.codeRequests)
        assertEquals(StorefrontNotice.CODE_SENT_AGAIN, flow.state.notice)
        assertEquals("", flow.state.code)
        assertEquals(emptyMap<String, FieldProblem>(), flow.state.problems)
    }

    @Test
    fun theStepAfterTheQuestionnaireIsTheDetailsOrWithoutThemTheAddress() {
        assertEquals(StorefrontStep.DETAILS, flow().atDetails().state.step)
        storefront.configurator = { exampleConfigurator(profileFields = emptyList()) }
        val flow = flow().atDetails()
        assertEquals(StorefrontStep.ADDRESS, flow.state.step)
        assertTrue(flow.back())
        assertEquals("back from the address without details is the questionnaire", StorefrontStep.QUESTIONNAIRE, flow.state.step)
    }

    @Test
    fun backFromTheQuestionnaireKeepsTheConfirmationAndTheSameAddressGoesOnWithoutANewCode() {
        val flow = flow().atQuestionnaire()
        assertTrue(flow.back())
        assertEquals(StorefrontStep.EMAIL, flow.state.step)
        assertEquals("the confirmation stays", PATIENT_EMAIL, flow.state.verifiedEmail)
        flow.sendCode()
        assertEquals(StorefrontStep.QUESTIONNAIRE, flow.state.step)
        assertEquals("no new code", listOf(PATIENT_EMAIL), storefront.codeRequests)
        assertEquals(1, storefront.confirmations.size)
        assertEquals("the address was confirmed once", listOf(RxStorefrontEvent.Verified), events)
    }

    @Test
    fun anotherAddressOrAConfirmationAnHourOldAsksForANewCode() {
        val flow = flow().atQuestionnaire()
        flow.back()
        flow.setEmail("other@example.com")
        flow.sendCode()
        assertEquals(StorefrontStep.CODE, flow.state.step)
        assertTrue(flow.back())
        flow.setEmail(PATIENT_EMAIL)
        // The confirmation lasts an hour from the code request it came from.
        time += 59.minutes
        flow.sendCode()
        assertEquals("the first address is still confirmed", StorefrontStep.QUESTIONNAIRE, flow.state.step)
        flow.back()
        time += 1.minutes
        flow.sendCode()
        assertEquals(StorefrontStep.CODE, flow.state.step)
        assertEquals(listOf(PATIENT_EMAIL, "other@example.com", PATIENT_EMAIL), storefront.codeRequests)
    }

    @Test
    fun theHourCountsFromBeforeTheCodeRequest() {
        // The request takes five minutes: the server's hour may start at any moment of it.
        storefront.requestCode = { time += 5.minutes }
        val flow = flow().atQuestionnaire()
        flow.back()
        time += 55.minutes
        flow.sendCode()
        assertEquals("an hour after the request was sent, it asks for a new code", StorefrontStep.CODE, flow.state.step)
    }

    @Test
    fun onTheEmailStepTheConfirmedAddressStaysConfirmedOnlyForItsHour() {
        val flow = flow().atQuestionnaire()
        flow.back()
        time += 59.minutes
        scope.advanceTimeBy(60_001)
        assertEquals(PATIENT_EMAIL, flow.state.verifiedEmail)
        time += 1.minutes
        scope.advanceTimeBy(60_001)
        assertNull("the button no longer reads Continue", flow.state.verifiedEmail)
        flow.sendCode()
        assertEquals(StorefrontStep.CODE, flow.state.step)
    }

    @Test
    fun backToTheQuestionnaireKeepsTheDetailsTheAddressAndTheTicks() {
        val flow = flow().atReview()
        flow.toggleAcknowledgment("acknowledgment-text-0001")
        repeat(3) { assertTrue(flow.back()) }
        assertEquals(StorefrontStep.QUESTIONNAIRE, flow.state.step)
        // The questionnaire starts over; its new answers replace the ones before.
        val answers = buildJsonObject { put("height_cm", "180") }
        flow.collectAnswers(answers)
        flow.questionnaireCompleted()
        assertEquals(StorefrontStep.DETAILS, flow.state.step)
        assertEquals(mapOf("insurance_company" to " Example Insurance "), flow.state.profile)
        flow.continueDetails()
        assertEquals(StorefrontStep.ADDRESS, flow.state.step)
        assertEquals("Example", flow.state.address[FIRST_NAME])
        assertEquals(" pharmacy@example.org ", flow.state.pharmacyEmail)
        flow.continueAddress()
        assertEquals(StorefrontStep.REVIEW, flow.state.step)
        assertEquals(setOf("acknowledgment-text-0001"), flow.state.accepted)
        flow.pay()
        scope.runCurrent()
        assertEquals(answers, storefront.submitted.single().questionnaireAnswers)
        assertEquals(VERIFICATION, storefront.submitted.single().verificationToken)
    }

    @Test
    fun anExpiredConfirmationIsConfirmedAgainAndTheReviewFollowsWithEverythingKept() {
        var refusals = 1
        storefront.submit = { if (refusals-- > 0) throw RxError.NotFound() else SubmittedRequest(CHECKOUT, TRACKING) }
        storefront.confirm = { _, _ -> "verification-token-000${storefront.confirmations.size}" }
        val flow = flow().atReview()
        flow.toggleAcknowledgment("acknowledgment-text-0001")
        flow.pay()
        scope.runCurrent()
        assertEquals(StorefrontStep.EMAIL, flow.state.step)
        assertEquals(StorefrontNotice.CONFIRMATION_EXPIRED, flow.state.notice)
        assertEquals(PATIENT_EMAIL, flow.state.email)
        assertNull(flow.state.verifiedEmail)
        flow.sendCode()
        assertEquals("the expired confirmation is not used again", StorefrontStep.CODE, flow.state.step)
        flow.setCode("042137")
        flow.confirmCode()
        assertEquals(StorefrontStep.REVIEW, flow.state.step)
        assertEquals(setOf("acknowledgment-text-0001"), flow.state.accepted)
        flow.pay()
        scope.runCurrent()
        assertEquals(StorefrontStep.PAYMENT, flow.state.step)
        val (first, second) = storefront.submitted
        assertEquals("verification-token-0001", first.verificationToken)
        assertEquals("the same request with the new confirmation", first.copy(verificationToken = "verification-token-0002"), second)
    }

    @Test
    fun aConfirmationAgainForThePharmacysAddressGoesToTheAddressStep() {
        storefront.submit = { throw RxError.NotFound() }
        val flow = flow().atReview()
        flow.toggleAcknowledgment("acknowledgment-text-0001")
        flow.pay()
        scope.runCurrent()
        flow.setEmail("pharmacy@example.org")
        flow.sendCode()
        flow.setCode("042137")
        flow.confirmCode()
        assertEquals(StorefrontStep.ADDRESS, flow.state.step)
        assertEquals(mapOf(PHARMACY_EMAIL_FIELD to FieldProblem.OWN_ADDRESS), flow.state.problems)
    }

    @Test
    fun aNewCodeCanBeAskedForAMinuteAfterTheLastOne() {
        val flow = flow().atCode()
        assertEquals(60, flow.state.resendWaitSeconds)
        flow.resendCode()
        assertEquals("a tap during the wait sends nothing", listOf(PATIENT_EMAIL), storefront.codeRequests)
        pass(20.seconds)
        assertEquals(40, flow.state.resendWaitSeconds)
        pass(40.seconds)
        assertEquals(0, flow.state.resendWaitSeconds)
        flow.resendCode()
        assertEquals(listOf(PATIENT_EMAIL, PATIENT_EMAIL), storefront.codeRequests)
        assertEquals("the new code starts a new wait", 60, flow.state.resendWaitSeconds)
    }

    @Test
    fun aRateLimitedCodeRequestWaitsAsLongAsTheServerSays() {
        for ((retryAfter, wait) in listOf(150.seconds to 150, null to 60)) {
            val flow = flow().atCode()
            pass(60.seconds)
            storefront.requestCode = { throw RxError.RateLimited(retryAfter) }
            flow.resendCode()
            assertEquals("$retryAfter", StorefrontNotice.RATE_LIMITED, flow.state.notice)
            assertEquals("$retryAfter", wait, flow.state.resendWaitSeconds)
            storefront.requestCode = {}
            val asked = storefront.codeRequests.size
            flow.resendCode()
            assertEquals("$retryAfter: nothing is sent during the wait", asked, storefront.codeRequests.size)
            storefront.codeRequests.clear()
        }
    }

    @Test
    fun aFlowRestoredAfterTheProcessDiedOnTheCodeStepShowsTheCodeStepWithoutANewCode() {
        val before = flow().atCode()
        pass(20.seconds)
        val saved = before.savedProgress()
        before.release()

        val after = flow(restored = saved)
        assertEquals(StorefrontStep.CODE, after.state.step)
        assertEquals(PATIENT_EMAIL, after.state.email)
        assertEquals("no new code voids the one the patient read", listOf(PATIENT_EMAIL), storefront.codeRequests)
        assertEquals("the resend wait goes on from the first code", 40, after.state.resendWaitSeconds)
        after.setCode("042137")
        after.confirmCode()
        assertEquals(StorefrontStep.QUESTIONNAIRE, after.state.step)
        assertEquals(listOf(PATIENT_EMAIL to "042137"), storefront.confirmations)
    }

    @Test
    fun theRestoredConfirmationsHourCountsFromTheFirstCodeRequest() {
        val before = flow().atCode()
        pass(30.minutes)
        val after = flow(restored = before.savedProgress()).apply {
            setCode("042137")
            confirmCode()
            back()
        }
        pass(29.minutes)
        after.sendCode()
        assertEquals("still confirmed", StorefrontStep.QUESTIONNAIRE, after.state.step)
        after.back()
        pass(1.minutes)
        after.sendCode()
        assertEquals("an hour after the first request, a new code", StorefrontStep.CODE, after.state.step)
    }

    @Test
    fun aCodeStepRestoredAnHourLaterOrAfterARebootStartsAtTheEmail() {
        val before = flow().atCode()
        val saved = checkNotNull(before.savedProgress())
        pass(60.minutes)
        val late = flow(restored = saved)
        assertEquals(StorefrontStep.EMAIL, late.state.step)
        assertEquals(PATIENT_EMAIL, late.state.email)

        val rebooted = flow(restored = saved.copy(codeRequestedAt = sinceBoot() + 1.minutes))
        assertEquals(StorefrontStep.EMAIL, rebooted.state.step)
        assertEquals(PATIENT_EMAIL, rebooted.state.email)
    }

    @Test
    fun aLaterStepRestoresOnlyTheEmailAndNothingElseThePatientEntered() {
        val before = flow().atReview()
        val saved = before.savedProgress()
        assertEquals(SavedProgress(StorefrontStep.EMAIL, PATIENT_EMAIL, codeRequestedAt = null), saved)
        val after = flow(restored = saved)
        assertEquals(StorefrontStep.EMAIL, after.state.step)
        assertEquals(PATIENT_EMAIL, after.state.email)
        assertEquals(emptyMap<String, String>(), after.state.profile)
        assertEquals(AddressDraft(), after.state.address)
        assertEquals("", after.state.pharmacyEmail)
    }

    @Test
    fun aRestoredCodeStepSurvivesAFailedLoadAndTheNextProcessDeath() {
        val before = flow().atCode()
        pass(10.seconds)
        val saved = checkNotNull(before.savedProgress())
        before.release()

        val online = storefront.configurator
        storefront.configurator = { throw RxError.Network(IOException("offline")) }
        val offline = flow(restored = saved)
        assertEquals(StorefrontStep.LOAD_FAILED, offline.state.step)
        assertEquals("the process may die again before the storefront loads", saved, offline.savedProgress())

        pass(20.seconds)
        storefront.configurator = online
        offline.tryAgain()
        scope.runCurrent()
        assertEquals("trying again goes back to the code step", StorefrontStep.CODE, offline.state.step)
        assertEquals("no new code voids the one the patient read", listOf(PATIENT_EMAIL), storefront.codeRequests)
        assertEquals("the resend wait goes on from the first code", 30, offline.state.resendWaitSeconds)
        assertEquals(saved, offline.savedProgress())
    }

    @Test
    fun theEmailStepSendsNoCodeDuringTheResendWait() {
        val flow = flow().atCode()
        pass(20.seconds)
        flow.back()
        assertEquals(StorefrontStep.EMAIL, flow.state.step)
        flow.sendCode()
        assertEquals("back on the email step, a tap during the wait sends nothing", StorefrontStep.EMAIL, flow.state.step)
        assertEquals(listOf(PATIENT_EMAIL), storefront.codeRequests)
        assertEquals(40, flow.state.sendWaitSeconds(PATIENT_EMAIL))
        assertEquals("the wait holds for the address the code went to", 0, flow.state.sendWaitSeconds("other@example.com"))
        pass(40.seconds)
        flow.sendCode()
        assertEquals(StorefrontStep.CODE, flow.state.step)
        assertEquals(listOf(PATIENT_EMAIL, PATIENT_EMAIL), storefront.codeRequests)

        flow.back()
        flow.setEmail("other@example.com")
        flow.sendCode()
        assertEquals("a corrected address gets its code at once", StorefrontStep.CODE, flow.state.step)
        assertEquals(listOf(PATIENT_EMAIL, PATIENT_EMAIL, "other@example.com"), storefront.codeRequests)

        storefront.codeRequests.clear()
        storefront.requestCode = { throw RxError.RateLimited(30.seconds) }
        val limited = flow().apply {
            setEmail(PATIENT_EMAIL)
            sendCode()
        }
        assertEquals(StorefrontNotice.RATE_LIMITED, limited.state.notice)
        assertEquals(30, limited.state.resendWaitSeconds)
        storefront.requestCode = {}
        limited.sendCode()
        limited.setEmail("other@example.com")
        assertEquals("the API's limit holds for every address", 30, limited.state.sendWaitSeconds("other@example.com"))
        limited.sendCode()
        assertEquals("a rate-limited first request waits as the server says", listOf(PATIENT_EMAIL), storefront.codeRequests)
        pass(30.seconds)
        limited.sendCode()
        assertEquals(listOf(PATIENT_EMAIL, "other@example.com"), storefront.codeRequests)
    }

    @Test
    fun nothingIsSavedOnceTheRequestIsSubmittedOrBeforeTheStorefrontLoaded() {
        assertNull(flow().atPayment().savedProgress())
        storefront.configurator = { throw RxError.Network(IOException("offline")) }
        assertNull(flow().savedProgress())
    }

    @Test
    fun aStorefrontThatIsGoneWhenTheCodeIsAskedForOrConfirmedEndsTheFlow() {
        val gone = RxError.NotFound()
        storefront.requestCode = { throw gone }
        assertEquals(StorefrontStep.UNAVAILABLE, flow().atCode().state.step)
        assertEquals(listOf(RxStorefrontEvent.Failed(gone)), events)

        events.clear()
        storefront.requestCode = {}
        val resent = flow().atCode()
        storefront.requestCode = { throw gone }
        pass(60.seconds)
        resent.resendCode()
        assertEquals(StorefrontStep.UNAVAILABLE, resent.state.step)
        assertEquals(listOf(RxStorefrontEvent.Failed(gone)), events)

        events.clear()
        storefront.requestCode = {}
        storefront.confirm = { _, _ -> throw gone }
        assertEquals(StorefrontStep.UNAVAILABLE, flow().atQuestionnaire().state.step)
        assertEquals(listOf(RxStorefrontEvent.Failed(gone)), events)
    }

    @Test
    fun theCodeIsConfirmedWithoutTheSpacesAroundIt() {
        val flow = flow().atCode()
        flow.setCode(" 042137 ")
        flow.confirmCode()
        assertEquals(listOf(PATIENT_EMAIL to "042137"), storefront.confirmations)
    }

    @Test
    fun theQuestionnairesCloseGoesBackLikeSystemBack() {
        val flow = flow().atQuestionnaire()
        flow.questionnaireClosed()
        assertEquals(StorefrontStep.EMAIL, flow.state.step)
    }

    @Test
    fun aQuestionnaireThatCannotBeShownEndsTheFlow() {
        val flow = flow().atQuestionnaire()
        events.clear()
        val error = RxError.FeatureUnavailable("webview")
        flow.questionnaireFailed(error)
        assertEquals(StorefrontStep.UNAVAILABLE, flow.state.step)
        assertEquals(listOf(RxStorefrontEvent.Failed(error)), events)
    }

    @Test
    fun detailsAreCheckedBeforeTheAddress() {
        storefront.configurator = { exampleConfigurator(profileFields = listOf(DATE_OF_BIRTH_FIELD, INSURANCE_FIELD)) }
        val flow = flow().atDetails()
        flow.setProfile("date_of_birth", today.minusYears(16).toString())
        flow.continueDetails()
        assertEquals(StorefrontStep.DETAILS, flow.state.step)
        assertEquals(
            mapOf(profileFieldKey("date_of_birth") to FieldProblem.TOO_YOUNG, profileFieldKey("insurance_company") to FieldProblem.REQUIRED),
            flow.state.problems,
        )
        assertTrue(flow.back())
        assertEquals("back from the details is the questionnaire", StorefrontStep.QUESTIONNAIRE, flow.state.step)
    }

    @Test
    fun theAddressIsCheckedAndThePatientsOwnMailboxIsNoPharmacy() {
        val flow = flow().atAddress()
        flow.setAddress(FIRST_NAME, "J")
        flow.setPharmacyEmail("Patient+pharmacy@example.com")
        flow.continueAddress()
        assertEquals(StorefrontStep.ADDRESS, flow.state.step)
        assertEquals(FieldProblem.NAME_TOO_SHORT, flow.state.problems[FIRST_NAME])
        assertEquals(FieldProblem.OWN_ADDRESS, flow.state.problems[PHARMACY_EMAIL_FIELD])
        assertEquals(FieldProblem.REQUIRED, flow.state.problems[CITY])
        assertTrue(flow.back())
        assertEquals(StorefrontStep.DETAILS, flow.state.step)
    }

    @Test
    fun aRequiredTextMustBeConfirmedBeforeThePayment() {
        val flow = flow().atReview()
        flow.pay()
        assertEquals(mapOf(acknowledgmentKey("acknowledgment-text-0001") to FieldProblem.NOT_CONFIRMED), flow.state.problems)
        assertEquals(emptyList<StorefrontRequest>(), storefront.submitted)
        assertTrue(flow.back())
        assertEquals(StorefrontStep.ADDRESS, flow.state.step)
    }

    @Test
    fun payingSubmitsExactlyWhatThePatientEnteredAndOpensThePaymentPage() {
        val flow = flow().atReview()
        flow.toggleAcknowledgment("acknowledgment-text-0002")
        flow.toggleAcknowledgment("acknowledgment-text-0002")
        flow.toggleAcknowledgment("acknowledgment-text-0001")
        events.clear()
        flow.pay()
        scope.runCurrent()
        assertEquals(
            listOf(
                StorefrontRequest(
                    verificationToken = VERIFICATION,
                    questionnaireAnswers = ANSWERS,
                    pharmacyEmail = "pharmacy@example.org",
                    deliveryAddress = StorefrontAddress("Example", "Patient", "street-placeholder", "1", "00000", "city-placeholder", "DE"),
                    lines = emptyList(),
                    acceptedTextUids = listOf("acknowledgment-text-0001"),
                    profileFields = mapOf("insurance_company" to "Example Insurance"),
                ),
            ),
            storefront.submitted,
        )
        assertEquals(StorefrontStep.PAYMENT, flow.state.step)
        assertEquals(CHECKOUT, flow.paymentPage)
        assertEquals(RxStorefrontEvent.Submitted, events.first())
        flow.paymentOpened()
        assertNull(flow.paymentPage)
        flow.openPaymentAgain()
        assertEquals(CHECKOUT, flow.paymentPage)
        assertFalse("system back after paying is the app's", flow.back())
    }

    @Test
    fun aSubmittedRequestDropsWhatThePatientEntered() {
        val flow = flow().atPayment()
        val state = flow.state
        assertEquals(StorefrontStep.PAYMENT, state.step)
        assertEquals("", state.email)
        assertNull(state.verifiedEmail)
        assertEquals(emptyMap<String, String>(), state.profile)
        assertEquals(AddressDraft(), state.address)
        assertEquals("", state.pharmacyEmail)
    }

    @Test
    fun aCheckoutAddressThatIsNotHttpsIsNotOpened() {
        for (url in listOf("http://payments.example.com/checkout/0001", "javascript:alert(1)", "intent://payments#Intent;end", "https://", "file:///sdcard/x.html")) {
            storefront.submit = { SubmittedRequest(url, TRACKING) }
            storefront.kept = null
            val flow = flow().atPayment()
            assertEquals(url, StorefrontStep.PAYMENT, flow.state.step)
            assertNull(url, flow.paymentPage)
            assertEquals(url, StorefrontNotice.PAYMENT_PAGE_FAILED, flow.state.notice)
            flow.openPaymentAgain()
            assertNull(url, flow.paymentPage)
            assertEquals(url, StorefrontStep.PAYMENT, flow.state.step)
        }
    }

    @Test
    fun aPlainHttpPageOpensOnlyOnTheTestApisOwnOrigin() {
        val cases = listOf(
            Triple("http://10.0.2.2:8787/s/storefront", "http://10.0.2.2:8787/s/storefront/pay/tracking-token-0001", true),
            Triple("http://10.0.2.2:8787/s/storefront", "http://10.0.2.2:9999/s/storefront/pay/tracking-token-0001", false),
            Triple("http://10.0.2.2:8787/s/storefront", "http://example.com/pay", false),
            Triple("https://api.rxscale.com", "http://api.rxscale.com/pay", false),
        )
        for ((api, url, opens) in cases) {
            storefront.submit = { SubmittedRequest(url, TRACKING) }
            storefront.kept = null
            val flow = flow(apiBaseUrl = api).atPayment()
            assertEquals("$api $url", StorefrontStep.PAYMENT, flow.state.step)
            assertEquals("$api $url", if (opens) url else null, flow.paymentPage)
        }
    }

    @Test
    fun aRefusedRequestGoesBackToWhereThePatientCanFixIt() {
        data class Case(val error: RxError, val step: StorefrontStep, val notice: StorefrontNotice?, val problems: Map<String, FieldProblem>)
        for (case in listOf(
            Case(RxError.NotFound(), StorefrontStep.EMAIL, StorefrontNotice.CONFIRMATION_EXPIRED, emptyMap()),
            Case(RxError.Validation(mapOf("delivery_address.zip_code" to listOf("Shorter than minimum length 1.")), emptyList()), StorefrontStep.ADDRESS, null, mapOf(ZIP_CODE to FieldProblem.NOT_ACCEPTED)),
            Case(RxError.Validation(mapOf("pharmacy_email" to listOf("Pharmacy email address is not a valid address.")), emptyList()), StorefrontStep.ADDRESS, null, mapOf(PHARMACY_EMAIL_FIELD to FieldProblem.NOT_ACCEPTED)),
            Case(RxError.Validation(mapOf("profile_fields.insurance_company" to listOf("Longer than maximum length 255.")), emptyList()), StorefrontStep.DETAILS, null, mapOf(profileFieldKey("insurance_company") to FieldProblem.NOT_ACCEPTED)),
            Case(RxError.Validation(mapOf("profile_fields" to listOf("Not a valid mapping type.")), emptyList()), StorefrontStep.DETAILS, StorefrontNotice.REQUEST_REFUSED, emptyMap()),
            Case(RxError.Validation(emptyMap(), listOf("A prescription request can only be submitted from the age of 18.")), StorefrontStep.REVIEW, StorefrontNotice.REQUEST_REFUSED, emptyMap()),
            Case(RxError.Validation(emptyMap(), listOf("Request body too large")), StorefrontStep.REVIEW, StorefrontNotice.TOO_LARGE, emptyMap()),
            Case(RxError.Validation(emptyMap(), listOf("This storefront cannot take payments right now")), StorefrontStep.REVIEW, StorefrontNotice.CANNOT_PAY, emptyMap()),
            Case(RxError.RateLimited(null), StorefrontStep.REVIEW, StorefrontNotice.RATE_LIMITED, emptyMap()),
            Case(RxError.Network(IOException("offline")), StorefrontStep.REVIEW, StorefrontNotice.OFFLINE, emptyMap()),
            Case(RxError.Server(502), StorefrontStep.REVIEW, StorefrontNotice.SERVER, emptyMap()),
        )) {
            storefront.submit = { throw case.error }
            val flow = flow().atReview()
            flow.toggleAcknowledgment("acknowledgment-text-0001")
            flow.pay()
            scope.runCurrent()
            assertEquals("${case.error}", case.step, flow.state.step)
            assertEquals("${case.error}", case.notice, flow.state.notice)
            assertEquals("${case.error}", case.problems, flow.state.problems)
            assertFalse("${case.error}", flow.state.busy)
            assertNull("${case.error}", flow.paymentPage)
        }
    }

    @Test
    fun aRequestRefusedForNoFieldLoadsTheStorefrontAgainForNewTexts() {
        storefront.submit = { throw RxError.Validation(emptyMap(), listOf("The following acknowledgments must be accepted: review_not_prescription")) }
        val flow = flow().atReview()
        flow.toggleAcknowledgment("acknowledgment-text-0001")
        flow.toggleAcknowledgment("acknowledgment-text-0002")
        storefront.configurator = {
            exampleConfigurator(
                acknowledgments = listOf(
                    StorefrontAcknowledgment("review_not_prescription", true, "acknowledgment-text-0003", 4, "The new wording."),
                    StorefrontAcknowledgment("product_news", false, "acknowledgment-text-0002", 1, "Send me news about Example Shop."),
                ),
            )
        }
        flow.pay()
        scope.runCurrent()
        assertEquals(2, storefront.configuratorReads)
        assertEquals("acknowledgment-text-0003", flow.state.configurator?.acknowledgments?.first()?.textUid)
        assertEquals("a confirmation of a replaced text is dropped", setOf("acknowledgment-text-0002"), flow.state.accepted)
        assertEquals(StorefrontStep.REVIEW, flow.state.step)
    }

    @Test
    fun aSecondTapWhileTheRequestIsSentSendsNothingAndBackWaits() {
        val answer = CompletableDeferred<SubmittedRequest>()
        storefront.submit = { answer.await() }
        val flow = flow().atReview()
        flow.toggleAcknowledgment("acknowledgment-text-0001")
        flow.pay()
        flow.pay()
        assertTrue(flow.state.busy)
        assertTrue("back is held while the request is sent", flow.back())
        assertEquals(StorefrontStep.REVIEW, flow.state.step)
        assertEquals(1, storefront.submitted.size)
        answer.complete(SubmittedRequest(CHECKOUT, TRACKING))
        scope.runCurrent()
        assertEquals(StorefrontStep.PAYMENT, flow.state.step)
    }

    @Test
    fun aRequestThatIsPaidMovesOnToItsStatusWhenThePatientComesBack() {
        storefront.statuses.addAll(listOf(StorefrontStatus.AWAITING_PAYMENT, StorefrontStatus.AWAITING_REVIEW))
        val flow = flow().atPayment()
        assertEquals(StorefrontStep.PAYMENT, flow.state.step)
        assertEquals(listOf(TRACKING), storefront.statusReads)
        // The payment page covers the app; the patient pays and closes it.
        foreground.value = false
        scope.advanceTimeBy(60_000)
        assertEquals("nothing is read while the page is open", 1, storefront.statusReads.size)
        foreground.value = true
        scope.runCurrent()
        assertEquals(StorefrontStep.STATUS, flow.state.step)
        assertEquals(StorefrontStatus.AWAITING_REVIEW, flow.state.status?.status)
        assertEquals(
            listOf(RxStorefrontEvent.StatusChanged(StorefrontStatus.AWAITING_PAYMENT), RxStorefrontEvent.StatusChanged(StorefrontStatus.AWAITING_REVIEW)),
            events.filterIsInstance<RxStorefrontEvent.StatusChanged>(),
        )
    }

    @Test
    fun aStatusIsReportedOncePerState() {
        storefront.statuses.addAll(listOf(StorefrontStatus.AWAITING_PAYMENT, StorefrontStatus.AWAITING_PAYMENT, StorefrontStatus.AWAITING_PAYMENT, StorefrontStatus.SIGNED))
        flow().atPayment()
        scope.advanceTimeBy(12_001)
        assertEquals(
            listOf(RxStorefrontEvent.StatusChanged(StorefrontStatus.AWAITING_PAYMENT), RxStorefrontEvent.StatusChanged(StorefrontStatus.SIGNED)),
            events.filterIsInstance<RxStorefrontEvent.StatusChanged>(),
        )
    }

    @Test
    fun aFailedPaymentShowsItsStatus() {
        storefront.statuses += StorefrontStatus.PAYMENT_FAILED
        val flow = flow().atPayment()
        assertEquals(StorefrontStep.STATUS, flow.state.step)
        assertEquals(StorefrontStatus.PAYMENT_FAILED, flow.state.status?.status)
    }

    @Test
    fun aStateThisVersionDoesNotKnowKeepsTheFlowGoing() {
        storefront.kept = KeptRequest(TRACKING, null)
        storefront.statuses.addAll(listOf(StorefrontStatus.UNKNOWN, StorefrontStatus.SIGNED))
        val flow = flow()
        assertEquals(StorefrontStep.STATUS, flow.state.step)
        assertEquals(StorefrontStatus.UNKNOWN, flow.state.status?.status)
        assertNull(flow.state.statusProblem)
        assertTrue(events.none { it is RxStorefrontEvent.Failed })
        scope.advanceTimeBy(60_001)
        assertEquals(StorefrontStatus.SIGNED, flow.state.status?.status)
    }

    @Test
    fun aFailedReadKeepsTheStatusShownAndSaysItIsNotCurrent() {
        storefront.kept = KeptRequest(TRACKING, null)
        storefront.statuses.addAll(listOf(StorefrontStatus.IN_REVIEW, RxError.Network(IOException("offline")), StorefrontStatus.IN_REVIEW))
        val flow = flow()
        scope.advanceTimeBy(60_001)
        assertEquals(StorefrontStatus.IN_REVIEW, flow.state.status?.status)
        assertEquals(StatusProblem.STALE, flow.state.statusProblem)
        scope.advanceTimeBy(60_000)
        assertNull(flow.state.statusProblem)
    }

    @Test
    fun anUnknownTrackingTokenSaysTheRequestCannotBeShownAndANewRequestCanStart() {
        storefront.kept = KeptRequest(TRACKING, null)
        storefront.statuses += RxError.NotFound()
        val flow = flow()
        assertEquals(StorefrontStep.STATUS, flow.state.step)
        assertEquals(StatusProblem.NOT_FOUND, flow.state.statusProblem)
        flow.newRequest()
        scope.runCurrent()
        assertEquals(StorefrontStep.EMAIL, flow.state.step)
        assertEquals(1, storefront.statusReads.size)
    }

    @Test
    fun aStatusThatCannotBeReadOffersToTryAgain() {
        storefront.kept = KeptRequest(TRACKING, null)
        storefront.statuses.addAll(listOf(RxError.Server(200), StorefrontStatus.SIGNED))
        val flow = flow()
        assertEquals(StatusProblem.FAILED, flow.state.statusProblem)
        flow.tryAgain()
        scope.runCurrent()
        assertEquals(StorefrontStatus.SIGNED, flow.state.status?.status)
        assertNull(flow.state.statusProblem)
    }

    @Test
    fun aNewRequestKeepsTheResendWaitForTheAddressTheLastCodeWentTo() {
        storefront.statuses += StorefrontStatus.SIGNED
        val flow = flow().atPayment()
        pass(20.seconds)
        flow.newRequest()
        scope.runCurrent()
        assertEquals(StorefrontStep.EMAIL, flow.state.step)
        assertEquals(PATIENT_EMAIL, flow.state.resendWaitFor)
        assertEquals(40, flow.state.sendWaitSeconds(PATIENT_EMAIL))

        flow.setEmail("other@example.com")
        flow.sendCode()
        assertEquals("another address gets its code at once", StorefrontStep.CODE, flow.state.step)
        assertEquals(listOf(PATIENT_EMAIL, "other@example.com"), storefront.codeRequests)
    }

    @Test
    fun aNewRequestAfterAFinishedOneStartsFromAnEmptyForm() {
        storefront.statuses += StorefrontStatus.SIGNED
        val flow = flow().atPayment()
        flow.newRequest()
        scope.runCurrent()
        assertEquals(StorefrontStep.EMAIL, flow.state.step)
        assertNull(flow.state.status)
        val reads = storefront.statusReads.size
        scope.advanceTimeBy(600_000)
        assertEquals("the old request is not read any more", reads, storefront.statusReads.size)
    }

    @Test
    fun releasingStopsTheReadsAndDropsTheEntries() {
        storefront.kept = KeptRequest(TRACKING, null)
        val flow = flow()
        flow.release()
        scope.advanceTimeBy(600_000)
        assertEquals(1, storefront.statusReads.size)
        assertEquals(StorefrontState().copy(step = flow.state.step), flow.state.copy(configurator = null, status = null))
    }

    @Test
    fun systemBackOnThePaymentStepLeavesAndTheNextScreenOffersThePaymentPageAgain() {
        val flow = flow().atPayment()
        flow.paymentOpened()
        assertFalse("system back on the payment step is the app's", flow.back())
        flow.release()
        // The screen opens again, or the app's process ended meanwhile: a new flow over the kept request.
        val again = flow()
        assertEquals(StorefrontStep.STATUS, again.state.step)
        assertEquals(StorefrontStatus.AWAITING_PAYMENT, again.state.status?.status)
        assertTrue(again.state.canPayAgain)
        assertNull(again.paymentPage)
        again.openPaymentAgain()
        assertEquals(CHECKOUT, again.paymentPage)
        assertEquals(0, storefront.checkoutDrops)
    }

    @Test
    fun aReadThatSaysAnythingButAwaitingPaymentDropsTheKeptPaymentPage() {
        storefront.kept = KeptRequest(TRACKING, CHECKOUT)
        storefront.statuses.addAll(listOf(StorefrontStatus.AWAITING_PAYMENT, StorefrontStatus.AWAITING_REVIEW, StorefrontStatus.IN_REVIEW))
        val flow = flow()
        assertTrue(flow.state.canPayAgain)
        scope.advanceTimeBy(4_001)
        assertEquals(StorefrontStatus.AWAITING_REVIEW, flow.state.status?.status)
        assertFalse(flow.state.canPayAgain)
        assertEquals(KeptRequest(TRACKING, null), storefront.kept)
        flow.openPaymentAgain()
        assertNull(flow.paymentPage)
        scope.advanceTimeBy(15_001)
        assertEquals("dropped once", 1, storefront.checkoutDrops)

        // On the payment step, and for a request the API no longer knows.
        storefront.kept = null
        storefront.statuses.addAll(listOf(StorefrontStatus.AWAITING_PAYMENT, StorefrontStatus.SIGNED))
        val paying = flow().atPayment()
        assertEquals(StorefrontStep.PAYMENT, paying.state.step)
        assertEquals(KeptRequest(TRACKING, CHECKOUT), storefront.kept)
        scope.advanceTimeBy(4_001)
        assertEquals(StorefrontStep.STATUS, paying.state.step)
        assertEquals(KeptRequest(TRACKING, null), storefront.kept)
        storefront.kept = KeptRequest(TRACKING, CHECKOUT)
        storefront.statuses.clear()
        storefront.statuses += RxError.NotFound()
        val unknown = flow()
        assertEquals(StatusProblem.NOT_FOUND, unknown.state.statusProblem)
        assertFalse(unknown.state.canPayAgain)
        assertEquals(KeptRequest(TRACKING, null), storefront.kept)
    }

    @Test
    fun aKeptRequestWithoutItsPaymentPageOffersNone() {
        storefront.kept = KeptRequest(TRACKING, null)
        val flow = flow()
        assertEquals(StorefrontStatus.AWAITING_PAYMENT, flow.state.status?.status)
        assertFalse(flow.state.canPayAgain)
        flow.openPaymentAgain()
        assertNull(flow.paymentPage)
    }

    @Test
    fun aRequestThatIsNotFinishedCannotBeReplacedByANewOne() {
        for (status in listOf(StorefrontStatus.AWAITING_PAYMENT, StorefrontStatus.AWAITING_REVIEW, StorefrontStatus.IN_REVIEW, StorefrontStatus.NEEDS_ATTENTION, StorefrontStatus.UNKNOWN)) {
            storefront.kept = KeptRequest(TRACKING, CHECKOUT)
            storefront.statuses.clear()
            storefront.statuses += status
            val flow = flow()
            flow.newRequest()
            scope.runCurrent()
            assertEquals("$status", StorefrontStep.STATUS, flow.state.step)
            assertEquals("$status", status, flow.state.status?.status)
            flow.release()
        }
        // A status that could not be read offers to try again, not a new request.
        storefront.statuses.clear()
        storefront.statuses.addAll(listOf(RxError.Server(200)))
        val failed = flow()
        assertEquals(StatusProblem.FAILED, failed.state.statusProblem)
        failed.newRequest()
        scope.runCurrent()
        assertEquals(StorefrontStep.STATUS, failed.state.step)
        assertEquals(0, storefront.configuratorReads)
    }

    @Test
    fun eventsWaitWhileTheScreenIsRecreatedAndAreDroppedAfterItLeft() {
        val flow = flow().atCode()
        events.clear()
        flow.leave(forConfigurationChange = true)
        flow.setCode("042137")
        flow.confirmCode()
        assertEquals(emptyList<RxStorefrontEvent>(), events)
        val recreated = mutableListOf<RxStorefrontEvent>()
        flow.listen { recreated += it }
        assertEquals(listOf(RxStorefrontEvent.Verified), recreated)
        flow.leave(forConfigurationChange = false)
        flow.collectAnswers(ANSWERS)
        flow.questionnaireCompleted()
        assertEquals(listOf(RxStorefrontEvent.Verified), recreated)
    }
}
