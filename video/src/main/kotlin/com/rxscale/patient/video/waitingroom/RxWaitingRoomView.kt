package com.rxscale.patient.video.waitingroom

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.rxscale.patient.core.JoinPayload
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.ui.RxScaleTheme
import com.rxscale.patient.video.RxVideoEvent
import com.rxscale.patient.video.RxVideoFailure
import com.rxscale.patient.video.VideoCall
import com.rxscale.patient.video.isOnline
import com.rxscale.patient.video.isTokenExpired
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * The waiting room for [entry], from `rxScale.waitingRoom.register(…)` or made from the queue uid
 * your backend registered, in your [com.rxscale.patient.core.RxTheme] colours, with your logo.
 *
 * While the patient waits, the screen shows their place in the queue, the estimated wait, how many
 * doctors are online, the visit reason, a field for a phone number when none is on file, and
 * "Leave the queue". It reads the status every 15 seconds while the app is in the foreground
 * ([WaitingRoomClient.updates]), which keeps the patient visible to doctors.
 *
 * - When the app goes to the background, the screen says that after about two minutes away
 *   doctors no longer see the patient in the waiting room until they come back, and that the
 *   patient keeps their place. Back after more than two minutes, it checks the status again
 *   before it shows a position, and never shows the old one.
 * - When the call cannot be loaded because the entry is not allocated any more, it goes back to
 *   checking, and the next status read decides.
 * - When the call's link expires on the pre-join screen, it loads a new one.
 * - When a doctor takes the patient, it reports [RxWaitingRoomEvent.Allocated], loads the call and
 *   hands over to the video call's pre-join screen ([com.rxscale.patient.video.RxVideoCallView]),
 *   whose events arrive as [RxWaitingRoomEvent.Video].
 * - When the entry ends ([RxWaitingRoomEvent.TimedOut], [RxWaitingRoomEvent.Cancelled],
 *   [RxWaitingRoomEvent.Left], [RxWaitingRoomEvent.Failed]), it offers "Join the queue again",
 *   which reports [RxWaitingRoomEvent.RejoinRequested]: register again and show the new entry.
 *
 * Show it in a `ComponentActivity`: the video call asks for the camera and the microphone through
 * the Activity Result API.
 *
 * @param rx your [RxScale]; its theme styles the screen.
 */
@Composable
public fun RxWaitingRoomView(rx: RxScale, entry: WaitingRoomEntry, onEvent: (RxWaitingRoomEvent) -> Unit, modifier: Modifier = Modifier) {
    WaitingRoom(
        rx,
        entry,
        onEvent,
        client = rx.waitingRoom,
        elapsedRealtime = SystemClock::elapsedRealtime,
        videoClock = Instant::now,
        online = ::isOnline,
        modifier = modifier,
    )
}

/** [RxWaitingRoomView] with its client, clocks and connectivity check passed in. */
@Composable
internal fun WaitingRoom(
    rx: RxScale,
    entry: WaitingRoomEntry,
    onEvent: (RxWaitingRoomEvent) -> Unit,
    client: WaitingRoomClient,
    elapsedRealtime: () -> Long,
    videoClock: () -> Instant,
    online: (Context) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val currentOnEvent by rememberUpdatedState(onEvent)
    val scope = rememberCoroutineScope()
    var state by rememberSaveable(entry, stateSaver = WaitingRoomState.Saver) { mutableStateOf(WaitingRoomState()) }
    // The call this screen handed over to, kept in memory so a recreated screen shows the same call.
    var payload by remember(entry) { mutableStateOf(WaitingRoomCalls[entry.queueUid]) }
    var phone by remember(entry) { mutableStateOf<PhoneUi>(PhoneUi.Hidden) }
    // What the patient types stays out of the saved instance state: it is their phone number.
    var phoneInput by remember(entry) { mutableStateOf("") }
    // The polling ended with a final status the screen ignored while the patient's leave was under
    // way; a leave that then fails starts it again ([pollRuns]), so the entry keeps its heartbeat.
    var pollEnded by remember(entry) { mutableStateOf(false) }
    var pollRuns by remember(entry) { mutableIntStateOf(0) }

    /**
     * Moves to [next] and reports the event of the phase it enters, once: the ended phases are
     * entered once, and Allocated only for the entry's first allocation, also when the screen comes
     * back to checking from a call that could not be loaded.
     */
    fun moveTo(next: WaitingRoomState) {
        val before = state
        state = next
        if (next.phase == before.phase) {
            return
        }
        when (next.phase) {
            WaitingPhase.CONNECTING -> if (before.phase.polls && !before.allocationReported) currentOnEvent(RxWaitingRoomEvent.Allocated)
            WaitingPhase.TIMED_OUT -> currentOnEvent(RxWaitingRoomEvent.TimedOut)
            WaitingPhase.CANCELLED -> currentOnEvent(RxWaitingRoomEvent.Cancelled)
            WaitingPhase.LEFT -> currentOnEvent(RxWaitingRoomEvent.Left)
            else -> Unit
        }
    }

    LaunchedEffect(entry, state.phase.polls, pollRuns) {
        if (!state.phase.polls) {
            return@LaunchedEffect
        }
        try {
            client.pollEvents(entry, readAtOnce = !state.readLater).collect { event ->
                when (event) {
                    is PollEvent.Foreground -> state = if (event.inForeground) {
                        state.foregrounded(elapsedRealtime())
                    }
                    else {
                        state.backgrounded(elapsedRealtime())
                    }
                    is PollEvent.Status -> moveTo(state.received(event.status))
                    is PollEvent.Failed -> state = state.readFailed()
                }
            }
            // The flow ends only after a final status. When the screen still polls, it ignored that
            // status because a leave was under way; the leave decides what follows.
            if (state.phase.polls) {
                pollEnded = true
            }
        }
        catch (error: RxError) {
            if (state.phase.polls) {
                moveTo(state.unavailable())
                currentOnEvent(RxWaitingRoomEvent.Failed(error))
            }
        }
    }

    LaunchedEffect(entry, state.phase) {
        when (state.phase) {
            WaitingPhase.CONNECTING -> {
                // A call in memory whose link has expired is not shown: a new link is loaded instead.
                val cached = WaitingRoomCalls[entry.queueUid]?.takeUnless { isTokenExpired(it.token, videoClock()) }
                val loaded = cached ?: try {
                    client.joinPayload(entry)
                }
                catch (error: RxError) {
                    when (error) {
                        // The entry or its credential is unknown: no new attempt can load the call.
                        is RxError.NotFound -> {
                            moveTo(state.unavailable())
                            currentOnEvent(RxWaitingRoomEvent.Failed(error))
                        }
                        is RxError.Network, is RxError.Timeout -> state = state.connectFailed(ConnectFailure.NETWORK)
                        // 400: the entry is not allocated (any more), e.g. cancelled after the
                        // doctor took the patient. Trying again cannot help: back to checking,
                        // where the next status read decides.
                        is RxError.Validation -> moveTo(state.recheck())
                        else -> state = state.connectFailed(ConnectFailure.OTHER)
                    }
                    return@LaunchedEffect
                }
                if (isTokenExpired(loaded.token, videoClock())) {
                    WaitingRoomCalls.remove(entry.queueUid)
                    state = state.connectFailed(ConnectFailure.EXPIRED)
                    return@LaunchedEffect
                }
                WaitingRoomCalls[entry.queueUid] = loaded
                payload = loaded
                state = state.connected()
            }
            // A screen restored after the app's process ended has no call in memory: load it again.
            WaitingPhase.CALL -> if (payload == null) state = state.retryConnect()
            else -> Unit
        }
    }

    LaunchedEffect(entry) {
        if (state.phase.polls) {
            phone = readPhone(client, entry)
        }
    }

    fun savePhone() {
        val number = phoneInput.trim()
        val current = phone
        if (number.isEmpty() || current !is PhoneUi.Missing || current.saving) {
            return
        }
        phone = PhoneUi.Missing(saving = true)
        scope.launch {
            phone = try {
                client.setPhone(entry, number)
                phoneInput = ""
                readPhone(client, entry)
            }
            catch (_: RxError.Conflict) {
                // A number is on file, possibly this one from an attempt whose answer was lost.
                phoneInput = ""
                readPhone(client, entry)
            }
            catch (_: RxError.Validation) {
                PhoneUi.Missing(error = PhoneError.INVALID)
            }
            catch (_: RxError) {
                PhoneUi.Missing(error = PhoneError.FAILED)
            }
        }
    }

    fun leave() {
        if (!state.phase.polls || state.leaving) {
            return
        }
        state = state.leaveStarted()
        scope.launch {
            try {
                client.leave(entry)
                moveTo(state.leaveSucceeded())
            }
            catch (_: RxError) {
                state = state.leaveFailedNow()
                if (pollEnded) {
                    pollEnded = false
                    pollRuns++
                }
            }
        }
    }

    val call = payload
    if (state.phase == WaitingPhase.CALL && call != null) {
        VideoCall(
            rx,
            call,
            onEvent = { event ->
                currentOnEvent(RxWaitingRoomEvent.Video(event))
                if (event is RxVideoEvent.Failed && event.failure == RxVideoFailure.TokenExpired) {
                    // The link expired on the pre-join screen. The waiting room has no appointment to
                    // open again: it loads a new link while the entry is still allocated.
                    WaitingRoomCalls.remove(entry.queueUid)
                    state = state.retryConnect()
                }
            },
            clock = videoClock,
            online = online,
            modifier = modifier,
        )
        return
    }
    RxScaleTheme(rx) {
        WaitingRoomScreen(
            state = state,
            visitReason = entry.visitReason,
            phone = phone,
            phoneInput = phoneInput,
            actions = WaitingRoomActions(
                onPhoneInput = { phoneInput = it },
                onSavePhone = ::savePhone,
                onLeave = ::leave,
                onRetryConnect = { state = state.retryConnect() },
                onRejoin = { currentOnEvent(RxWaitingRoomEvent.RejoinRequested) },
            ),
            modifier = modifier,
        )
    }
}

/** The phone section for [entry]'s number on file; hidden when it cannot be read. */
private suspend fun readPhone(client: WaitingRoomClient, entry: WaitingRoomEntry): PhoneUi {
    val phone = try {
        client.phone(entry)
    }
    catch (_: RxError) {
        return PhoneUi.Hidden
    }
    val masked = phone.maskedNumber
    return when {
        !phone.hasPhone -> PhoneUi.Missing()
        masked != null -> PhoneUi.OnFile(masked)
        else -> PhoneUi.Hidden
    }
}

/**
 * The calls the waiting-room screens of this process handed over to, by queue uid, so that a
 * screen recreated during or after the call (a rotation, an activity the system recreated) shows
 * the same call and finds its events. In memory only, and only the last few.
 */
internal object WaitingRoomCalls {
    private const val KEPT = 4
    private val calls = LinkedHashMap<String, JoinPayload>()

    operator fun get(queueUid: String): JoinPayload? = synchronized(calls) { calls[queueUid] }

    operator fun set(queueUid: String, payload: JoinPayload): Unit = synchronized(calls) {
        calls.remove(queueUid)
        calls[queueUid] = payload
        while (calls.size > KEPT) {
            calls.remove(calls.keys.first())
        }
    }

    fun remove(queueUid: String): Unit = synchronized(calls) {
        calls.remove(queueUid)
    }

    fun clear(): Unit = synchronized(calls) { calls.clear() }
}
