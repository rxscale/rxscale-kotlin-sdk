package com.rxscale.patient.video.waitingroom

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rxscale.patient.ui.RxScaleTheme
import com.rxscale.patient.video.R

/** The logo's height on the waiting-room screen; its width follows the image. */
private val LOGO_HEIGHT = 40.dp

/**
 * The screen's test tags, a stable contract for UI automation: the screen exposes them as
 * resource ids. The screen itself carries the tag of its state, `rx_waiting_state_<state>`
 * ([WaitingPhase.tag]); after the hand-over the video call's own tags (`rx_video_*`) apply.
 */
internal object WaitingRoomTags {
    const val LOGO = "rx_waiting_logo"
    const val TITLE = "rx_waiting_title"
    const val STATUS = "rx_waiting_status"
    const val MESSAGE = "rx_waiting_message"
    const val POSITION = "rx_waiting_position"
    const val ESTIMATED_WAIT = "rx_waiting_estimated_wait"
    const val DOCTORS_ONLINE = "rx_waiting_doctors_online"
    const val VISIT_REASON = "rx_waiting_visit_reason"
    const val KEEP_OPEN = "rx_waiting_keep_open"
    const val LEAVE_WARNING = "rx_waiting_leave_warning"
    const val RECONNECTING = "rx_waiting_reconnecting"
    const val PHONE_ON_FILE = "rx_waiting_phone_on_file"
    const val PHONE_PROMPT = "rx_waiting_phone_prompt"
    const val PHONE_INPUT = "rx_waiting_phone_input"
    const val PHONE_SAVE = "rx_waiting_phone_save"
    const val PHONE_ERROR = "rx_waiting_phone_error"
    const val LEAVE = "rx_waiting_leave"
    const val LEAVE_FAILED = "rx_waiting_leave_failed"
    const val RETRY = "rx_waiting_retry"
    const val REJOIN = "rx_waiting_rejoin"

    fun state(phase: WaitingPhase): String = "rx_waiting_state_${phase.tag}"
}

/** The phone section of the waiting screen. */
internal sealed interface PhoneUi {
    /** Not loaded yet, or it could not be loaded: the screen shows nothing. */
    data object Hidden : PhoneUi

    data class OnFile(val maskedNumber: String) : PhoneUi

    data class Missing(val saving: Boolean = false, val error: PhoneError? = null) : PhoneUi
}

internal enum class PhoneError { INVALID, FAILED }

/** What the patient can do on the waiting-room screen. */
internal class WaitingRoomActions(
    val onPhoneInput: (String) -> Unit = {},
    val onSavePhone: () -> Unit = {},
    val onLeave: () -> Unit = {},
    val onRetryConnect: () -> Unit = {},
    val onRejoin: () -> Unit = {},
)

/** The waiting-room screen for [state], in the app's theme; the video call replaces it in [WaitingPhase.CALL]. */
@Composable
internal fun WaitingRoomScreen(
    state: WaitingRoomState,
    visitReason: String?,
    phone: PhoneUi,
    phoneInput: String,
    actions: WaitingRoomActions,
    modifier: Modifier = Modifier,
) {
    val colors = RxScaleTheme.colors
    // As on the pre-join screen: the state's tag sits on a node of its own, so a test tag the app
    // passes in with [modifier] does not replace it.
    Box(modifier.fillMaxSize().background(colors.background), propagateMinConstraints = true) {
        Box(
            Modifier
                .semantics { testTagsAsResourceId = true }
                .testTag(WaitingRoomTags.state(state.phase)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                RxScaleTheme.logo?.let { logo ->
                    Image(
                        painter = painterResource(logo.drawableRes),
                        contentDescription = logo.contentDescription,
                        modifier = Modifier.height(LOGO_HEIGHT).testTag(WaitingRoomTags.LOGO),
                    )
                    Spacer(Modifier.height(24.dp))
                }
                Text(
                    stringResource(R.string.rx_video_waiting_title),
                    modifier = Modifier.testTag(WaitingRoomTags.TITLE).semantics { heading() },
                    color = colors.text,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                when (state.phase) {
                    WaitingPhase.CHECKING -> Checking(state, actions)
                    WaitingPhase.WAITING -> Waiting(state, visitReason, phone, phoneInput, actions)
                    WaitingPhase.CONNECTING -> Ended(R.string.rx_video_waiting_connecting, R.string.rx_video_waiting_connecting_message, failure = false)
                    WaitingPhase.CONNECT_FAILED -> {
                        when (state.connectFailure) {
                            ConnectFailure.EXPIRED -> Ended(R.string.rx_video_waiting_call_expired, R.string.rx_video_waiting_call_expired_message, failure = true)
                            ConnectFailure.NETWORK -> Ended(R.string.rx_video_waiting_connect_failed, R.string.rx_video_waiting_connect_failed_message, failure = true)
                            ConnectFailure.OTHER, null -> Ended(R.string.rx_video_waiting_connect_failed, R.string.rx_video_waiting_connect_failed_other_message, failure = true)
                        }
                        PrimaryButton(R.string.rx_video_waiting_try_again, WaitingRoomTags.RETRY, onClick = actions.onRetryConnect)
                    }
                    WaitingPhase.TIMED_OUT -> Rejoin(R.string.rx_video_waiting_timed_out, R.string.rx_video_waiting_timed_out_message, actions)
                    WaitingPhase.CANCELLED -> Rejoin(R.string.rx_video_waiting_cancelled, R.string.rx_video_waiting_ended_message, actions)
                    WaitingPhase.LEFT -> Rejoin(R.string.rx_video_waiting_left, R.string.rx_video_waiting_ended_message, actions)
                    WaitingPhase.UNAVAILABLE -> Rejoin(R.string.rx_video_waiting_unavailable, R.string.rx_video_waiting_ended_message, actions)
                    // The video call's own screen; never shown here.
                    WaitingPhase.CALL -> Unit
                }
            }
        }
    }
}

@Composable
private fun Checking(state: WaitingRoomState, actions: WaitingRoomActions) {
    Line(stringResource(R.string.rx_video_waiting_checking), WaitingRoomTags.STATUS, RxScaleTheme.colors.text, MaterialTheme.typography.titleMedium, live = true)
    Notices(state)
    Spacer(Modifier.height(32.dp))
    LeaveButton(state, actions)
}

@Composable
private fun Waiting(state: WaitingRoomState, visitReason: String?, phone: PhoneUi, phoneInput: String, actions: WaitingRoomActions) {
    val colors = RxScaleTheme.colors
    val waiting = state.waiting ?: return
    // The number and its label are one element for screen readers, which announce a new place. The
    // tag stays on the number: UI automation reads each node's own text, not the merged one.
    Column(
        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            waiting.position.toString(),
            modifier = Modifier.testTag(WaitingRoomTags.POSITION),
            color = colors.primary,
            style = MaterialTheme.typography.displayMedium,
            textAlign = TextAlign.Center,
        )
        Line(stringResource(R.string.rx_video_waiting_position_label), tag = null, colors.text, MaterialTheme.typography.titleMedium)
    }
    Spacer(Modifier.height(12.dp))
    val wait = if (waiting.estimatedWaitMinutes > 0) {
        stringResource(R.string.rx_video_waiting_estimated_wait, waiting.estimatedWaitMinutes)
    }
    else {
        stringResource(R.string.rx_video_waiting_next)
    }
    Line(wait, WaitingRoomTags.ESTIMATED_WAIT, colors.textSecondary)
    val doctors = if (waiting.doctorsOnline > 0) {
        stringResource(R.string.rx_video_waiting_doctors_online, waiting.doctorsOnline)
    }
    else {
        stringResource(R.string.rx_video_waiting_no_doctors_online)
    }
    Line(doctors, WaitingRoomTags.DOCTORS_ONLINE, colors.textSecondary)
    visitReason?.let { Line(stringResource(R.string.rx_video_waiting_visit_reason, it), WaitingRoomTags.VISIT_REASON, colors.textSecondary) }
    Notices(state)
    Phone(phone, phoneInput, actions)
    Spacer(Modifier.height(32.dp))
    LeaveButton(state, actions)
}

/** The keep-open hint, or the warning once the patient left the app, and a failed read. */
@Composable
private fun Notices(state: WaitingRoomState) {
    val colors = RxScaleTheme.colors
    Spacer(Modifier.height(20.dp))
    if (state.leftApp) {
        Line(stringResource(R.string.rx_video_waiting_leave_warning), WaitingRoomTags.LEAVE_WARNING, colors.error, live = true)
    }
    else {
        Line(stringResource(R.string.rx_video_waiting_keep_open), WaitingRoomTags.KEEP_OPEN, colors.textSecondary)
    }
    if (state.reconnecting) {
        Spacer(Modifier.height(8.dp))
        Line(stringResource(R.string.rx_video_waiting_reconnecting), WaitingRoomTags.RECONNECTING, colors.error, live = true)
    }
}

@Composable
private fun Phone(phone: PhoneUi, phoneInput: String, actions: WaitingRoomActions) {
    val colors = RxScaleTheme.colors
    when (phone) {
        PhoneUi.Hidden -> Unit
        is PhoneUi.OnFile -> {
            Spacer(Modifier.height(20.dp))
            Line(stringResource(R.string.rx_video_waiting_phone_on_file, phone.maskedNumber), WaitingRoomTags.PHONE_ON_FILE, colors.textSecondary)
        }
        is PhoneUi.Missing -> {
            Spacer(Modifier.height(24.dp))
            Line(stringResource(R.string.rx_video_waiting_phone_prompt), WaitingRoomTags.PHONE_PROMPT, colors.text)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = phoneInput,
                onValueChange = actions.onPhoneInput,
                modifier = Modifier.fillMaxWidth().testTag(WaitingRoomTags.PHONE_INPUT),
                label = { Text(stringResource(R.string.rx_video_waiting_phone_label)) },
                singleLine = true,
                enabled = !phone.saving,
                isError = phone.error != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.text,
                    unfocusedTextColor = colors.text,
                    focusedBorderColor = colors.primary,
                    unfocusedBorderColor = colors.border,
                    focusedLabelColor = colors.primary,
                    unfocusedLabelColor = colors.textSecondary,
                    cursorColor = colors.primary,
                    errorBorderColor = colors.error,
                    errorLabelColor = colors.error,
                ),
            )
            phone.error?.let { error ->
                Spacer(Modifier.height(4.dp))
                val message = when (error) {
                    PhoneError.INVALID -> R.string.rx_video_waiting_phone_invalid
                    PhoneError.FAILED -> R.string.rx_video_waiting_phone_failed
                }
                Line(stringResource(message), WaitingRoomTags.PHONE_ERROR, colors.error)
            }
            Spacer(Modifier.height(8.dp))
            SecondaryButton(
                R.string.rx_video_waiting_phone_save,
                WaitingRoomTags.PHONE_SAVE,
                enabled = phoneInput.isNotBlank() && !phone.saving,
                onClick = actions.onSavePhone,
            )
        }
    }
}

@Composable
private fun LeaveButton(state: WaitingRoomState, actions: WaitingRoomActions) {
    if (state.leaveFailed) {
        Line(stringResource(R.string.rx_video_waiting_leave_failed), WaitingRoomTags.LEAVE_FAILED, RxScaleTheme.colors.error)
        Spacer(Modifier.height(8.dp))
    }
    SecondaryButton(R.string.rx_video_waiting_leave, WaitingRoomTags.LEAVE, enabled = !state.leaving, onClick = actions.onLeave)
}

/** A state without a queue position: what happened, and what it means. */
@Composable
private fun Ended(@StringRes headline: Int, @StringRes message: Int, failure: Boolean) {
    val colors = RxScaleTheme.colors
    Line(stringResource(headline), WaitingRoomTags.STATUS, if (failure) colors.error else colors.text, MaterialTheme.typography.titleMedium, live = true)
    Spacer(Modifier.height(4.dp))
    Line(stringResource(message), WaitingRoomTags.MESSAGE, colors.textSecondary)
    Spacer(Modifier.height(32.dp))
}

@Composable
private fun Rejoin(@StringRes headline: Int, @StringRes message: Int, actions: WaitingRoomActions) {
    Ended(headline, message, failure = true)
    PrimaryButton(R.string.rx_video_waiting_rejoin, WaitingRoomTags.REJOIN, onClick = actions.onRejoin)
}

/** A centred line of text; [live] lines are announced politely by screen readers when they appear or change. */
@Composable
private fun Line(text: String, tag: String?, color: Color, style: TextStyle = MaterialTheme.typography.bodyMedium, live: Boolean = false) {
    Text(
        text,
        modifier = Modifier
            .then(if (tag == null) Modifier else Modifier.testTag(tag))
            .then(if (live) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
        color = color,
        style = style,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun PrimaryButton(@StringRes label: Int, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = RxScaleTheme.colors
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag(tag),
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
    ) {
        Text(stringResource(label))
    }
}

@Composable
private fun SecondaryButton(@StringRes label: Int, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = RxScaleTheme.colors
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag(tag),
        enabled = enabled,
        border = BorderStroke(1.dp, colors.border),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.text),
    ) {
        Text(stringResource(label))
    }
}
