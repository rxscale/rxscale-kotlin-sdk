package com.rxscale.patient.video

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.rxscale.patient.core.JoinPayload
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.ui.RxScaleTheme
import java.time.Instant

private val CALL_PERMISSIONS = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

/**
 * The video call for [payload], from `rxScale.scheduling.join(…)`, starting with the SDK's
 * pre-join screen in your [com.rxscale.patient.core.RxTheme] colours, with your logo.
 *
 * When the patient taps "Join call", the screen asks for the camera and the microphone and then
 * starts the call full screen. It refuses to start, and reports [RxVideoEvent.Failed], when:
 * - the join token has less than 30 seconds left by its `exp` ([RxVideoFailure.TokenExpired]),
 * - the device is offline ([RxVideoFailure.Offline]; checked when the screen appears and on
 *   "Join call"),
 * - the patient does not allow the camera or the microphone ([RxVideoFailure.CameraDenied],
 *   [RxVideoFailure.MicrophoneDenied]; the screen then links to the app's settings).
 *
 * During the call [onEvent] receives [RxVideoEvent.Joined], then [RxVideoEvent.Left] or
 * [RxVideoEvent.Failed]. A call the video server ends straight away, for example because it
 * refused the token while connecting, reports [RxVideoEvent.Left]. When a call ends, the screen
 * shows the pre-join screen again, or the expired or offline state.
 *
 * Each event reaches [onEvent] once, also when the activity is recreated during the call. When
 * the app's process ended during the call, the restored screen offers to join again and reports
 * nothing, because how the call ended is not known.
 *
 * Show it in a `ComponentActivity`: it asks for the permissions through the Activity Result API.
 *
 * @param rx your [RxScale]; its theme styles the pre-join screen.
 */
@Composable
public fun RxVideoCallView(rx: RxScale, payload: JoinPayload, onEvent: (RxVideoEvent) -> Unit, modifier: Modifier = Modifier) {
    VideoCall(rx, payload, onEvent, clock = Instant::now, online = ::isOnline, modifier = modifier)
}

/** [RxVideoCallView] with its clock and connectivity check passed in. */
@Composable
internal fun VideoCall(
    rx: RxScale,
    payload: JoinPayload,
    onEvent: (RxVideoEvent) -> Unit,
    clock: () -> Instant,
    online: (Context) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val currentOnEvent by rememberUpdatedState(onEvent)
    var phase by rememberSaveable(payload) {
        mutableStateOf(startRefusal(payload.token, clock(), online(context)) ?: PreJoinPhase.READY)
    }
    var startReported by rememberSaveable(payload) { mutableStateOf(false) }
    // The call this screen started, so that a screen restored during or after it finds its events.
    var callId by rememberSaveable(payload) { mutableStateOf<String?>(null) }
    // The permission dialog is open: another tap on "Join call" must not ask again.
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(payload) {
        if (!startReported) {
            startReported = true
            phase.failure?.let { currentOnEvent(RxVideoEvent.Failed(it)) }
        }
    }

    fun refuse(refusal: PreJoinPhase) {
        phase = refusal
        refusal.failure?.let { currentOnEvent(RxVideoEvent.Failed(it)) }
    }

    fun start() {
        val refusal = startRefusal(payload.token, clock(), online(context))
        if (refusal != null) {
            refuse(refusal)
            return
        }
        callId = startJitsiCall(context, payload)
        phase = PreJoinPhase.IN_CALL
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        asking = false
        val camera = answers[Manifest.permission.CAMERA] ?: context.isGranted(Manifest.permission.CAMERA)
        val microphone = answers[Manifest.permission.RECORD_AUDIO] ?: context.isGranted(Manifest.permission.RECORD_AUDIO)
        permissionRefusal(camera, microphone)?.let(::refuse) ?: start()
    }

    fun join() {
        // A second tap before the screen changed, or while the permission dialog is open.
        if (!phase.canJoin || asking) {
            return
        }
        val refusal = startRefusal(payload.token, clock(), online(context))
        when {
            refusal != null -> refuse(refusal)
            CALL_PERMISSIONS.all(context::isGranted) -> start()
            else -> {
                asking = true
                permissions.launch(CALL_PERMISSIONS)
            }
        }
    }

    fun retryConnection() {
        startRefusal(payload.token, clock(), online(context))?.let(::refuse) ?: run { phase = PreJoinPhase.READY }
    }

    TrackedCallEvents(
        callId = callId.takeIf { phase == PreJoinPhase.IN_CALL },
        onEvent = { event ->
            phase = phaseAfter(event)
            currentOnEvent(event)
        },
        // The call's end was already reported to an earlier screen, or the process that started
        // the call has died and how the call ended is unknown.
        onUnknown = { phase = PreJoinPhase.READY },
    )

    RxScaleTheme(rx) {
        PreJoinScreen(
            phase = phase,
            title = payload.displayTitle ?: stringResource(R.string.rx_video_default_title),
            onJoin = ::join,
            onOpenSettings = { context.openAppSettings() },
            onRetryConnection = ::retryConnection,
            modifier = modifier,
        )
    }
}

private fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** The system settings of this app, where the patient can allow the camera and the microphone. */
private fun Context.openAppSettings() {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
    if (this !is Activity) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    startActivity(intent)
}
