package com.rxscale.patient.video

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rxscale.patient.ui.RxScaleTheme

/** The logo's height on the pre-join screen; its width follows the image. */
private val LOGO_HEIGHT = 40.dp

/**
 * The screen's test tags, a stable contract for UI automation: the screen exposes them as
 * resource ids. The screen itself carries the tag of its state ([PreJoinPhase.tag]).
 */
internal object PreJoinTags {
    const val LOGO = "rx_video_logo"
    const val TITLE = "rx_video_title"
    const val STATUS = "rx_video_status"
    const val MESSAGE = "rx_video_message"
    const val JOIN = "rx_video_join"
    const val OPEN_SETTINGS = "rx_video_open_settings"
    const val TRY_AGAIN = "rx_video_try_again"
    const val RETRY_CONNECTION = "rx_video_retry_connection"
}

/** The pre-join screen for [phase], in the app's theme. */
@Composable
internal fun PreJoinScreen(
    phase: PreJoinPhase,
    title: String,
    onJoin: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetryConnection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RxScaleTheme.colors
    // The state's tag sits on a node of its own inside the one that takes [modifier]: on a
    // single node, a test tag the app passes in would replace it. The inner node gets the outer
    // node's constraints, so the layout is the same as one node's.
    Box(modifier.fillMaxSize().background(colors.background), propagateMinConstraints = true) {
        PreJoinContent(phase, title, onJoin, onOpenSettings, onRetryConnection)
    }
}

@Composable
private fun PreJoinContent(
    phase: PreJoinPhase,
    title: String,
    onJoin: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetryConnection: () -> Unit,
) {
    val colors = RxScaleTheme.colors
    Box(
        Modifier
            .semantics { testTagsAsResourceId = true }
            .testTag(phase.tag),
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
                    modifier = Modifier.height(LOGO_HEIGHT).testTag(PreJoinTags.LOGO),
                )
                Spacer(Modifier.height(24.dp))
            }
            Text(
                title,
                modifier = Modifier.testTag(PreJoinTags.TITLE).semantics { heading() },
                color = colors.text,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            // The status line is a polite live region, so a screen reader announces each change of
            // state once: the headline when the state has one (a refusal), else the message.
            val headline = phase.headline
            headline?.let {
                Text(
                    stringResource(it),
                    modifier = Modifier.testTag(PreJoinTags.STATUS).semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (phase.failure != null) colors.error else colors.text,
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
            }
            Text(
                stringResource(phase.message),
                modifier = Modifier
                    .testTag(PreJoinTags.MESSAGE)
                    .then(if (headline == null) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
                color = colors.textSecondary,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
            when (phase) {
                PreJoinPhase.READY -> PrimaryButton(R.string.rx_video_join, PreJoinTags.JOIN, onJoin)
                PreJoinPhase.CAMERA_DENIED, PreJoinPhase.MICROPHONE_DENIED, PreJoinPhase.CAMERA_AND_MICROPHONE_DENIED -> {
                    PrimaryButton(R.string.rx_video_open_settings, PreJoinTags.OPEN_SETTINGS, onOpenSettings)
                    Spacer(Modifier.height(12.dp))
                    SecondaryButton(R.string.rx_video_try_again, PreJoinTags.TRY_AGAIN, onJoin)
                }
                PreJoinPhase.OFFLINE -> PrimaryButton(R.string.rx_video_try_again, PreJoinTags.RETRY_CONNECTION, onRetryConnection)
                PreJoinPhase.TOKEN_EXPIRED, PreJoinPhase.IN_CALL -> Unit
            }
        }
    }
}

@Composable
private fun PrimaryButton(@StringRes label: Int, tag: String, onClick: () -> Unit) {
    val colors = RxScaleTheme.colors
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag(tag),
        colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
    ) {
        Text(stringResource(label))
    }
}

@Composable
private fun SecondaryButton(@StringRes label: Int, tag: String, onClick: () -> Unit) {
    val colors = RxScaleTheme.colors
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag(tag),
        border = BorderStroke(1.dp, colors.border),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.text),
    ) {
        Text(stringResource(label))
    }
}

/** The line above the message: what went wrong; `null` while the patient can join or is in the call. */
@get:StringRes
private val PreJoinPhase.headline: Int?
    get() = when (this) {
        PreJoinPhase.READY, PreJoinPhase.IN_CALL -> null
        PreJoinPhase.CAMERA_DENIED -> R.string.rx_video_camera_denied
        PreJoinPhase.MICROPHONE_DENIED -> R.string.rx_video_microphone_denied
        PreJoinPhase.CAMERA_AND_MICROPHONE_DENIED -> R.string.rx_video_camera_and_microphone_denied
        PreJoinPhase.TOKEN_EXPIRED -> R.string.rx_video_expired
        PreJoinPhase.OFFLINE -> R.string.rx_video_offline
    }

@get:StringRes
private val PreJoinPhase.message: Int
    get() = when (this) {
        PreJoinPhase.READY -> R.string.rx_video_ready_message
        PreJoinPhase.IN_CALL -> R.string.rx_video_in_call
        PreJoinPhase.CAMERA_DENIED, PreJoinPhase.MICROPHONE_DENIED, PreJoinPhase.CAMERA_AND_MICROPHONE_DENIED ->
            R.string.rx_video_denied_message
        PreJoinPhase.TOKEN_EXPIRED -> R.string.rx_video_expired_message
        PreJoinPhase.OFFLINE -> R.string.rx_video_offline_message
    }

/** The test tag of the screen in this state; spelled out, because automation depends on it. */
private val PreJoinPhase.tag: String
    get() = when (this) {
        PreJoinPhase.READY -> "rx_video_state_ready"
        PreJoinPhase.IN_CALL -> "rx_video_state_in_call"
        PreJoinPhase.CAMERA_DENIED -> "rx_video_state_camera_denied"
        PreJoinPhase.MICROPHONE_DENIED -> "rx_video_state_microphone_denied"
        PreJoinPhase.CAMERA_AND_MICROPHONE_DENIED -> "rx_video_state_camera_and_microphone_denied"
        PreJoinPhase.TOKEN_EXPIRED -> "rx_video_state_expired"
        PreJoinPhase.OFFLINE -> "rx_video_state_offline"
    }
