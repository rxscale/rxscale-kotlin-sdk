package com.rxscale.patient.questionnaire

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rxscale.patient.ui.RxScaleTheme

/** The logo's height in the header; its width follows the image. */
private val LOGO_HEIGHT = 32.dp

/**
 * The screen's test tags, a stable contract for UI automation: the screen exposes them as
 * resource ids. The screen carries the tag of its state, `rx_questionnaire_state_<state>`
 * ([QuestionnairePhase.tag]). The questions are the page's, inside [PAGE].
 */
internal object QuestionnaireTags {
    const val LOGO = "rx_questionnaire_logo"
    const val CLOSE = "rx_questionnaire_close"
    const val PROGRESS = "rx_questionnaire_progress"
    const val PAGE = "rx_questionnaire_page"
    const val STATUS = "rx_questionnaire_status"
    const val MESSAGE = "rx_questionnaire_message"
    const val RETRY = "rx_questionnaire_retry"

    fun state(phase: QuestionnairePhase): String = "rx_questionnaire_state_${phase.tag}"
}

/**
 * The native chrome around the questionnaire page, in the app's theme: a header with the logo,
 * the page's progress and "Close", and over [page] the loading, sending, sent and failure states.
 */
@Composable
internal fun QuestionnaireScreen(
    state: QuestionnaireState,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    page: @Composable () -> Unit,
) {
    val colors = RxScaleTheme.colors
    // As on the other SDK screens: the state's tag sits on a node of its own, so a test tag the app
    // passes in with [modifier] does not replace it.
    Box(modifier.fillMaxSize().background(colors.background), propagateMinConstraints = true) {
        Column(Modifier.semantics { testTagsAsResourceId = true }.testTag(QuestionnaireTags.state(state.phase))) {
            Header(state, onClose)
            Box(Modifier.weight(1f).fillMaxWidth(), propagateMinConstraints = true) {
                Box(Modifier.testTag(QuestionnaireTags.PAGE), propagateMinConstraints = true) { page() }
                if (state.phase != QuestionnairePhase.READY) {
                    Overlay(state, onRetry)
                }
            }
        }
    }
}

@Composable
private fun Header(state: QuestionnaireState, onClose: () -> Unit) {
    val colors = RxScaleTheme.colors
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RxScaleTheme.logo?.let { logo ->
                Image(
                    painter = painterResource(logo.drawableRes),
                    contentDescription = logo.contentDescription,
                    modifier = Modifier.height(LOGO_HEIGHT).testTag(QuestionnaireTags.LOGO),
                )
            }
            Spacer(Modifier.weight(1f))
            if (state.canClose) {
                TextButton(onClick = onClose, modifier = Modifier.testTag(QuestionnaireTags.CLOSE)) {
                    Text(stringResource(R.string.rx_questionnaire_close), color = colors.primary)
                }
            }
        }
        if (state.phase == QuestionnairePhase.READY && state.pageCount > 0) {
            val page = (state.pageIndex + 1).coerceAtMost(state.pageCount)
            Text(
                stringResource(R.string.rx_questionnaire_progress, page, state.pageCount),
                modifier = Modifier.padding(horizontal = 16.dp).testTag(QuestionnaireTags.PROGRESS)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.textSecondary,
                style = MaterialTheme.typography.labelLarge,
            )
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { page.toFloat() / state.pageCount },
                modifier = Modifier.fillMaxWidth(),
                color = colors.primary,
                trackColor = colors.border,
                drawStopIndicator = {},
                gapSize = 0.dp,
            )
        }
        else {
            HorizontalDivider(color = colors.border)
        }
    }
}

@Composable
private fun Overlay(state: QuestionnaireState, onRetry: () -> Unit) {
    val colors = RxScaleTheme.colors
    Box(Modifier.fillMaxSize().background(colors.background), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 480.dp).padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (state.phase) {
                QuestionnairePhase.LOADING -> Working(R.string.rx_questionnaire_loading)
                QuestionnairePhase.SUBMITTING -> Working(R.string.rx_questionnaire_submitting)
                QuestionnairePhase.SENT -> Status(R.string.rx_questionnaire_sent, R.string.rx_questionnaire_sent_message)
                QuestionnairePhase.LOAD_FAILED -> {
                    val message = if (state.loadFailure == LoadFailure.NETWORK) {
                        R.string.rx_questionnaire_load_failed_network_message
                    }
                    else {
                        R.string.rx_questionnaire_load_failed_message
                    }
                    Status(R.string.rx_questionnaire_load_failed, message)
                    Button(
                        onClick = onRetry,
                        modifier = Modifier.testTag(QuestionnaireTags.RETRY),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
                    ) {
                        Text(stringResource(R.string.rx_questionnaire_try_again))
                    }
                }
                QuestionnairePhase.UNAVAILABLE -> Status(R.string.rx_questionnaire_unavailable, R.string.rx_questionnaire_unavailable_message)
                QuestionnairePhase.READY, QuestionnairePhase.CLOSED -> Unit
            }
        }
    }
}

@Composable
private fun Working(text: Int) {
    val colors = RxScaleTheme.colors
    CircularProgressIndicator(Modifier.size(40.dp), color = colors.primary, trackColor = colors.border)
    Text(
        stringResource(text),
        modifier = Modifier.testTag(QuestionnaireTags.STATUS).semantics { liveRegion = LiveRegionMode.Polite },
        color = colors.text,
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun Status(title: Int, message: Int) {
    val colors = RxScaleTheme.colors
    Text(
        stringResource(title),
        modifier = Modifier.testTag(QuestionnaireTags.STATUS).semantics {
            heading()
            liveRegion = LiveRegionMode.Polite
        },
        color = colors.text,
        style = MaterialTheme.typography.headlineSmall,
        textAlign = TextAlign.Center,
    )
    Text(
        stringResource(message),
        modifier = Modifier.testTag(QuestionnaireTags.MESSAGE),
        color = colors.textSecondary,
        style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center,
    )
}
