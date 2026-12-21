@file:OptIn(ExperimentalCoroutinesApi::class)

package com.rxscale.patient.questionnaire

import com.rxscale.patient.core.RxError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

private const val ORIGIN = "https://appassets.androidplatform.net"
private val MESSAGES = SubmitMessages(invalid = "invalid", offline = "offline", failed = "failed", tooLarge = "too large")
private val SETTINGS = PageSettings(TEST_COLORS, hasAppFont = false, locale = Locale.ENGLISH)
private val ANSWERS: JsonObject = buildJsonObject {
    put("current_medication", "Example Medicine 20 mg")
    put("height_cm", 172)
}
private val SUBMIT = """{"type":"submit","data":$ANSWERS}"""

/** The page's side of the bridge: what it posts and what it was answered. */
private class FakePage(private val session: QuestionnaireSession, val origin: String = ORIGIN, val isMainFrame: Boolean = true) {
    val received = mutableListOf<String>()

    fun post(message: String) = session.onPageMessage(message, origin, isMainFrame) { received += it }

    fun types(): List<String> = received.map { Json.parseToJsonElement(it).toString().substringAfter("\"type\":\"").substringBefore('"') }
}

class QuestionnaireSessionTest {
    private val scope = TestScope(UnconfinedTestDispatcher())
    private val logger = RecordingLogger()
    private val results = mutableListOf<RxQuestionnaireResult>()
    private val submitted = mutableListOf<JsonObject>()
    private var answer = CompletableDeferred<String>()

    private fun session(content: suspend () -> QuestionnaireContent = { TEST_CONTENT }): QuestionnaireSession =
        QuestionnaireSession(scope).apply {
            logger = this@QuestionnaireSessionTest.logger
            messages = MESSAGES
            submitter = { data ->
                submitted += data
                answer.await()
            }
            attach { results += it }
            settings = SETTINGS
            start(content)
        }

    /** A session whose page is ready and shows the first of two pages. */
    private fun showing(): Pair<QuestionnaireSession, FakePage> {
        val session = session()
        val page = FakePage(session)
        page.post("""{"type":"ready"}""")
        page.post("""{"type":"pageChanged","index":0,"count":2}""")
        return session to page
    }

    @Test
    fun theReadyPageGetsTheContentAsInit() {
        val session = session()
        val page = FakePage(session)
        page.post("""{"type":"ready"}""")
        assertEquals(listOf(initMessage(TEST_CONTENT, SETTINGS)), page.received)
        assertEquals(QuestionnairePhase.LOADING, session.state.phase)
        page.post("""{"type":"pageChanged","index":1,"count":2}""")
        assertEquals(QuestionnaireState(QuestionnairePhase.READY, pageIndex = 1, pageCount = 2), session.state)
    }

    @Test
    fun initWaitsForTheContentAndForTheLook() {
        val content = CompletableDeferred<QuestionnaireContent>()
        val session = QuestionnaireSession(scope).apply { start { content.await() } }
        val page = FakePage(session)
        page.post("""{"type":"ready"}""")
        assertEquals("no content yet", emptyList<String>(), page.received)
        content.complete(TEST_CONTENT)
        scope.runCurrent()
        assertEquals("no look yet", emptyList<String>(), page.received)
        session.settings = SETTINGS
        assertEquals(listOf("init"), page.types())
        session.settings = SETTINGS
        assertEquals("init goes once", listOf("init"), page.types())
    }

    @Test
    fun aMessageFromAnotherFrameOrOriginIsRefused() {
        val session = session()
        for (page in listOf(
            FakePage(session, isMainFrame = false),
            FakePage(session, origin = "https://example.com"),
            FakePage(session, origin = "http://appassets.androidplatform.net"),
            FakePage(session, origin = "null"),
        )) {
            page.post("""{"type":"ready"}""")
            page.post("""{"type":"closeRequested"}""")
            page.post(SUBMIT)
            assertEquals("${page.origin} main=${page.isMainFrame}", emptyList<String>(), page.received)
        }
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
        assertEquals(emptyList<JsonObject>(), submitted)
        assertTrue(logger.events.isNotEmpty())
        assertTrue(logger.events.all { it.name == "questionnaire_message_refused" && it.attributes.isEmpty() })
    }

    @Test
    fun aForgedCompletedMessageNeverReachesTheHost() {
        val (session, page) = showing()
        page.post("""{"type":"completed","anamnesis_uid":"anamnesis-9999"}""")
        page.post("""{"type":"submitResult","ok":true}""")
        FakePage(session, isMainFrame = false).post("""{"type":"completed","anamnesis_uid":"anamnesis-9999"}""")
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
        assertEquals(QuestionnairePhase.READY, session.state.phase)
        assertEquals(listOf("questionnaire_message_ignored", "questionnaire_message_ignored", "questionnaire_message_refused"), logger.events.map { it.name })
    }

    @Test
    fun theHostGetsCompletedOnlyAfterTheSubmitReturnedTheUid() {
        val (session, page) = showing()
        page.post(SUBMIT)
        assertEquals(listOf(ANSWERS), submitted)
        assertEquals(QuestionnairePhase.SUBMITTING, session.state.phase)
        assertEquals("nothing before the server's answer", emptyList<RxQuestionnaireResult>(), results)
        assertEquals(listOf("init"), page.types())

        answer.complete("anamnesis-0001")
        scope.runCurrent()
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0001")), results)
        assertEquals(submitResultMessage(null), page.received.last())
        assertEquals(QuestionnairePhase.SENT, session.state.phase)
    }

    @Test
    fun aSecondSubmitWhileTheFirstIsUnderWayIsNotSent() {
        val (_, page) = showing()
        page.post(SUBMIT)
        page.post(SUBMIT)
        assertEquals(1, submitted.size)
    }

    @Test
    fun answersAreSentOnlyWhileThePageShowsTheQuestionnaire() {
        val session = session()
        val page = FakePage(session)
        page.post("""{"type":"ready"}""")
        // The page got its init but has not shown a page yet.
        page.post(SUBMIT)
        assertEquals(emptyList<JsonObject>(), submitted)
        assertEquals(QuestionnairePhase.LOADING, session.state.phase)
        assertEquals(listOf("questionnaire_message_ignored"), logger.events.map { it.name })
        page.post("""{"type":"pageChanged","index":0,"count":2}""")
        page.post(SUBMIT)
        assertEquals(listOf(ANSWERS), submitted)
    }

    @Test
    fun aPageChangeWhileTheAnswersAreOnTheirWayChangesNothing() {
        val (session, page) = showing()
        page.post(SUBMIT)
        page.post("""{"type":"pageChanged","index":1,"count":2}""")
        assertEquals(QuestionnaireState(QuestionnairePhase.SUBMITTING, pageIndex = 0, pageCount = 2), session.state)
        assertFalse("no Close while sending", session.state.canClose)
        session.close()
        answer.complete("anamnesis-0001")
        scope.runCurrent()
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0001")), results)
    }

    @Test
    fun aPageFailureWhileTheAnswersAreOnTheirWayDoesNotDecideTheResult() {
        for (code in listOf("render_failed", "invalid_init")) {
            results.clear()
            answer = CompletableDeferred()
            val (session, page) = showing()
            page.post(SUBMIT)
            page.post("""{"type":"error","code":"$code"}""")
            assertEquals(code, QuestionnairePhase.SUBMITTING, session.state.phase)
            assertEquals(code, emptyList<RxQuestionnaireResult>(), results)
            answer.complete("anamnesis-0001")
            scope.runCurrent()
            assertEquals(code, listOf(RxQuestionnaireResult.Completed("anamnesis-0001")), results)
            assertEquals(code, QuestionnairePhase.SENT, session.state.phase)
        }
    }

    @Test
    fun aPageFailureWhileTheAnswersAreOnTheirWayLeavesAFailedSendToItsUsualAnswer() {
        val (session, page) = showing()
        page.post(SUBMIT)
        page.post("""{"type":"error","code":"render_failed"}""")
        answer.completeExceptionally(RxError.Server(502))
        scope.runCurrent()
        assertEquals(submitResultMessage("failed"), page.received.last())
        assertEquals(QuestionnairePhase.READY, session.state.phase)
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
    }

    @Test
    fun a400KeepsThePageAndItsAnswersAndTheNextSubmitCanSucceed() {
        val (session, page) = showing()
        page.post(SUBMIT)
        answer.completeExceptionally(RxError.Validation(emptyMap(), emptyList()))
        scope.runCurrent()
        assertEquals(submitResultMessage("invalid"), page.received.last())
        assertEquals("the page is not loaded again", 1, page.types().count { it == "init" })
        assertEquals(QuestionnairePhase.READY, session.state.phase)
        assertEquals(emptyList<RxQuestionnaireResult>(), results)

        answer = CompletableDeferred("anamnesis-0002")
        page.post("""{"type":"pageChanged","index":1,"count":2}""")
        page.post(SUBMIT)
        scope.runCurrent()
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0002")), results)
    }

    @Test
    fun aSendWhoseAnswerIsThereAtOnceStillLetsThePatientSendAgain() {
        // The submit's answer is there before it ever suspends: an HTTP answer that arrived before
        // the call suspended, or a refusal before any request. The submit then ends inside its own start.
        val (session, page) = showing()
        answer = CompletableDeferred<String>().apply { completeExceptionally(RxError.Validation(emptyMap(), emptyList())) }
        page.post(SUBMIT)
        assertEquals(submitResultMessage("invalid"), page.received.last())
        assertEquals(QuestionnairePhase.READY, session.state.phase)

        answer = CompletableDeferred("anamnesis-0002")
        page.post("""{"type":"pageChanged","index":1,"count":2}""")
        page.post(SUBMIT)
        assertEquals("the second submit is sent", 2, submitted.size)
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0002")), results)
    }

    /**
     * A submit given to the screen by another module can fail with what is not an [RxError]: the
     * patient goes back to the page with the general "could not be sent" text and can send again.
     */
    private fun assertASubmitThatThrowsLetsThePatientSendAgain(failFirst: suspend () -> Unit) {
        val (session, page) = showing()
        var calls = 0
        session.submitter = { data ->
            submitted += data
            calls += 1
            if (calls == 1) {
                failFirst()
            }
            "anamnesis-0002"
        }
        page.post(SUBMIT)
        scope.advanceUntilIdle()
        assertEquals(submitResultMessage("failed"), page.received.last())
        assertEquals(QuestionnairePhase.READY, session.state.phase)
        assertTrue("Close is offered again", session.state.canClose)
        assertEquals(emptyList<RxQuestionnaireResult>(), results)

        page.post(SUBMIT)
        scope.advanceUntilIdle()
        assertEquals("the second submit is sent", 2, submitted.size)
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0002")), results)
    }

    @Test
    fun aSubmitThatTimesOutInsideItselfLetsThePatientSendAgain() {
        // withTimeout throws a CancellationException while the session's scope is alive.
        assertASubmitThatThrowsLetsThePatientSendAgain { withTimeout(10) { delay(1_000) } }
    }

    @Test
    fun aSubmitThatThrowsSomethingElseLetsThePatientSendAgain() {
        assertASubmitThatThrowsLetsThePatientSendAgain { throw IllegalStateException("not an RxError") }
    }

    @Test
    fun aSubmitCancelledWithTheSessionsScopeReportsNothing() {
        val (session, page) = showing()
        page.post(SUBMIT)
        scope.cancel()
        scope.advanceUntilIdle()
        assertEquals(QuestionnairePhase.SUBMITTING, session.state.phase)
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
        assertEquals("no answer to the page", listOf("init"), page.types())
    }

    @Test
    fun aFailedSendSaysWhyAndOffersToSendAgain() {
        for ((error, text) in listOf(
            RxError.Server(502) to "failed",
            RxError.Network(java.io.IOException("reset")) to "offline",
            RxError.Timeout() to "offline",
            RxError.RateLimited(null) to "failed",
            RxError.Server(500) to "failed",
            RxError.Validation(emptyMap(), listOf("Request body too large")) to "too large",
            RxError.Validation(emptyMap(), listOf("height_cm is invalid")) to "invalid",
        )) {
            results.clear()
            answer = CompletableDeferred()
            val (session, page) = showing()
            page.post(SUBMIT)
            answer.completeExceptionally(error)
            scope.runCurrent()
            assertEquals("$error", submitResultMessage(text), page.received.last())
            assertEquals("$error", QuestionnairePhase.READY, session.state.phase)
            assertEquals("$error", emptyList<RxQuestionnaireResult>(), results)
        }
    }

    @Test
    fun aSubmitToAQuestionnaireThatIsGoneFails() {
        val (session, page) = showing()
        page.post(SUBMIT)
        answer.completeExceptionally(RxError.NotFound())
        scope.runCurrent()
        assertEquals(1, results.size)
        assertTrue((results.single() as RxQuestionnaireResult.Failed).error is RxError.NotFound)
        assertEquals(QuestionnairePhase.UNAVAILABLE, session.state.phase)
    }

    @Test
    fun closingReportsCancelledOnceAndNotWhileTheAnswersAreOnTheirWay() {
        val (session, page) = showing()
        page.post(SUBMIT)
        session.close()
        page.post("""{"type":"closeRequested"}""")
        assertEquals(emptyList<RxQuestionnaireResult>(), results)

        answer.completeExceptionally(RxError.Server(502))
        scope.runCurrent()
        page.post("""{"type":"closeRequested"}""")
        session.close()
        assertEquals(listOf(RxQuestionnaireResult.Cancelled), results)
        assertEquals(QuestionnairePhase.CLOSED, session.state.phase)
    }

    @Test
    fun aModelThePageCannotRenderFails() {
        for (code in listOf("render_failed", "invalid_init")) {
            results.clear()
            val (session, page) = showing()
            page.post("""{"type":"error","code":"$code"}""")
            assertEquals(code, listOf(RxQuestionnaireResult.Failed(RxError.Server(200)).toString()), results.map { it.toString() })
            assertEquals(QuestionnairePhase.UNAVAILABLE, session.state.phase)
        }
    }

    @Test
    fun anInvalidMessageErrorIsLoggedByItsCodeOnly() {
        val (_, page) = showing()
        page.post("""{"type":"error","code":"invalid_message"}""")
        page.post("""{"type":"error","code":"Example Medicine 20 mg"}""")
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
        assertEquals(listOf(mapOf("code" to "invalid_message"), mapOf("code" to "unknown")), logger.events.map { it.attributes })
        assertTrue(logger.events.all { it.name == "questionnaire_page_error" })
    }

    @Test
    fun theHostGetsExactlyOneResult() {
        val (session, page) = showing()
        page.post(SUBMIT)
        answer.complete("anamnesis-0001")
        scope.runCurrent()
        page.post("""{"type":"closeRequested"}""")
        page.post("""{"type":"error","code":"render_failed"}""")
        page.post("""{"type":"ready"}""")
        session.close()
        session.webViewUnavailable()
        session.pageLoadFailed()
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0001")), results)
        assertEquals("the screen still says the answers were sent", QuestionnairePhase.SENT, session.state.phase)
        assertEquals("no init after the result", 1, page.types().count { it == "init" })
    }

    @Test
    fun aResultWhileNoScreenIsAttachedArrivesWhenOneIs() {
        val (session, page) = showing()
        page.post(SUBMIT)
        session.detach()
        answer.complete("anamnesis-0001")
        scope.runCurrent()
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
        val later = mutableListOf<RxQuestionnaireResult>()
        session.attach { later += it }
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0001")), later)
        session.detach()
        session.attach { later += it }
        assertEquals("delivered once", 1, later.size)
    }

    @Test
    fun loadFailuresThatTryingAgainCanFixOfferToTryAgain() {
        var attempts = 0
        val session = session {
            attempts += 1
            if (attempts == 1) throw RxError.Network(java.io.IOException("unreachable"))
            if (attempts == 2) throw RxError.Server(503)
            TEST_CONTENT
        }
        assertEquals(QuestionnaireState(QuestionnairePhase.LOAD_FAILED, loadFailure = LoadFailure.NETWORK), session.state)
        session.retry()
        assertEquals(QuestionnaireState(QuestionnairePhase.LOAD_FAILED, loadFailure = LoadFailure.OTHER), session.state)
        session.retry()
        assertEquals(QuestionnairePhase.LOADING, session.state.phase)
        val page = FakePage(session)
        page.post("""{"type":"ready"}""")
        assertEquals(listOf("init"), page.types())
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
    }

    @Test
    fun aQuestionnaireThatDoesNotExistOrCannotBeReadFails() {
        for (error in listOf(RxError.NotFound(), RxError.Server(200))) {
            results.clear()
            val session = session { throw error }
            assertEquals(QuestionnairePhase.UNAVAILABLE, session.state.phase)
            assertEquals(listOf<RxQuestionnaireResult>(RxQuestionnaireResult.Failed(error)), results)
            session.retry()
            assertEquals("no retry after a result", 1, results.size)
        }
    }

    @Test
    fun aDeadRendererOffersToLoadThePageAgain() {
        val (session, page) = showing()
        session.rendererGone()
        assertEquals(QuestionnaireState(QuestionnairePhase.LOAD_FAILED, loadFailure = LoadFailure.OTHER), session.state)
        val generation = session.pageGeneration
        session.retry()
        assertEquals(generation + 1, session.pageGeneration)
        assertEquals(QuestionnairePhase.LOADING, session.state.phase)
        val newPage = FakePage(session)
        newPage.post("""{"type":"ready"}""")
        assertEquals(listOf("init"), newPage.types())
        assertEquals("the old page got nothing more", 1, page.received.size)
    }

    @Test
    fun aSubmitThatFailsAfterItsPageDiedAnswersNoOtherPage() {
        val (session, page) = showing()
        page.post(SUBMIT)
        session.rendererGone()
        answer.completeExceptionally(RxError.Server(502))
        scope.runCurrent()
        assertEquals(listOf("init"), page.types())
        assertEquals(QuestionnaireState(QuestionnairePhase.LOAD_FAILED, loadFailure = LoadFailure.OTHER), session.state)
        assertEquals(emptyList<RxQuestionnaireResult>(), results)
        val generation = session.pageGeneration
        session.retry()
        assertEquals("the dead page is loaded again", generation + 1, session.pageGeneration)
        assertEquals(QuestionnairePhase.LOADING, session.state.phase)
    }

    @Test
    fun aSubmitThatSucceedsAfterItsPageDiedStillCompletes() {
        val (session, page) = showing()
        page.post(SUBMIT)
        session.rendererGone()
        assertEquals("the screen still says the answers are on their way", QuestionnairePhase.SUBMITTING, session.state.phase)
        assertFalse("no Close and no Try again while sending", session.state.canClose)
        session.retry()
        assertEquals(QuestionnairePhase.SUBMITTING, session.state.phase)
        answer.complete("anamnesis-0001")
        scope.runCurrent()
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0001")), results)
        assertEquals(listOf("init"), page.types())
    }

    @Test
    fun aPageThatCannotLoadFails() {
        val (session, _) = showing()
        session.pageLoadFailed()
        assertEquals(listOf(RxQuestionnaireResult.Failed(RxError.FeatureUnavailable("renderer")).toString()), results.map { it.toString() })
        assertEquals(QuestionnairePhase.UNAVAILABLE, session.state.phase)
        session.retry()
        assertEquals("trying again cannot fix it", 1, results.size)
    }

    @Test
    fun aPageThatCannotLoadWhileTheAnswersAreOnTheirWayLeavesTheResultToTheSubmit() {
        val (session, page) = showing()
        page.post(SUBMIT)
        session.pageLoadFailed()
        assertEquals(QuestionnairePhase.SUBMITTING, session.state.phase)
        answer.complete("anamnesis-0001")
        scope.runCurrent()
        assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0001")), results)
    }

    @Test
    fun aDeviceWithoutAUsableWebViewFails() {
        val session = session()
        session.webViewUnavailable()
        assertEquals(listOf(RxQuestionnaireResult.Failed(RxError.FeatureUnavailable("webview")).toString()), results.map { it.toString() })
        assertEquals(QuestionnairePhase.UNAVAILABLE, session.state.phase)
    }

    @Test
    fun aResultBeforeTheLoadStartedIsNotUndoneByIt() {
        var loads = 0
        val session = QuestionnaireSession(scope).apply { attach { results += it } }
        session.webViewUnavailable()
        session.start {
            loads += 1
            TEST_CONTENT
        }
        assertEquals(0, loads)
        assertEquals(QuestionnairePhase.UNAVAILABLE, session.state.phase)
        assertEquals(1, results.size)
    }

    @Test
    fun aDeeplyNestedMessageIsIgnoredAndCrashesNothing() {
        val (session, page) = showing()
        page.post("""{"type":"submit","data":""" + "{\"a\":".repeat(20_000) + "1" + "}".repeat(20_000) + "}")
        assertEquals(emptyList<JsonObject>(), submitted)
        assertEquals(listOf("init"), page.types())
        assertEquals(QuestionnairePhase.READY, session.state.phase)
        assertEquals(listOf("questionnaire_message_ignored"), logger.events.map { it.name })
    }

    @Test
    fun answersTooLongToReadAreTooLargeToSend() {
        val (session, page) = showing()
        page.post("""{"type":"submit","data":{"file":"${"a".repeat(MAX_MESSAGE_LENGTH)}"}}""")
        assertEquals("nothing is sent", 0, submitted.size)
        assertEquals(submitResultMessage("too large"), page.received.last())
        assertEquals(QuestionnairePhase.READY, session.state.phase)
        assertEquals(emptyList<RxQuestionnaireResult>(), results)

        // Not while the page is not showing the questionnaire.
        val loading = session()
        val early = FakePage(loading)
        early.post("""{"type":"ready"}""")
        early.post("[".repeat(MAX_MESSAGE_LENGTH + 1))
        assertEquals(listOf("init"), early.types())
    }

    @Test
    fun noAnswerReachesALogEvent() {
        val (session, page) = showing()
        page.post(SUBMIT)
        answer.completeExceptionally(RxError.Validation(emptyMap(), emptyList()))
        scope.runCurrent()
        FakePage(session, isMainFrame = false).post(SUBMIT)
        page.post("""{"type":"submit","data":"Example Medicine 20 mg"}""")
        page.post("""{"type":"error","code":"Example Medicine 20 mg"}""")
        assertTrue(logger.events.size >= 3)
        for (event in logger.events) {
            val text = event.name + event.attributes
            assertFalse(text, "Example Medicine" in text)
            assertFalse(text, "172" in text)
        }
    }
}
