package com.rxscale.patient.questionnaire

import android.content.ActivityNotFoundException
import android.content.Context
import android.view.View
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxFont
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleInternalApi
import com.rxscale.patient.ui.RxScaleTheme
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject
import java.util.Locale
import java.util.UUID

/**
 * The questionnaire [questionnaireId] for the patient to fill in, in your
 * [com.rxscale.patient.core.RxTheme]: a header with your logo, the page's progress and "Close",
 * and the questionnaire's pages in [locale] (English, German or Czech; any other language shows
 * the questionnaire's default language). The questionnaire's own theme from the RxScale admin
 * styles the pages, with your colours and font on top.
 *
 * The pages run in a WebView from the SDK's own copy of the renderer. They load nothing from the
 * network but the questionnaire's images, from the origin of your [RxEnvironment]: the SDK loads
 * the questionnaire and its products, and submits the answers itself.
 * [onResult] receives exactly one result:
 * - [RxQuestionnaireResult.Completed] with the anamnesis uid, once the API accepted the answers;
 * - [RxQuestionnaireResult.Cancelled] when the patient taps "Close" (or presses Escape on a keyboard);
 * - [RxQuestionnaireResult.Failed] when the questionnaire cannot be filled in.
 *
 * When the server refuses the answers, or they cannot be sent, the page stays on the patient's
 * page with their answers and says why, so they can send them again. When the questionnaire
 * cannot be loaded, the screen offers to try again.
 *
 * System back is your navigation's, except while the answers are being sent: the screen then
 * consumes it until the server answered, so that the result is not lost.
 *
 * The answers live only in the page's memory. They survive a configuration change, such as a
 * rotation or a dark-mode switch, but not leaving the screen, nor the end of the app's process.
 * After a dark-mode switch the page keeps the colours it started with, and with them the answers.
 *
 * Show it in a `ComponentActivity`: file questions open the system's file picker through the
 * Activity Result API.
 *
 * @param rx your [RxScale]; its theme styles the screen and the pages.
 */
@Composable
public fun RxQuestionnaireView(
    rx: RxScale,
    questionnaireId: String,
    locale: Locale,
    onResult: (RxQuestionnaireResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    val client = rx.questionnaires
    QuestionnaireView(
        rx = rx,
        instance = "id:$questionnaireId",
        locale = locale,
        onResult = onResult,
        load = { loadContent(client, questionnaireId) },
        submit = { client.submit(questionnaireId, it) },
        modifier = modifier,
    )
}

/**
 * [RxQuestionnaireView] for a questionnaire the caller already has: its [model], [theme] and
 * [products], with the caller's [submit], whose answer becomes [RxQuestionnaireResult.Completed].
 *
 * The page belongs to [model]: another model (by `equals`) starts over with a new page, and the
 * answers given to the old one are dropped; an equal one keeps the page. [theme] and [products]
 * are read when the page loads, with the model: a change of either alone keeps the page as it is.
 *
 * [submit] fails with an [com.rxscale.patient.core.RxError], which the screen treats as it treats
 * [QuestionnaireClient.submit]'s: a [com.rxscale.patient.core.RxError.Validation] whose one
 * message is the server's `Request body too large` shows the "too large" text. Any other
 * exception, also a cancellation of [submit]'s own (a timeout inside it), takes the patient back
 * to the page with the text that the answers could not be sent, so they can send them again. Only
 * when the screen goes does its cancellation end [submit] without an answer.
 *
 * @suppress
 */
@RxScaleInternalApi
@Composable
public fun RxQuestionnaireModelView(
    rx: RxScale,
    model: JsonObject,
    theme: JsonObject?,
    products: List<QuestionnaireProduct>,
    locale: Locale,
    submit: suspend (data: JsonObject) -> String,
    onResult: (RxQuestionnaireResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    QuestionnaireModelView(rx, model, theme, products, locale, submit, onResult, modifier)
}

/** [RxQuestionnaireModelView] with the page's message channel and the WebView passed in. */
@Composable
internal fun QuestionnaireModelView(
    rx: RxScale,
    model: JsonObject,
    theme: JsonObject?,
    products: List<QuestionnaireProduct>,
    locale: Locale,
    submit: suspend (data: JsonObject) -> String,
    onResult: (RxQuestionnaireResult) -> Unit,
    modifier: Modifier = Modifier,
    channel: MessageChannel = WebMessageChannel(),
    createWebView: (Context) -> WebView = ::WebView,
) {
    QuestionnaireView(
        rx = rx,
        instance = model,
        locale = locale,
        onResult = onResult,
        load = { QuestionnaireContent(model, theme, products) },
        submit = submit,
        modifier = modifier,
        channel = channel,
        createWebView = createWebView,
    )
}

/** The questionnaire [id] and its products, read at the same time. */
internal suspend fun loadContent(client: QuestionnaireClient, id: String): QuestionnaireContent = coroutineScope {
    val questionnaire = async { client.questionnaire(id) }
    val products = async { client.products(id) }
    val read = questionnaire.await()
    QuestionnaireContent(read.model, read.theme, products.await())
}

/**
 * The questionnaire screen with its loading, its submit, the page's message channel, the WebView
 * and the app's font files passed in. [instance] names what is shown: another one (by `equals`)
 * starts over with a new page.
 */
@Composable
internal fun QuestionnaireView(
    rx: RxScale,
    instance: Any,
    locale: Locale,
    onResult: (RxQuestionnaireResult) -> Unit,
    load: suspend () -> QuestionnaireContent,
    submit: suspend (JsonObject) -> String,
    modifier: Modifier = Modifier,
    channel: MessageChannel = WebMessageChannel(),
    createWebView: (Context) -> WebView = ::WebView,
    fonts: ((Context) -> FontFiles) = ::ResourceFontFiles,
) {
    val id = rememberSaveable(instance) { UUID.randomUUID().toString() }
    val holder: QuestionnaireHolder = viewModel(key = "com.rxscale.patient.questionnaire:$id") { QuestionnaireHolder() }
    val session = holder.session
    val activity = LocalActivity.current
    val currentLoad by rememberUpdatedState(load)
    val currentSubmit by rememberUpdatedState(submit)
    val currentOnResult by rememberUpdatedState(onResult)

    DisposableEffect(holder, session) {
        session.attach { currentOnResult(it) }
        onDispose {
            session.detach()
            // A configuration change brings the screen back with the same page; anything else ends it.
            if (activity?.isChangingConfigurations != true) {
                holder.release()
            }
        }
    }
    LaunchedEffect(session) {
        session.logger = rx.configuration.logger
        session.submitter = { currentSubmit(it) }
        session.start { currentLoad() }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        holder.session.fileChooser.onActivityResult(result.resultCode, result.data)
    }
    DisposableEffect(session, picker) {
        session.fileChooser.launcher = { intent ->
            try {
                picker.launch(intent)
                true
            }
            catch (_: ActivityNotFoundException) {
                false
            }
        }
        onDispose { session.fileChooser.launcher = null }
    }

    RxScaleTheme(rx) {
        val colors = RxScaleTheme.colors
        val font = rx.configuration.theme.font
        val messages = SubmitMessages(
            invalid = stringResource(R.string.rx_questionnaire_submit_invalid),
            offline = stringResource(R.string.rx_questionnaire_submit_offline),
            failed = stringResource(R.string.rx_questionnaire_submit_failed),
            tooLarge = stringResource(R.string.rx_questionnaire_submit_too_large),
        )
        SideEffect {
            session.messages = messages
            session.settings = PageSettings(colors, hasAppFont = font != null, locale = locale)
        }
        val state = session.state
        // Leaving while the answers are on their way would lose their result, and a second visit
        // would send them again, as a second anamnesis: system back waits for the API's answer. It
        // is the app's otherwise.
        BackHandler(enabled = state.phase == QuestionnairePhase.SUBMITTING) {}
        QuestionnaireScreen(state, onClose = session::close, onRetry = session::retry, modifier = modifier) {
            RendererPage(
                holder,
                session,
                font,
                imageOrigin(rx.configuration.environment.baseUrl),
                channel,
                createWebView,
                fonts,
                background = colors.background.toArgb(),
                covered = state.phase != QuestionnairePhase.READY,
            )
        }
    }
}

/** The WebView with the page; [covered] while the screen's own state lies over it. */
@Composable
private fun RendererPage(
    holder: QuestionnaireHolder,
    session: QuestionnaireSession,
    font: RxFont?,
    imageOrigin: String,
    channel: MessageChannel,
    createWebView: (Context) -> WebView,
    fonts: (Context) -> FontFiles,
    background: Int,
    covered: Boolean,
) {
    // A new WebView for each page: another session's (a new instance), or one loaded anew.
    key(session, session.pageGeneration) {
        AndroidView(
            factory = { context ->
                holder.webView(context) { wrapped ->
                    val webView = try {
                        createWebView(wrapped)
                    }
                    catch (_: RuntimeException) {
                        // No WebView on the device, or it is being updated.
                        null
                    }
                    val assets = rendererAssets(context.applicationContext, font, imageOrigin, fonts(context.applicationContext))
                    if (webView != null && loadRenderer(webView, session, channel, assets, imageOrigin, background)) {
                        webView
                    }
                    else {
                        webView?.destroy()
                        session.webViewUnavailable()
                        null
                    }
                } ?: View(context)
            },
            update = { view ->
                view.importantForAccessibility = if (covered) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            },
            onRelease = { view -> holder.detach(view.context.applicationContext) },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
