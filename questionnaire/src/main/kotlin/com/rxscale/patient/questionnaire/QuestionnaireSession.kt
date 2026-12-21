package com.rxscale.patient.questionnaire

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogLevel
import com.rxscale.patient.core.RxLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** Where the questionnaire screen is; [tag] names its state for UI automation. */
internal enum class QuestionnairePhase(val tag: String) {
    /** The questionnaire is loading, or the page has not shown it yet. */
    LOADING("loading"),

    /** The page shows the questionnaire. */
    READY("ready"),

    /** The SDK sends the answers. */
    SUBMITTING("submitting"),

    /** The API accepted the answers; the screen reported [RxQuestionnaireResult.Completed]. */
    SENT("sent"),

    /** The questionnaire could not be loaded or shown; the screen offers to try again. */
    LOAD_FAILED("load_failed"),

    /** The questionnaire cannot be filled in; the screen reported [RxQuestionnaireResult.Failed]. */
    UNAVAILABLE("unavailable"),

    /** The patient closed the questionnaire; the screen reported [RxQuestionnaireResult.Cancelled]. */
    CLOSED("closed"),
}

internal enum class LoadFailure { NETWORK, OTHER }

/** What the screen shows. [pageIndex] and [pageCount] are the page's, from its `pageChanged`. */
internal data class QuestionnaireState(
    val phase: QuestionnairePhase = QuestionnairePhase.LOADING,
    val pageIndex: Int = 0,
    val pageCount: Int = 0,
    val loadFailure: LoadFailure? = null,
) {
    /** The patient can close the questionnaire: not while the answers are on their way, nor after a result. */
    val canClose: Boolean
        get() = phase == QuestionnairePhase.LOADING || phase == QuestionnairePhase.READY || phase == QuestionnairePhase.LOAD_FAILED
}

/** The texts the page shows after a failed submit, in the app's language. */
internal data class SubmitMessages(val invalid: String, val offline: String, val failed: String, val tooLarge: String)

/**
 * One questionnaire on screen, from loading to its one result. It answers the page's messages:
 * only from the main frame of the page's own origin, and never anything that is not one of the
 * page's messages. The host gets [RxQuestionnaireResult.Completed] only once the SDK's own submit
 * returned the anamnesis uid; no message of the page can complete the questionnaire.
 *
 * It runs on the main thread, in [scope], which outlives the screen across configuration changes.
 */
internal class QuestionnaireSession(val scope: CoroutineScope) {
    var state: QuestionnaireState by mutableStateOf(QuestionnaireState())
        private set

    /** Grows each time the page has to be loaded into a new WebView (its renderer process died). */
    var pageGeneration: Int by mutableIntStateOf(0)
        private set

    var logger: RxLogger? = null

    /** The submit of the screen: the questionnaire client's, or the caller's. */
    var submitter: (suspend (JsonObject) -> String)? = null

    var messages: SubmitMessages = SubmitMessages("", "", "", "")

    /** The page's look, from the screen's theme; `init` waits for it. */
    var settings: PageSettings? = null
        set(value) {
            field = value
            sendInit()
        }

    val fileChooser: FileChooser = FileChooser()

    private var loader: (suspend () -> QuestionnaireContent)? = null
    private var content: QuestionnaireContent? = null
    private var reply: ((String) -> Unit)? = null
    private var initSent = false
    private var submitting: Job? = null
    private var finished = false
    private var receiver: ((RxQuestionnaireResult) -> Unit)? = null
    private var pending: RxQuestionnaireResult? = null

    /** Loads the content with [load], once per session. */
    fun start(load: suspend () -> QuestionnaireContent) {
        if (loader != null) {
            return
        }
        loader = load
        readContent()
    }

    /** Delivers the result to [onResult], also one that came while no screen was attached. */
    fun attach(onResult: (RxQuestionnaireResult) -> Unit) {
        receiver = onResult
        pending?.let {
            pending = null
            onResult(it)
        }
    }

    fun detach() {
        receiver = null
    }

    /** The patient closed the questionnaire. */
    fun close() {
        if (finished || !state.canClose) {
            return
        }
        state = QuestionnaireState(QuestionnairePhase.CLOSED)
        finish(RxQuestionnaireResult.Cancelled)
    }

    /** "Try again" after a load failure: loads the content again, or the page into a new WebView. */
    fun retry() {
        if (finished || state.phase != QuestionnairePhase.LOAD_FAILED) {
            return
        }
        if (content == null) {
            readContent()
        }
        else {
            state = QuestionnaireState()
            pageGeneration += 1
        }
    }

    /**
     * The WebView's renderer process died: the page and its answers are gone. While the answers
     * are on their way, the submit's answer decides what follows.
     */
    fun rendererGone() {
        reply = null
        initSent = false
        if (!finished && state.phase != QuestionnairePhase.SUBMITTING) {
            state = QuestionnaireState(QuestionnairePhase.LOAD_FAILED, loadFailure = LoadFailure.OTHER)
        }
    }

    /**
     * One of the page's own files did not load: the app does not contain the SDK's page, or
     * something else answered for it. Trying again cannot fix it. While the answers are on their
     * way, the submit's answer decides the result.
     */
    fun pageLoadFailed() {
        if (state.phase == QuestionnairePhase.SUBMITTING) {
            return
        }
        fail(RxError.FeatureUnavailable(RENDERER_FEATURE))
    }

    /** The device cannot show the page securely: no WebView, or one without message listeners. */
    fun webViewUnavailable() {
        fail(RxError.FeatureUnavailable(WEBVIEW_FEATURE))
    }

    /**
     * A message the page posted, as text. [sourceOrigin] and [isMainFrame] are the WebView's; [reply]
     * answers the frame that posted it.
     */
    fun onPageMessage(data: String?, sourceOrigin: String, isMainFrame: Boolean, reply: (String) -> Unit) {
        if (!isMainFrame || sourceOrigin != Renderer.ORIGIN) {
            log("questionnaire_message_refused", RxLogLevel.WARNING)
            return
        }
        val message = parsePageMessage(data)
        if (message == null) {
            log("questionnaire_message_ignored", RxLogLevel.WARNING)
            return
        }
        if (finished) {
            return
        }
        when (message) {
            PageMessage.Ready -> {
                this.reply = reply
                initSent = false
                sendInit()
            }
            is PageMessage.PageChanged -> if (state.phase == QuestionnairePhase.LOADING || state.phase == QuestionnairePhase.READY) {
                state = QuestionnaireState(QuestionnairePhase.READY, message.index, message.count)
            }
            is PageMessage.Submit -> submit(message.data)
            PageMessage.CloseRequested -> close()
            is PageMessage.Error -> pageError(message.code)
            PageMessage.Oversized -> answersTooLarge()
        }
    }

    private fun readContent() {
        val load = loader ?: return
        if (finished) {
            return
        }
        state = QuestionnaireState()
        scope.launch {
            try {
                content = load()
                sendInit()
            }
            catch (error: RxError) {
                loadFailed(error)
            }
        }
    }

    private fun loadFailed(error: RxError) {
        when {
            error is RxError.NotFound || error is RxError.Server && error.status in 200..299 -> fail(error)
            error is RxError.Network || error is RxError.Timeout ->
                state = QuestionnaireState(QuestionnairePhase.LOAD_FAILED, loadFailure = LoadFailure.NETWORK)
            else -> state = QuestionnaireState(QuestionnairePhase.LOAD_FAILED, loadFailure = LoadFailure.OTHER)
        }
    }

    /** Sends `init` once the page is ready and the content and the look are known. */
    private fun sendInit() {
        if (initSent || finished) {
            return
        }
        val reply = reply ?: return
        val content = content ?: return
        val settings = settings ?: return
        initSent = true
        reply(initMessage(content, settings))
    }

    private fun submit(data: JsonObject) {
        val submitter = submitter
        if (submitter == null || state.phase != QuestionnairePhase.READY || submitting != null) {
            log("questionnaire_message_ignored", RxLogLevel.WARNING)
            return
        }
        // The page that sent the answers; a page loaded since then expects no answer.
        val page = reply
        state = state.copy(phase = QuestionnairePhase.SUBMITTING)
        // Recorded before it starts: on the main thread's immediate dispatcher the submit runs in
        // place, and one whose answer is there at once (a refusal before any request, or an HTTP
        // answer that arrived before the call suspended) ends inside start(). Assigned after it, the
        // finished job would stay recorded and refuse every later submit.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val uid = try {
                submitter(data)
            }
            catch (error: RxError) {
                submitting = null
                submitFailed(error, page)
                return@launch
            }
            catch (cancelled: CancellationException) {
                // The session ended: the screen went, and nobody waits for an answer.
                if (!scope.isActive) {
                    throw cancelled
                }
                // A cancellation of the submit's own, such as a timeout inside it: a failed send.
                submitting = null
                submitFailed(null, page)
                return@launch
            }
            catch (_: Exception) {
                // A submit passed in by another module can fail with what is not an RxError.
                submitting = null
                submitFailed(null, page)
                return@launch
            }
            submitting = null
            if (page != null && page === reply) {
                page(submitResultMessage(null))
            }
            state = QuestionnaireState(QuestionnairePhase.SENT)
            finish(RxQuestionnaireResult.Completed(uid))
        }
        submitting = job
        job.start()
    }

    /**
     * The page posted a message too long to read, which only answers with large files can be:
     * the patient is told they are too large, as the server would, and nothing is sent.
     */
    private fun answersTooLarge() {
        val page = reply
        if (page == null || state.phase != QuestionnairePhase.READY || submitting != null) {
            log("questionnaire_message_ignored", RxLogLevel.WARNING)
            return
        }
        page(submitResultMessage(messages.tooLarge))
    }

    /** The submit failed with [error]; `null` for a failure that is not an [RxError], which gets the general text. */
    private fun submitFailed(error: RxError?, page: ((String) -> Unit)?) {
        if (error is RxError.NotFound) {
            fail(error)
            return
        }
        if (page == null || page !== reply) {
            // The page that held the answers is gone; a new one starts from the beginning.
            state = QuestionnaireState(QuestionnairePhase.LOAD_FAILED, loadFailure = LoadFailure.OTHER)
            return
        }
        val text = when {
            error == null -> messages.failed
            error.isAnswersTooLarge -> messages.tooLarge
            error is RxError.Validation -> messages.invalid
            error is RxError.Network || error is RxError.Timeout -> messages.offline
            else -> messages.failed
        }
        // The page goes back to the form with the patient's answers and shows the text.
        state = state.copy(phase = QuestionnairePhase.READY)
        page(submitResultMessage(text))
    }

    private fun pageError(code: String) {
        log("questionnaire_page_error", RxLogLevel.ERROR, mapOf("code" to (code.takeIf { it in PAGE_ERROR_CODES } ?: "unknown")))
        // While the answers are on their way, the submit's answer decides the result.
        if (code in RENDER_FAILURES && state.phase != QuestionnairePhase.SUBMITTING) {
            // The page cannot render the model: as if the questionnaire's answer had not the documented shape.
            fail(RxError.Server(200))
        }
    }

    private fun fail(error: RxError) {
        if (finished) {
            // The screen keeps showing how it ended.
            return
        }
        state = QuestionnaireState(QuestionnairePhase.UNAVAILABLE)
        finish(RxQuestionnaireResult.Failed(error))
    }

    private fun finish(result: RxQuestionnaireResult) {
        if (finished) {
            return
        }
        finished = true
        fileChooser.cancel()
        val onResult = receiver
        if (onResult != null) {
            onResult(result)
        }
        else {
            pending = result
        }
    }

    private fun log(name: String, level: RxLogLevel, attributes: Map<String, String> = emptyMap()) {
        logger?.log(RxLogEvent(name, level, attributes))
    }

    internal companion object {
        /** The feature of [RxError.FeatureUnavailable] when the device cannot show the page. */
        const val WEBVIEW_FEATURE: String = "webview"

        /** The feature of [RxError.FeatureUnavailable] when the app cannot load the SDK's page. */
        const val RENDERER_FEATURE: String = "renderer"
    }
}
