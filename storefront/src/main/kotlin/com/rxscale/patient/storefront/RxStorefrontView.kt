package com.rxscale.patient.storefront

import android.content.ActivityNotFoundException
import android.content.Context
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.appForeground
import com.rxscale.patient.questionnaire.RxQuestionnaireModelView
import com.rxscale.patient.questionnaire.RxQuestionnaireResult
import com.rxscale.patient.ui.RxScaleTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

/**
 * The whole request flow of your storefront ([com.rxscale.patient.core.RxScaleConfiguration.storefront]),
 * in your [com.rxscale.patient.core.RxTheme], step by step:
 *
 * 1. the patient's email address, to which the storefront sends a 6-digit code;
 * 2. the code, valid for 15 minutes, with "Send a new code";
 * 3. the storefront's questionnaire;
 * 4. the further details the storefront asks for, if any (a date of birth makes sure the patient
 *    is 18);
 * 5. the home address and the pharmacy's email address, to which the signed prescription goes;
 * 6. the review fee and the texts to confirm;
 * 7. the payment, on the payment provider's page in a Custom Tab;
 * 8. the request's status.
 *
 * Back goes to the previous step and keeps what the patient entered. A confirmed address stays
 * confirmed for an hour from the code request, so back on the email step the same address goes on
 * without a new code. Going back to the questionnaire starts it over; its new answers replace the
 * ones before. On the code, questionnaire, details, address and review steps, system back waits for
 * a call under way. On the other steps (email, payment, status, and those that load the storefront
 * or say it cannot be used) system back is your navigation's: it leaves the screen, which drops
 * what the patient entered and cancels a call under way. If the confirmation is no longer usable
 * when the patient pays, the patient confirms the address again and comes back to the review.
 *
 * The request asks the doctor to review the questionnaire's answers; it names no medicines. To
 * name them, build the request yourself with [StorefrontClient.submitRequest].
 *
 * **Payment.** The payment page opens in a Custom Tab, and only an `https` page. The patient pays
 * and closes it; the screen reads the request's status at once when the app is back in the
 * foreground, and goes on to the status. Nothing is read while the app is in the background. While
 * the payment is awaited the status is read every 4 seconds, once it is paid every 15 seconds, and
 * while a doctor has it every minute; a finished request (paid and signed or declined, refunded, or
 * a payment that did not go through) is read again only when the app returns to the foreground. A
 * state this SDK version does not know shows that the request is being processed.
 *
 * **Coming back.** The tracking token of the submitted request, and its payment page while the
 * request may await payment, are kept in the app's private storage, encrypted
 * ([StorefrontClient.savedTrackingToken]). When the screen opens and a request is kept, it shows
 * that request's status: with "Open the payment page again" while it awaits payment, and with
 * "Start a new request" once nothing more happens to it. Everything else the patient entered lives
 * only in memory: it survives back and a configuration change, such as a rotation, but not leaving
 * the screen, nor the end of the app's process. Call [StorefrontClient.forgetTrackingToken] when
 * the patient signs out.
 *
 * **Questionnaires with files.** The storefront takes no file answers, so a questionnaire with a
 * file or signature question is refused before the patient starts: the screen says the storefront
 * is not available here and reports [RxStorefrontEvent.Failed] with
 * [RxError.FeatureUnavailable] (`file_questions`).
 *
 * Show it in a `ComponentActivity`: the questionnaire step uses the Activity Result API, and the
 * screen keeps its state in the activity's `ViewModelStore`.
 *
 * @param rx your [RxScale]; its theme styles the screen, and its storefront is the one asked.
 * @param onEvent what happened; no event carries anything the patient entered, or a token.
 */
@Composable
public fun RxStorefrontView(rx: RxScale, onEvent: (RxStorefrontEvent) -> Unit, modifier: Modifier = Modifier) {
    StorefrontView(
        rx = rx,
        onEvent = onEvent,
        calls = { rx.storefront.calls() },
        modifier = modifier,
    )
}

/**
 * One storefront screen's flow, kept across configuration changes in memory. Across the death of
 * the app's process only its [SavedProgress] is kept, in [saved]: the step, the address and when
 * the code was asked for.
 */
internal class StorefrontHolder(private val saved: SavedStateHandle = SavedStateHandle()) : ViewModel() {
    private var flow: StorefrontFlow? = null

    /** The flow, created with what was saved before the process ended, if anything. */
    fun flow(create: (restored: SavedProgress?) -> StorefrontFlow): StorefrontFlow = flow ?: create(restoredProgress()).also { created ->
        flow = created
        saved.setSavedStateProvider(SAVED_PROGRESS) { created.savedProgress()?.toBundle() ?: Bundle() }
    }

    private fun restoredProgress(): SavedProgress? = saved.get<Bundle>(SAVED_PROGRESS)?.toSavedProgress()

    /** The screen left for good: the flow stops and drops the patient's entries, saved ones too. */
    fun release() {
        flow?.release()
        flow = null
        saved.clearSavedStateProvider(SAVED_PROGRESS)
        saved.remove<Bundle>(SAVED_PROGRESS)
    }

    override fun onCleared(): Unit = release()

    private companion object {
        const val SAVED_PROGRESS = "com.rxscale.patient.storefront:progress"
    }
}

internal fun SavedProgress.toBundle(): Bundle = Bundle().apply {
    putString(STEP, step.name)
    putString(EMAIL, email)
    codeRequestedAt?.let { putLong(CODE_REQUESTED_AT, it.inWholeMilliseconds) }
}

/** What [toBundle] wrote; `null` for an empty or unreadable bundle. */
internal fun Bundle.toSavedProgress(): SavedProgress? {
    val step = getString(STEP)?.let { name -> StorefrontStep.entries.firstOrNull { it.name == name } } ?: return null
    val email = getString(EMAIL) ?: return null
    val codeRequestedAt = if (containsKey(CODE_REQUESTED_AT)) getLong(CODE_REQUESTED_AT).milliseconds else null
    return SavedProgress(step, email, codeRequestedAt)
}

private const val STEP = "step"
private const val EMAIL = "email"
private const val CODE_REQUESTED_AT = "code_requested_at_ms"

/** Opens [url] for the patient to pay; `false` when no app can show it. */
internal fun openInCustomTab(context: Context, url: String): Boolean = try {
    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, url.toUri())
    true
}
catch (_: ActivityNotFoundException) {
    false
}

/** [RxStorefrontView] with its calls, its clock, the payment page and the questionnaire step passed in. */
@Composable
internal fun StorefrontView(
    rx: RxScale,
    onEvent: (RxStorefrontEvent) -> Unit,
    calls: () -> StorefrontCalls,
    modifier: Modifier = Modifier,
    foreground: () -> Flow<Boolean> = ::appForeground,
    timings: StatusTimings = StatusTimings(),
    today: () -> LocalDate = LocalDate::now,
    openPage: (Context, String) -> Boolean = ::openInCustomTab,
    questionnaire: @Composable (StorefrontQuestionnaire, submit: suspend (JsonObject) -> String, onResult: (RxQuestionnaireResult) -> Unit) -> Unit =
        { content, submit, onResult -> DefaultQuestionnaire(rx, content, submit, onResult) },
) {
    val currentOnEvent by rememberUpdatedState(onEvent)
    // Saved with the screen, so a configuration change finds the same flow; a new screen gets its own.
    val instance = rememberSaveable { UUID.randomUUID().toString() }
    val holder: StorefrontHolder = viewModel(key = "com.rxscale.patient.storefront:$instance") { StorefrontHolder(createSavedStateHandle()) }
    val flow = holder.flow { restored ->
        StorefrontFlow(
            calls = calls(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            foreground = foreground(),
            timings = timings,
            today = today,
            apiBaseUrl = rx.configuration.environment.baseUrl,
            restored = restored,
        )
    }
    val activity = LocalActivity.current
    val context = LocalContext.current

    DisposableEffect(flow) {
        flow.listen { currentOnEvent(it) }
        flow.start()
        onDispose {
            val changing = activity?.isChangingConfigurations == true
            flow.leave(forConfigurationChange = changing)
            if (!changing) {
                holder.release()
            }
        }
    }

    val page = flow.paymentPage
    LaunchedEffect(flow, page) {
        if (page != null) {
            if (openPage(context, page)) flow.paymentOpened() else flow.paymentPageFailed()
        }
    }

    val state = flow.state
    BackHandler(enabled = flow.canGoBack) { flow.back() }
    RxScaleTheme(rx) {
        StorefrontScreen(
            state = state,
            actions = StorefrontActions(
                onBack = { flow.back() },
                onTryAgain = flow::tryAgain,
                onEmail = flow::setEmail,
                onSendCode = flow::sendCode,
                onCode = flow::setCode,
                onConfirm = flow::confirmCode,
                onResend = flow::resendCode,
                onProfile = flow::setProfile,
                onContinueDetails = flow::continueDetails,
                onAddress = flow::setAddress,
                onPharmacyEmail = flow::setPharmacyEmail,
                onContinueAddress = flow::continueAddress,
                onAcknowledgment = flow::toggleAcknowledgment,
                onPay = flow::pay,
                onOpenPayment = flow::openPaymentAgain,
                onNewRequest = flow::newRequest,
            ),
            canGoBack = flow.canGoBack,
            modifier = modifier,
            questionnaire = {
                val content = state.configurator?.questionnaire
                if (content != null) {
                    questionnaire(
                        content,
                        { answers ->
                            flow.collectAnswers(answers)
                            // The storefront sends the answers with the request; the page needs no uid.
                            ""
                        },
                        { result ->
                            when (result) {
                                is RxQuestionnaireResult.Completed -> flow.questionnaireCompleted()
                                RxQuestionnaireResult.Cancelled -> flow.questionnaireClosed()
                                is RxQuestionnaireResult.Failed -> flow.questionnaireFailed(result.error)
                            }
                        },
                    )
                }
            },
        )
    }
}

/** The questionnaire step: the SDK's questionnaire screen with the storefront's questionnaire. */
@Composable
private fun DefaultQuestionnaire(
    rx: RxScale,
    content: StorefrontQuestionnaire,
    submit: suspend (JsonObject) -> String,
    onResult: (RxQuestionnaireResult) -> Unit,
) {
    RxQuestionnaireModelView(
        rx = rx,
        model = content.model,
        theme = content.theme,
        products = emptyList(),
        locale = LocalConfiguration.current.locales[0],
        submit = submit,
        onResult = onResult,
    )
}
