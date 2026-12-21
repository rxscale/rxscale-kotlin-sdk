package com.rxscale.patient.questionnaire

import android.os.Looper
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.rxscale.patient.core.RxColors
import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxLogo
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleConfiguration
import com.rxscale.patient.core.RxTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.util.Locale

private const val ANSWERS = """{"height_cm":172,"current_medication":"Example Medicine 20 mg"}"""
private const val SUBMIT = """{"type":"submit","data":$ANSWERS}"""

/**
 * The questionnaire screen against the anamnesis API's fixtures, with the page played by the
 * test through the message channel: the WebView under Robolectric runs no script.
 */
@RunWith(RobolectricTestRunner::class)
class QuestionnaireViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val server = QuestionnaireServer()
    private val channel = RecordingChannel()
    private val results = mutableListOf<RxQuestionnaireResult>()
    private val webViews = mutableListOf<WebView>()
    private var shown by mutableStateOf(true)

    /** Back presses the app's own navigation got. */
    private var appBacks = 0

    @After
    fun stopServer() {
        server.close()
    }

    private fun show(channel: MessageChannel = this.channel, submit: (suspend (JsonObject) -> String)? = null) {
        val theme = RxTheme(colors = RxColors(primary = 0xFF0B5FFF.toInt()), logo = RxLogo(android.R.drawable.star_big_on, "Example Health"))
        val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom(server.url), theme = theme))
        val client = rx.questionnaires
        compose.setContent {
            // The app's navigation, as a NavHost would register it, outside the screen.
            BackHandler { appBacks += 1 }
            if (shown) {
                QuestionnaireView(
                    rx = rx,
                    instance = "id:$QUESTIONNAIRE_ID",
                    locale = Locale.ENGLISH,
                    onResult = { results += it },
                    load = { loadContent(client, QUESTIONNAIRE_ID) },
                    submit = submit ?: { client.submit(QUESTIONNAIRE_ID, it) },
                    channel = channel,
                    createWebView = { context -> WebView(context).also { webViews += it } },
                )
            }
        }
        compose.waitForIdle()
    }

    private fun tag(name: String) = compose.onNodeWithTag(name, useUnmergedTree = true)

    private fun exists(name: String): Boolean = compose.onAllNodesWithTag(name, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun awaitTag(name: String) = compose.waitUntil(10_000) { exists(name) }

    private fun text(name: String): String? = compose.onAllNodesWithTag(name, useUnmergedTree = true).fetchSemanticsNodes()
        .firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString()

    private fun post(message: String, origin: String = Renderer.ORIGIN, isMainFrame: Boolean = true) {
        compose.runOnUiThread { channel.post(message, origin, isMainFrame) }
        compose.waitForIdle()
    }

    private fun replyTypes(): List<String> = channel.replies.map(::messageType)

    private fun pressBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    /**
     * Waits for [condition]. The HTTP answers resume on the main looper, which a condition that reads
     * no semantics would not run.
     */
    private fun until(condition: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    /** The page loads, gets its init and shows the first of two pages. */
    private fun showThePage() {
        show()
        awaitTag("rx_questionnaire_state_loading")
        post("""{"type":"ready"}""")
        until { channel.replies.isNotEmpty() }
        post("""{"type":"pageChanged","index":0,"count":2}""")
        awaitTag("rx_questionnaire_state_ready")
    }

    @Test
    fun theScreenLoadsTheRendererAndSendsItTheQuestionnaireTheProductsAndTheTheme() {
        showThePage()
        assertEquals(1, webViews.size)
        assertEquals(Renderer.PAGE_URL, shadowOf(webViews.single()).lastLoadedUrl)
        assertEquals(listOf("init"), replyTypes())
        val init = Json.parseToJsonElement(channel.replies.single()).jsonObject
        assertEquals(fixtureAnswer("questionnaire", QUESTIONNAIRE_ROUTE).getValue("json").jsonObject["model"], init["model"])
        assertEquals(fixtureAnswer("questionnaire", QUESTIONNAIRE_ROUTE).getValue("json").jsonObject["theme"], init["theme"])
        assertEquals(
            Json.parseToJsonElement("""[{"uid":"product-0001","display_name":"Example Product One"},{"uid":"product-0002","display_name":"Example Product Two"}]"""),
            init["products"],
        )
        assertEquals(Json.parseToJsonElement("\"en\""), init["locale"])
        assertEquals(Json.parseToJsonElement("\"#0B5FFF\""), init.getValue("tokens").jsonObject.getValue("colors").jsonObject["primary"])
        assertEquals("Page 1 of 2", text("rx_questionnaire_progress"))
        tag("rx_questionnaire_logo").assertIsDisplayed()
        assertEquals("no request carries a credential", listOf(null, null), server.requests.map { it.headers["Authorization"] })
    }

    @Test
    fun theSubmitRunsNativelyAndTheHostGetsCompletedOnlyAfterTheServerReturnedTheUid() {
        showThePage()
        server.holdSubmits()
        post(SUBMIT)
        awaitTag("rx_questionnaire_state_submitting")
        until { server.requestsTo(SUBMIT_ROUTE).isNotEmpty() }
        assertEquals("nothing before the server's answer", emptyList<RxQuestionnaireResult>(), results)
        assertEquals(listOf("init"), replyTypes())

        server.release()
        until { results.isNotEmpty() }
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0001")), results)
        assertEquals(submitResultMessage(null), channel.replies.last())
        awaitTag("rx_questionnaire_state_sent")
        val sent = server.requestsTo(SUBMIT_ROUTE).single()
        assertEquals(Json.parseToJsonElement("""{"data":$ANSWERS}"""), Json.parseToJsonElement(sent.body!!.utf8()))
    }

    @Test
    fun backWhileTheAnswersAreSentIsSwallowedAndOtherwiseTheApps() {
        show()
        awaitTag("rx_questionnaire_state_loading")
        pressBack()
        assertEquals("loading: the app's", 1, appBacks)
        post("""{"type":"ready"}""")
        until { channel.replies.isNotEmpty() }
        post("""{"type":"pageChanged","index":0,"count":2}""")
        awaitTag("rx_questionnaire_state_ready")
        pressBack()
        assertEquals("ready: the app's", 2, appBacks)

        server.holdSubmits()
        post(SUBMIT)
        awaitTag("rx_questionnaire_state_submitting")
        pressBack()
        pressBack()
        assertEquals("sending: swallowed", 2, appBacks)
        tag("rx_questionnaire_state_submitting").assertIsDisplayed()

        server.release()
        until { results.isNotEmpty() }
        awaitTag("rx_questionnaire_state_sent")
        pressBack()
        assertEquals("sent: the app's again", 3, appBacks)
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0001")), results)
    }

    @Test
    fun a400KeepsThePageAndItsAnswers() {
        showThePage()
        server.answer(SUBMIT_ROUTE, fixtureResponse("submit-invalid", SUBMIT_ROUTE))
        post(SUBMIT)
        until { channel.replies.size == 2 }
        assertEquals(
            submitResultMessage("Some answers were not accepted. Check your answers and send them again."),
            channel.replies.last(),
        )
        awaitTag("rx_questionnaire_state_ready")
        assertEquals("the page is not loaded again: its answers stay", 1, webViews.size)
        assertEquals(listOf("init", "submitResult"), replyTypes())
        assertEquals(emptyList<RxQuestionnaireResult>(), results)

        // The patient sends again; this time the server accepts the answers.
        post("""{"type":"pageChanged","index":1,"count":2}""")
        post(SUBMIT)
        until { results.isNotEmpty() }
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0001")), results)
    }

    @Test
    fun aSubmitRefusedBeforeAnyRequestLetsThePatientSendAgain() {
        // As the client refuses answers over the size limit: at once, before the submit suspends.
        var calls = 0
        show(
            submit = {
                calls += 1
                if (calls == 1) throw RxError.Validation(emptyMap(), listOf("Request body too large"))
                "anamnesis-0002"
            },
        )
        awaitTag("rx_questionnaire_state_loading")
        post("""{"type":"ready"}""")
        until { channel.replies.isNotEmpty() }
        post("""{"type":"pageChanged","index":0,"count":2}""")
        awaitTag("rx_questionnaire_state_ready")
        post(SUBMIT)
        until { channel.replies.size == 2 }
        assertEquals(submitResultMessage("The answers are too large to send. Use smaller files and send them again."), channel.replies.last())
        awaitTag("rx_questionnaire_state_ready")

        // The patient picks smaller files and sends again.
        post("""{"type":"pageChanged","index":1,"count":2}""")
        post(SUBMIT)
        until { results.isNotEmpty() }
        assertEquals(2, calls)
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0002")), results)
    }

    @Test
    fun a502IsTryAgain() {
        showThePage()
        server.answer(SUBMIT_ROUTE, fixtureResponse("submit-validator-unavailable", SUBMIT_ROUTE))
        post(SUBMIT)
        until { channel.replies.size == 2 }
        assertEquals(submitResultMessage("Your answers could not be sent. Try again in a moment."), channel.replies.last())
        assertEquals("not repeated by the SDK", 1, server.requestsTo(SUBMIT_ROUTE).size)
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
    }

    @Test
    fun answersTheServerRefusesAsTooLargeSaySo() {
        showThePage()
        server.answer(SUBMIT_ROUTE, fixtureResponse("submit-too-large", SUBMIT_ROUTE))
        post(SUBMIT)
        until { channel.replies.size == 2 }
        assertEquals(submitResultMessage("The answers are too large to send. Use smaller files and send them again."), channel.replies.last())
        awaitTag("rx_questionnaire_state_ready")
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
    }

    @Test
    fun aForgedCompletedMessageNeverReachesOnResult() {
        showThePage()
        post("""{"type":"completed","anamnesis_uid":"anamnesis-9999"}""")
        post("""{"type":"completed","anamnesis_uid":"anamnesis-9999"}""", isMainFrame = false)
        post("""{"type":"completed","anamnesis_uid":"anamnesis-9999"}""", origin = "https://example.com")
        post(SUBMIT, isMainFrame = false)
        post(SUBMIT, origin = "https://example.com")
        compose.waitForIdle()
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
        assertTrue("nothing was submitted", server.requestsTo(SUBMIT_ROUTE).isEmpty())
        tag("rx_questionnaire_state_ready").assertIsDisplayed()
    }

    @Test
    fun closeReportsCancelledOnce() {
        showThePage()
        tag("rx_questionnaire_close").performClick()
        compose.waitForIdle()
        assertEquals(listOf<RxQuestionnaireResult>(RxQuestionnaireResult.Cancelled), results)
        assertFalse("no second close", exists("rx_questionnaire_close"))
        post("""{"type":"closeRequested"}""")
        assertEquals(1, results.size)
    }

    @Test
    fun escapeOnThePageReportsCancelled() {
        showThePage()
        post("""{"type":"closeRequested"}""")
        assertEquals(listOf<RxQuestionnaireResult>(RxQuestionnaireResult.Cancelled), results)
        awaitTag("rx_questionnaire_state_closed")
    }

    @Test
    fun aQuestionnaireThatDoesNotExistFails() {
        server.answer(QUESTIONNAIRE_ROUTE, fixtureResponse("questionnaire-not-found", QUESTIONNAIRE_ROUTE))
        show()
        awaitTag("rx_questionnaire_state_unavailable")
        assertEquals(1, results.size)
        assertTrue((results.single() as RxQuestionnaireResult.Failed).error is RxError.NotFound)
        assertEquals("This questionnaire is not available", text("rx_questionnaire_status"))
    }

    @Test
    fun noConnectionOffersToTryAgain() {
        // Each read of the questionnaire is a GET: the HTTP stack tries it three times.
        server.answer(QUESTIONNAIRE_ROUTE, QuestionnaireServer.disconnect(), QuestionnaireServer.disconnect(), QuestionnaireServer.disconnect())
        show()
        awaitTag("rx_questionnaire_state_load_failed")
        assertEquals("Check your connection and try again.", text("rx_questionnaire_message"))
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
        tag("rx_questionnaire_retry").performClick()
        awaitTag("rx_questionnaire_state_loading")
        post("""{"type":"ready"}""")
        until { channel.replies.isNotEmpty() }
        assertEquals(listOf("init"), replyTypes())
    }

    @Test
    fun aWebViewWithoutMessageListenersFails() {
        show(RecordingChannel(supported = false))
        awaitTag("rx_questionnaire_state_unavailable")
        assertEquals(listOf(RxQuestionnaireResult.Failed(RxError.FeatureUnavailable("webview")).toString()), results.map { it.toString() })
        assertEquals("nothing was loaded", null, shadowOf(webViews.single()).lastLoadedUrl)
        assertTrue("the WebView was destroyed", shadowOf(webViews.single()).wasDestroyCalled())
    }

    @Test
    fun aPageThatDoesNotLoadFailsInsteadOfLoadingForever() {
        show()
        awaitTag("rx_questionnaire_state_loading")
        // The app holds no page at the SDK's path, or something else answered for it.
        compose.runOnUiThread {
            shadowOf(webViews.single()).webViewClient.onReceivedHttpError(webViews.single(), PageRequest(Renderer.PAGE_URL), emptyResponse(404, "Not Found"))
        }
        awaitTag("rx_questionnaire_state_unavailable")
        assertEquals(listOf(RxQuestionnaireResult.Failed(RxError.FeatureUnavailable("renderer")).toString()), results.map { it.toString() })
        assertFalse("nothing to try again", exists("rx_questionnaire_retry"))
    }

    @Test
    fun leavingTheScreenDestroysThePageAndItsAnswers() {
        showThePage()
        compose.runOnUiThread { shown = false }
        compose.waitForIdle()
        assertTrue(shadowOf(webViews.single()).wasDestroyCalled())
        compose.runOnUiThread { shown = true }
        compose.waitForIdle()
        until { webViews.size == 2 }
        assertFalse(shadowOf(webViews.last()).wasDestroyCalled())
        assertEquals(Renderer.PAGE_URL, shadowOf(webViews.last()).lastLoadedUrl)
        awaitTag("rx_questionnaire_state_loading")
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
    }

    @Test
    fun theModelViewShowsANewPageForANewModelAndKeepsItForAnEqualOne() {
        val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom(server.url)))
        val first = buildJsonObject { put("title", "Example questionnaire one") }
        var model by mutableStateOf(first)
        compose.setContent {
            QuestionnaireModelView(
                rx = rx,
                model = model,
                theme = null,
                products = emptyList(),
                locale = Locale.ENGLISH,
                submit = { "anamnesis-0001" },
                onResult = { results += it },
                channel = channel,
                createWebView = { context -> WebView(context).also { webViews += it } },
            )
        }
        compose.waitForIdle()
        post("""{"type":"ready"}""")
        until { channel.replies.isNotEmpty() }
        post("""{"type":"pageChanged","index":0,"count":2}""")
        awaitTag("rx_questionnaire_state_ready")

        // The same model, rebuilt: the page and its answers stay.
        compose.runOnUiThread { model = buildJsonObject { put("title", "Example questionnaire one") } }
        compose.waitForIdle()
        assertEquals(1, webViews.size)
        tag("rx_questionnaire_state_ready").assertIsDisplayed()

        // Another model: a new page; the answers of the first belong to it and are gone with it.
        compose.runOnUiThread { model = buildJsonObject { put("title", "Example questionnaire two") } }
        compose.waitForIdle()
        until { webViews.size == 2 }
        assertTrue("the first page is destroyed", shadowOf(webViews.first()).wasDestroyCalled())
        assertSame("the new page is on screen", webViews.last(), channel.webView)
        awaitTag("rx_questionnaire_state_loading")
        post("""{"type":"ready"}""")
        until { channel.replies.size == 2 }
        assertEquals(listOf("init", "init"), replyTypes())
        val init = Json.parseToJsonElement(channel.replies.last()).jsonObject
        assertEquals(Json.parseToJsonElement("""{"title":"Example questionnaire two"}"""), init["model"])
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
    }

    @Test
    fun aDeadRendererOffersToLoadThePageAgainInANewWebView() {
        showThePage()
        compose.runOnUiThread { shadowOf(webViews.single()).webViewClient.onRenderProcessGone(webViews.single(), renderProcessGone()) }
        awaitTag("rx_questionnaire_state_load_failed")
        assertEquals("Try again in a moment.", text("rx_questionnaire_message"))
        tag("rx_questionnaire_retry").performClick()
        until { webViews.size == 2 }
        assertTrue(shadowOf(webViews.first()).wasDestroyCalled())
        assertEquals(Renderer.PAGE_URL, shadowOf(webViews.last()).lastLoadedUrl)
        awaitTag("rx_questionnaire_state_loading")
    }
}
