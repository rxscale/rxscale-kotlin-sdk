package com.rxscale.patient.storefront

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertiesAndroid
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import com.rxscale.patient.core.RxColors
import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxLogo
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleConfiguration
import com.rxscale.patient.core.RxStorefrontAddress
import com.rxscale.patient.core.RxTheme
import com.rxscale.patient.questionnaire.RxQuestionnaireResult
import com.rxscale.patient.ui.RxScaleTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds

private const val SLUG = "example-shop"
private const val KEY = "storefront-key-0001"
private const val BASE = "/v1/storefront/$SLUG"

/** The configurator the scripted server answers. */
internal const val CONFIGURATOR_JSON = """{"slug":"example-shop","display_name":"Example Shop","support_email":"support@example.com","continue_url":null,"payment_mode":"test",
"review_fee":{"amount":2900,"currency":"EUR"},
"questionnaire":{"model":{"pages":[{"name":"about_you","elements":[{"type":"text","name":"height_cm","title":"Your height in cm","isRequired":true}]}]},"theme":null},
"acknowledgments":[{"acknowledgment_key":"review_not_prescription","is_required":true,"acknowledgment_text_uid":"acknowledgment-text-0001","version":3,"body":"You pay for a doctor's review. The doctor may decline the request."}],
"profile_fields":[{"field_key":"insurance_company","field_name":"Health insurance","field_type":"string"}]}"""

/** A storefront server: each route answers its queue of responses, the last one again when it runs out. */
internal class StorefrontServer : AutoCloseable {
    private val server = MockWebServer()
    private val answers = HashMap<String, ArrayDeque<MockResponse>>()
    val requests = CopyOnWriteArrayList<RecordedRequest>()

    fun answer(route: String, status: Int, body: String) {
        val response = MockResponse.Builder().code(status).setHeader("Content-Type", "application/json").body(body).build()
        synchronized(answers) { answers.getOrPut(route) { ArrayDeque() } += response }
    }

    /** [route] answers only this from now on. */
    fun answerOnly(route: String, status: Int, body: String) {
        synchronized(answers) { answers.remove(route) }
        answer(route, status, body)
    }

    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val route = "${request.method} ${request.url.encodedPath}"
                return synchronized(answers) {
                    val queue = answers[route]
                    if (queue != null && queue.size > 1) queue.removeFirst() else queue?.firstOrNull()
                } ?: MockResponse.Builder().code(404).body("""{"error":"Resource not found"}""").build()
            }
        }
        server.start()
    }

    /** [path] on this server, which serves the test API's own origin. */
    fun url(path: String): String = server.url(path).toString()

    fun calls(tokens: TrackingTokenStore = MemoryTrackingTokens()): StorefrontCalls =
        StorefrontClient(RxHttpClient(server.url("/").toString(), null), RxStorefrontAddress(SLUG, KEY), tokens, io = Dispatchers.IO).calls()

    fun bodyOf(route: String): JsonObject = Json.parseToJsonElement(requests.last { "${it.method} ${it.url.encodedPath}" == route }.body!!.utf8()).jsonObject

    override fun close() {
        server.close()
    }
}

/** The questionnaire step in tests: "Done" submits [ANSWERS] and completes, "Close" cancels. */
@Composable
internal fun FakeQuestionnaire(submit: suspend (JsonObject) -> String, onResult: (RxQuestionnaireResult) -> Unit) {
    val scope = rememberCoroutineScope()
    Button(onClick = { scope.launch { onResult(RxQuestionnaireResult.Completed(submit(ANSWERS))) } }, modifier = Modifier.testTag("fake_questionnaire_done")) {
        Text("Done")
    }
    Button(onClick = { onResult(RxQuestionnaireResult.Cancelled) }, modifier = Modifier.testTag("fake_questionnaire_close")) {
        Text("Close")
    }
}

/** The storefront flow against a scripted server, through the real client, in real time with short intervals. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StorefrontViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val server = StorefrontServer()
    private val events = CopyOnWriteArrayList<RxStorefrontEvent>()
    private val opened = CopyOnWriteArrayList<String>()
    private val foreground = MutableStateFlow(true)
    private val timings = StatusTimings(awaitingPayment = 200.milliseconds, awaitingReview = 200.milliseconds, later = 200.milliseconds, maxBackoff = 400.milliseconds)

    private val rx = RxScale(
        app,
        RxScaleConfiguration(
            environment = RxEnvironment.custom("https://api.example.com"),
            storefront = RxStorefrontAddress(SLUG, KEY),
            theme = RxTheme(colors = RxColors(primary = 0xFF0B5FFF.toInt()), logo = RxLogo(android.R.drawable.star_big_on, contentDescription = "Example Health")),
        ),
    )

    @Before
    fun startServer() {
        server.answer("GET $BASE/configurator", 200, CONFIGURATOR_JSON)
        server.answer("POST $BASE/verifications", 202, """{"status":"accepted"}""")
        server.answer("POST $BASE/verifications/confirm", 200, """{"status":"verified","email":"patient@example.com","verification_token":"verification-token-0001"}""")
        server.answer("POST $BASE/requests", 201, """{"status":"awaiting_payment","checkout_url":"$CHECKOUT","tracking_token":"$TRACKING"}""")
        server.start()
    }

    @After
    fun stopServer() {
        server.close()
    }

    private fun content(calls: StorefrontCalls = server.calls(), modifier: Modifier = Modifier, rx: RxScale = this.rx): @Composable () -> Unit = {
        StorefrontView(
            rx = rx,
            onEvent = { events += it },
            calls = { calls },
            modifier = modifier,
            foreground = { foreground },
            timings = timings,
            today = { TODAY },
            openPage = { _: Context, url: String ->
                opened += url
                true
            },
            questionnaire = { _, submit, onResult -> FakeQuestionnaire(submit, onResult) },
        )
    }

    private fun show(calls: StorefrontCalls = server.calls(), modifier: Modifier = Modifier) {
        compose.setContent(content(calls, modifier))
    }

    private fun exists(tag: String): Boolean = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun awaitTag(tag: String) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            exists(tag)
        }
    }

    private fun node(tag: String): SemanticsNodeInteraction = compose.onNodeWithTag(tag)

    /** Scrolled into view when it is in the step's scrolling form; the questionnaire step does not scroll. */
    private fun SemanticsNodeInteraction.inView(): SemanticsNodeInteraction = try {
        performScrollTo()
    }
    catch (_: AssertionError) {
        this
    }

    private fun type(tag: String, text: String) {
        node(tag).inView().performTextInput(text)
    }

    private fun tap(tag: String) {
        node(tag).inView().performClick()
    }

    private fun walkToTheReview() {
        awaitTag(StorefrontTags.state(StorefrontStep.EMAIL))
        type(StorefrontTags.EMAIL, PATIENT_EMAIL)
        tap(StorefrontTags.SEND_CODE)
        awaitTag(StorefrontTags.state(StorefrontStep.CODE))
        type(StorefrontTags.CODE, "042137")
        tap(StorefrontTags.CONFIRM)
        awaitTag("fake_questionnaire_done")
        tap("fake_questionnaire_done")
        awaitTag(StorefrontTags.state(StorefrontStep.DETAILS))
        type(StorefrontTags.profile("insurance_company"), "Example Insurance")
        tap(StorefrontTags.CONTINUE)
        awaitTag(StorefrontTags.state(StorefrontStep.ADDRESS))
        type(StorefrontTags.address(FIRST_NAME), "Example")
        type(StorefrontTags.address(LAST_NAME), "Patient")
        type(StorefrontTags.address(STREET), "street-placeholder")
        type(StorefrontTags.address(HOUSE_NUMBER), "1")
        type(StorefrontTags.address(ZIP_CODE), "00000")
        type(StorefrontTags.address(CITY), "city-placeholder")
        type(StorefrontTags.PHARMACY_EMAIL, "pharmacy@example.org")
        tap(StorefrontTags.CONTINUE)
        awaitTag(StorefrontTags.state(StorefrontStep.REVIEW))
    }

    @Test
    fun aPatientGoesFromTheEmailToThePaidRequestsStatus() {
        server.answer("GET $BASE/requests/$TRACKING", 200, """{"status":"awaiting_payment","submitted_at":1800000000,"destination_pharmacy_email":"pharmacy@example.org","change":"allowed"}""")
        server.answer("GET $BASE/requests/$TRACKING", 200, """{"status":"in_review","submitted_at":1800000000,"destination_pharmacy_email":"pharmacy@example.org","change":"allowed"}""")
        show()
        walkToTheReview()
        tap(StorefrontTags.acknowledgment(0))
        tap(StorefrontTags.PAY)
        awaitTag(StorefrontTags.state(StorefrontStep.PAYMENT))
        compose.waitUntil(5_000) { opened.isNotEmpty() }
        assertEquals(listOf(CHECKOUT), opened.toList())

        val body = server.bodyOf("POST $BASE/requests")
        assertEquals(
            Json.parseToJsonElement(
                """{"verification_token":"verification-token-0001","questionnaire_answers":{"height_cm":"172"},"pharmacy_email":"pharmacy@example.org",
                "delivery_address":{"first_name":"Example","last_name":"Patient","street":"street-placeholder","house_number":"1","zip_code":"00000","city":"city-placeholder","country":"DE"},
                "lines":[],"accepted_text_uids":["acknowledgment-text-0001"],"profile_fields":{"insurance_company":"Example Insurance"}}""",
            ),
            body,
        )
        assertTrue(server.requests.all { it.headers["X-Storefront-Key"] == KEY })

        // The patient pays in the browser and closes it.
        foreground.value = false
        foreground.value = true
        awaitTag(StorefrontTags.state(StorefrontStep.STATUS))
        compose.waitUntil(5_000) { events.contains(RxStorefrontEvent.StatusChanged(StorefrontStatus.IN_REVIEW)) }
        assertEquals(
            listOf(
                RxStorefrontEvent.Verified,
                RxStorefrontEvent.Submitted,
                RxStorefrontEvent.StatusChanged(StorefrontStatus.AWAITING_PAYMENT),
                RxStorefrontEvent.StatusChanged(StorefrontStatus.IN_REVIEW),
            ),
            events.toList(),
        )
        awaitTag(StorefrontTags.DESTINATION)
    }

    @Test
    fun aTagTheAppGivesTheScreenDoesNotReplaceTheStepsTag() {
        show(modifier = Modifier.testTag("app_storefront"))
        awaitTag(StorefrontTags.state(StorefrontStep.EMAIL))
        assertTrue(exists("app_storefront"))
    }

    @Test
    fun eachStepsTitleIsAHeadingAndEachFieldOneElementWithItsLabelAndProblem() {
        show()
        awaitTag(StorefrontTags.state(StorefrontStep.EMAIL))
        val title = node(StorefrontTags.TITLE).fetchSemanticsNode()
        assertTrue(title.config.contains(SemanticsProperties.Heading))
        tap(StorefrontTags.SEND_CODE)
        compose.waitForIdle()
        val field = node(StorefrontTags.EMAIL).fetchSemanticsNode().config
        assertEquals("Fill in this field.", field.getOrNull(SemanticsProperties.Error))
        val texts = field.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + field.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
        assertTrue("the field holds its label: $texts", "Email address" in texts.joinToString(" "))
    }

    @Test
    fun aTextToConfirmIsOneCheckboxElementWithItsTextAndProblem() {
        show()
        walkToTheReview()
        tap(StorefrontTags.PAY)
        compose.waitForIdle()
        val box = node(StorefrontTags.acknowledgment(0)).fetchSemanticsNode().config
        assertEquals(Role.Checkbox, box.getOrNull(SemanticsProperties.Role))
        assertEquals("Confirm this to continue.", box.getOrNull(SemanticsProperties.Error))
        val text = box.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        assertTrue(text, "You pay for a doctor's review." in text && "(required)" in text)
        assertTrue("nothing was sent", server.requests.none { it.url.encodedPath == "$BASE/requests" })
    }

    @Test
    fun systemBackGoesBackOneStepAndOnTheFirstStepIsTheApps() {
        show()
        awaitTag(StorefrontTags.state(StorefrontStep.EMAIL))
        type(StorefrontTags.EMAIL, PATIENT_EMAIL)
        tap(StorefrontTags.SEND_CODE)
        awaitTag(StorefrontTags.state(StorefrontStep.CODE))
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        awaitTag(StorefrontTags.state(StorefrontStep.EMAIL))
        assertTrue("the back button shows only with a step to go back to", !exists(StorefrontTags.BACK))
        assertTrue(!compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())
    }

    @Test
    fun theQuestionnairesCloseGoesBackToTheEmail() {
        show()
        awaitTag(StorefrontTags.state(StorefrontStep.EMAIL))
        type(StorefrontTags.EMAIL, PATIENT_EMAIL)
        tap(StorefrontTags.SEND_CODE)
        awaitTag(StorefrontTags.state(StorefrontStep.CODE))
        type(StorefrontTags.CODE, "042137")
        tap(StorefrontTags.CONFIRM)
        awaitTag("fake_questionnaire_close")
        tap("fake_questionnaire_close")
        awaitTag(StorefrontTags.state(StorefrontStep.EMAIL))
    }

    @Test
    fun aRotationKeepsWhatThePatientEnteredAndReportsNothingAgain() {
        val calls = server.calls()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent(content = content(calls)) }
            awaitTag(StorefrontTags.state(StorefrontStep.EMAIL))
            type(StorefrontTags.EMAIL, PATIENT_EMAIL)
            tap(StorefrontTags.SEND_CODE)
            awaitTag(StorefrontTags.state(StorefrontStep.CODE))
            type(StorefrontTags.CODE, "042137")
            tap(StorefrontTags.CONFIRM)
            awaitTag("fake_questionnaire_done")
            compose.waitUntil(5_000) { events.isNotEmpty() }
            scenario.recreate()
            scenario.onActivity { it.setContent(content = content(calls)) }
            awaitTag("fake_questionnaire_done")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(RxStorefrontEvent.Verified), events.toList())
            assertEquals("the storefront is read once", 1, server.requests.count { it.url.encodedPath == "$BASE/configurator" })
        }
    }

    @Test
    fun aTestPaymentPageOnTheConfiguredApisOwnOriginOpens() {
        // A plain-http test API, as the demo's: its own origin may serve the payment page.
        val page = server.url("/s/storefront/pay/$TRACKING")
        server.answerOnly("POST $BASE/requests", 201, """{"status":"awaiting_payment","checkout_url":"$page","tracking_token":"$TRACKING"}""")
        val testApi = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom(server.url("/s/storefront")), storefront = RxStorefrontAddress(SLUG, KEY)))
        compose.setContent(content(rx = testApi))
        walkToTheReview()
        tap(StorefrontTags.acknowledgment(0))
        tap(StorefrontTags.PAY)
        awaitTag(StorefrontTags.state(StorefrontStep.PAYMENT))
        compose.waitUntil(5_000) { opened.isNotEmpty() }
        assertEquals(listOf(page), opened.toList())
    }

    @Test
    fun aKeptPaymentPageOpensAgainFromTheStatusUntilTheRequestIsPaid() {
        val tokens = MemoryTrackingTokens()
        val calls = server.calls(tokens)
        server.answer("GET $BASE/requests/$TRACKING", 200, """{"status":"awaiting_payment","submitted_at":1800000000,"destination_pharmacy_email":"pharmacy@example.org","change":"allowed"}""")
        var shown by mutableStateOf(true)
        compose.setContent {
            if (shown) {
                content(calls)()
            }
        }
        walkToTheReview()
        tap(StorefrontTags.acknowledgment(0))
        tap(StorefrontTags.PAY)
        awaitTag(StorefrontTags.state(StorefrontStep.PAYMENT))
        compose.waitUntil(5_000) { opened.isNotEmpty() }
        assertFalse("system back on the payment step is the app's", compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())

        // The app's back leaves the screen; later the patient opens it again.
        foreground.value = false
        shown = false
        compose.waitForIdle()
        shown = true
        foreground.value = true
        awaitTag(StorefrontTags.state(StorefrontStep.STATUS))
        awaitTag(StorefrontTags.OPEN_PAYMENT)
        tap(StorefrontTags.OPEN_PAYMENT)
        compose.waitUntil(5_000) { opened.size == 2 }
        assertEquals(listOf(CHECKOUT, CHECKOUT), opened.toList())

        // The patient pays this time: the page is offered no more, nor kept.
        server.answer("GET $BASE/requests/$TRACKING", 200, """{"status":"awaiting_review","submitted_at":1800000000,"destination_pharmacy_email":"pharmacy@example.org","change":"allowed"}""")
        foreground.value = false
        foreground.value = true
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !exists(StorefrontTags.OPEN_PAYMENT)
        }
        compose.waitUntil(5_000) { tokens.read(SLUG)?.checkoutUrl == null }
        assertEquals(TRACKING, tokens.read(SLUG)?.trackingToken)
    }

    private fun showScreen(state: () -> StorefrontState) {
        compose.setContent {
            RxScaleTheme(rx) {
                StorefrontScreen(state(), StorefrontActions(), canGoBack = false)
            }
        }
        compose.waitForIdle()
    }

    private fun announcement() = compose.onNodeWithTag(StorefrontTags.ANNOUNCEMENT, useUnmergedTree = true).fetchSemanticsNode()

    @Test
    fun aChangeOfStatusIsAnnouncedByOneNodeThatStaysFromStepToStep() {
        var state by mutableStateOf(StorefrontState(step = StorefrontStep.PAYMENT, configurator = exampleConfigurator(), status = requestStatus(StorefrontStatus.AWAITING_PAYMENT)))
        showScreen { state }
        val before = announcement()
        assertEquals(LiveRegionMode.Polite, before.config.getOrNull(SemanticsProperties.LiveRegion))
        assertEquals(listOf("Waiting for your payment"), before.config.getOrNull(SemanticsProperties.ContentDescription))
        assertTrue("it draws nothing in the way", before.boundsInRoot.height <= 4f && before.boundsInRoot.width <= 4f)

        // Paid: the status step takes the payment step's place, and the same node says so.
        state = StorefrontState(step = StorefrontStep.STATUS, status = requestStatus(StorefrontStatus.AWAITING_REVIEW))
        compose.waitForIdle()
        val after = announcement()
        assertEquals("the same node", before.id, after.id)
        assertEquals(listOf("Your payment has arrived"), after.config.getOrNull(SemanticsProperties.ContentDescription))

        state = state.copy(statusProblem = StatusProblem.STALE)
        compose.waitForIdle()
        assertEquals(listOf("Your payment has arrived. The status could not be updated. It is checked again shortly."), announcement().config.getOrNull(SemanticsProperties.ContentDescription))

        // A notice that arrives with a step is said by the same node too.
        state = StorefrontState(step = StorefrontStep.EMAIL, configurator = exampleConfigurator(), notice = StorefrontNotice.CONFIRMATION_EXPIRED)
        compose.waitForIdle()
        assertEquals(before.id, announcement().id)
        assertEquals(listOf("Your confirmation has expired. Confirm your email address again."), announcement().config.getOrNull(SemanticsProperties.ContentDescription))

        state = state.copy(notice = null)
        compose.waitForIdle()
        assertNull(announcement().config.getOrNull(SemanticsProperties.ContentDescription))
        val liveRegions = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("no other node is a live region", listOf(before.id), liveRegions.map { it.id })
    }

    @Test
    fun eachStepHasItsTitleAsThePaneTitleAndOnlyTheAnnouncementIsALiveRegion() {
        val titles = mapOf(
            StorefrontStep.LOADING to "Loading the storefront…",
            StorefrontStep.LOAD_FAILED to "The storefront could not be loaded",
            StorefrontStep.UNAVAILABLE to "This storefront is not available",
            StorefrontStep.REFUSED to "This storefront is not available",
            StorefrontStep.EMAIL to "Your email address",
            StorefrontStep.CODE to "Enter the code",
            StorefrontStep.QUESTIONNAIRE to "Questionnaire",
            StorefrontStep.DETAILS to "Your details",
            StorefrontStep.ADDRESS to "Address and pharmacy",
            StorefrontStep.REVIEW to "Before you pay",
            StorefrontStep.PAYMENT to "Complete the payment",
            StorefrontStep.STATUS to "Your request",
        )
        assertEquals(StorefrontStep.entries.toSet(), titles.keys)
        var state by mutableStateOf(StorefrontState())
        showScreen { state }
        for ((step, title) in titles) {
            state = StorefrontState(
                step = step,
                configurator = exampleConfigurator(),
                notice = StorefrontNotice.SERVER,
                status = requestStatus(StorefrontStatus.IN_REVIEW),
                statusProblem = StatusProblem.STALE,
            )
            compose.waitForIdle()
            val pane = compose.onNodeWithTag(StorefrontTags.state(step), useUnmergedTree = true).fetchSemanticsNode()
            assertEquals("$step", title, pane.config.getOrNull(SemanticsProperties.PaneTitle))
            val liveRegions = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion), useUnmergedTree = true).fetchSemanticsNodes()
            assertEquals("$step", listOf(StorefrontTags.ANNOUNCEMENT), liveRegions.map { it.config.getOrNull(SemanticsProperties.TestTag) })
        }
    }

    @Test
    fun theAnnouncementIsExposedAsAResourceIdLikeEveryOtherTag() {
        showScreen { StorefrontState(step = StorefrontStep.STATUS, status = requestStatus(StorefrontStatus.IN_REVIEW)) }
        fun exposed(tag: String): Boolean {
            val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            return generateSequence(node) { it.parent }.any { it.config.getOrNull(SemanticsPropertiesAndroid.TestTagsAsResourceId) == true }
        }
        assertTrue(exposed(StorefrontTags.state(StorefrontStep.STATUS)))
        assertTrue(exposed(StorefrontTags.STATUS))
        assertTrue(exposed(StorefrontTags.ANNOUNCEMENT))
    }

    @Test
    fun theEmailStepGoesOnWithoutANewCodeForTheConfirmedAddress() {
        var state by mutableStateOf(StorefrontState(step = StorefrontStep.EMAIL, configurator = exampleConfigurator(), email = PATIENT_EMAIL, verifiedEmail = PATIENT_EMAIL))
        showScreen { state }
        fun label() = node(StorefrontTags.SEND_CODE).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text }
        assertEquals("Continue", label())
        state = state.copy(email = "other@example.com")
        compose.waitForIdle()
        assertEquals("Send code", label())
    }

    @Test
    fun theEmailStepCountsTheResendWaitDownForItsAddress() {
        var state by mutableStateOf(
            StorefrontState(step = StorefrontStep.EMAIL, configurator = exampleConfigurator(), email = PATIENT_EMAIL, resendWaitSeconds = 42, resendWaitFor = PATIENT_EMAIL),
        )
        showScreen { state }
        fun label() = node(StorefrontTags.SEND_CODE).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text }
        assertEquals("Send code in 42 s", label())
        node(StorefrontTags.SEND_CODE).assertIsNotEnabled()
        state = state.copy(email = "other@example.com")
        compose.waitForIdle()
        assertEquals("another address gets its code at once", "Send code", label())
        node(StorefrontTags.SEND_CODE).assertIsEnabled()
        state = state.copy(resendWaitFor = null)
        compose.waitForIdle()
        assertEquals("the API's limit holds for every address", "Send code in 42 s", label())
    }
}
