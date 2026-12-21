package com.rxscale.patient.chat

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.ui.RxScaleTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * The chat of the conversation [conversationUid] with the patient's doctor, in your
 * [com.rxscale.patient.core.RxTheme] colours, with your logo. It needs
 * [com.rxscale.patient.core.RxScaleConfiguration.chatTokenProvider] (see [ChatClient]).
 *
 * The screen shows the messages ([ChatClient.messages]) with the patient's and the doctor's apart
 * and a separator for each day, a placeholder for a deleted message, "Your doctor is typing…", and a
 * field to write in. A message the patient sends shows at once; one that could not be sent stays
 * with "Send again". While the screen is resumed, it marks as read the newest message on screen and
 * tells the doctor when the patient types. A message the list has not reached is not marked, and a
 * mark that did not reach the API is sent again. A send goes on when the patient leaves the screen.
 *
 * When the chat cannot be loaded, for example because your provider fails without a connection,
 * the screen says so and offers "Try again". It also tries again by itself while the app is in the
 * foreground: after 4 seconds, then 8, 16 and 32 seconds, then every 60 seconds, and at once when
 * the app comes back to the foreground. When the chat is open but its first read fails for the
 * connection, it says the patient is offline and loads by itself once the connection is back. When
 * chat is switched off for the organisation while the chat is open, or there is no such
 * conversation, it says the chat is not available. When the API refuses the patient's access (also
 * for an organisation without chat, whose invites the API refuses), it offers "Try again", which
 * asks your chat token provider for a new invite. Each of these is reported as
 * [RxChatEvent.Failed].
 *
 * Events reach [onEvent] only while the screen is shown. A send under way when the patient leaves
 * the screen still finishes; only its [RxChatEvent.MessageSent] or [RxChatEvent.SendFailed] is not
 * reported. Across a configuration change the screen keeps its state, reports nothing again and
 * does not ask your provider again; an event in between waits for the recreated screen.
 *
 * What the patient types and the screen's state are kept in memory across configuration changes,
 * never in the saved instance state. Show the screen in an activity (it keeps them in the
 * activity's `ViewModelStore`).
 *
 * @param rx your [RxScale]; its theme styles the screen.
 * @param onEvent what happened on the screen; no event carries message text.
 */
@Composable
public fun RxChatView(rx: RxScale, conversationUid: String, onEvent: (RxChatEvent) -> Unit, modifier: Modifier = Modifier) {
    val zone = remember { ZoneId.systemDefault() }
    ChatView(rx, conversationUid, onEvent, client = rx.chat, zone = zone, today = { LocalDate.now(zone) }, modifier = modifier)
}

/** What the patient is typing, kept across configuration changes in memory only. */
internal class ChatDraft : ViewModel() {
    var text: String by mutableStateOf("")
}

/**
 * One chat screen's own state, kept across configuration changes in memory only: what it shows,
 * what it has reported, how it starts over, and where its events go. When the screen leaves, other
 * than for a configuration change, nothing it reports reaches the app until it shows again.
 */
internal class ChatScreenModel : ViewModel() {
    var snapshot: ChatSnapshot? by mutableStateOf(null)

    /** The uids the screen showed when it first showed the conversation; `null` until then. */
    var firstShown: Set<String>? by mutableStateOf(null)

    /** Each start reads the chat anew: the first one, "Try again" after a failure, a start over by itself. */
    var starts: Int by mutableIntStateOf(0)

    /** The start the screen last watched: a screen recreated by a configuration change watches it again. */
    var watched: Int = -1

    /** The failed state last reported as [RxChatEvent.Failed]; not reported again while the screen stays in it. */
    var reported: ChatPhase? = null

    /** Starts over by itself after failures in a row, and the failure last counted. */
    var restarts: Int = 0
    var counted: RxError? = null

    /** The screen starts over by itself: until the new start says more, it keeps showing the failure. */
    var restarting: Boolean = false

    private var listener: ((RxChatEvent) -> Unit)? = null
    private val waiting = ArrayList<RxChatEvent>()
    private var shown = false

    /** Passes [event] to the app; while the screen is recreated, when it is back. On the main thread. */
    fun report(event: RxChatEvent) {
        val to = listener
        if (to != null) {
            to(event)
        }
        else if (shown) {
            waiting += event
        }
    }

    fun listen(onEvent: (RxChatEvent) -> Unit) {
        listener = onEvent
        shown = true
        val queued = waiting.toList()
        waiting.clear()
        queued.forEach(onEvent)
    }

    /**
     * The screen goes. For a configuration change it comes back with this model, so events wait
     * for it. Otherwise they are dropped until it shows again, and the model lets go of the
     * messages: it may stay in its owner's `ViewModelStore` until that owner is cleared, because a
     * screen that left for good cannot be told from one a navigation library brings back, and the
     * store cannot remove one model. It then holds only uids and counters.
     */
    fun leave(forConfigurationChange: Boolean) {
        listener = null
        if (!forConfigurationChange) {
            shown = false
            waiting.clear()
            snapshot = null
        }
    }

    override fun onCleared(): Unit = leave(forConfigurationChange = false)
}

/** [RxChatView] with its client and its clock passed in. */
@Composable
internal fun ChatView(
    rx: RxScale,
    conversationUid: String,
    onEvent: (RxChatEvent) -> Unit,
    client: ChatClient,
    zone: ZoneId,
    today: () -> LocalDate,
    modifier: Modifier = Modifier,
) {
    val currentOnEvent by rememberUpdatedState(onEvent)
    val scope = rememberCoroutineScope()
    val draft = viewModel(key = "rx_chat_draft_$conversationUid") { ChatDraft() }
    // Saved with the screen, so a configuration change finds the same model; a new screen gets its own.
    val instance = rememberSaveable(conversationUid) { UUID.randomUUID().toString() }
    val model = viewModel(key = "rx_chat_screen_$instance") { ChatScreenModel() }
    val activity = LocalActivity.current
    var typing by remember(model) { mutableStateOf(false) }

    DisposableEffect(model) {
        model.listen { currentOnEvent(it) }
        onDispose {
            model.leave(forConfigurationChange = activity?.isChangingConfigurations == true)
        }
    }

    LaunchedEffect(model, model.starts) {
        val restart = model.watched != model.starts
        model.watched = model.starts
        try {
            client.snapshots(conversationUid, restart).collect { snapshot ->
                // Starting over by itself, the screen keeps showing the failure until a read has an
                // outcome: the messages kept in memory are no outcome.
                if (model.restarting && !snapshot.answered) {
                    return@collect
                }
                model.restarting = false
                model.snapshot = snapshot
                if (snapshot.answered && snapshot.failure == null && snapshot.readError == null && snapshot.messages != null) {
                    // A read that worked: a failure after it is a new one, and its restarts wait 4 s again.
                    model.reported = null
                    model.restarts = 0
                }
            }
        }
        catch (error: RxError) {
            model.snapshot = ChatSnapshot(messages = null, failure = error)
        }
    }

    val state = chatScreenState(model.snapshot, typing)
    val failure = model.snapshot?.failure

    LaunchedEffect(model, model.starts, state.phase.showsConversation) {
        if (!state.phase.showsConversation) {
            typing = false
            return@LaunchedEffect
        }
        // The indicator is a hint: a typing status that cannot be read shows nothing.
        client.typingStatus(conversationUid).catch { if (it is RxError) emit(false) else throw it }.collect { typing = it }
    }

    LaunchedEffect(model, state.phase.showsConversation) {
        if (state.phase.showsConversation) {
            if (model.firstShown == null) {
                model.firstShown = state.messages.mapNotNull { it.uid }.toSet()
                model.report(RxChatEvent.Opened)
            }
        }
    }

    // A failure that ended the reads, or a first read's failure the screen shows as "could not be
    // loaded" while it reads again by itself.
    val shownFailure = failure ?: model.snapshot?.readError?.takeIf { state.phase == ChatPhase.LOAD_FAILED }
    LaunchedEffect(model, shownFailure) {
        if (shownFailure != null && model.reported != state.phase) {
            model.reported = state.phase
            model.report(RxChatEvent.Failed(shownFailure))
        }
    }

    // A chat that could not be loaded starts over by itself while the app is in the foreground.
    val restartsByItself = failure != null && state.phase == ChatPhase.LOAD_FAILED
    LaunchedEffect(model, failure, restartsByItself) {
        if (!restartsByItself) {
            return@LaunchedEffect
        }
        if (model.counted !== failure) {
            model.counted = failure
            model.restarts++
        }
        // Off the main thread's clock, which tests on a paused looper do not move.
        val back = withContext(Dispatchers.Default) { awaitRestart(client.foreground, client.timings, model.restarts) }
        if (back) {
            model.restarts = 0
        }
        model.restarting = true
        model.starts++
    }

    // What the patient sees is read: the newest message on screen, and only while this screen is
    // resumed. The process foreground still decides whether new messages are read.
    val lifecycle = (LocalActivity.current as? LifecycleOwner)?.lifecycle
    var resumed by remember(lifecycle) {
        mutableStateOf(lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false)
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { owner, _ ->
            resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    var visibleSequences by remember(conversationUid) { mutableStateOf(emptySet<Long>()) }
    var marked by remember(conversationUid) { mutableStateOf<Long?>(null) }
    val markedUpTo = marked
    val pending = visibleReadTarget(visibleSequences, state.messages, resumed)?.takeIf { markedUpTo == null || it > markedUpTo }
    LaunchedEffect(conversationUid, pending) {
        val upTo = pending ?: return@LaunchedEffect
        while (isActive) {
            try {
                client.markRead(conversationUid, upTo)
                marked = upTo
                return@LaunchedEffect
            }
            catch (error: CancellationException) {
                throw error
            }
            catch (_: RxError) {
                delay(client.timings.poll)
            }
        }
    }

    fun deliver(send: suspend () -> Unit) {
        // In the client's scope: a send goes on when the patient leaves the screen. It reports to
        // the screen only while the screen shows.
        client.launch(Dispatchers.Main.immediate) {
            try {
                send()
                model.report(RxChatEvent.MessageSent)
            }
            catch (error: RxError) {
                model.report(RxChatEvent.SendFailed(error))
            }
            catch (_: IllegalArgumentException) {
                // A second tap on "Send again" while the first one already sends it.
            }
        }
    }

    val actions = ChatActions(
        onDraft = { text ->
            draft.text = text
            // White space as a message counts it: nothing the patient could send.
            if (trimMessage(text).isNotEmpty()) {
                scope.launch {
                    try {
                        client.typing(conversationUid)
                    }
                    catch (_: RxError) {
                        // Only a hint for the doctor.
                    }
                }
            }
        },
        onSend = {
            val text = draft.text
            if (composerState(text).canSend) {
                draft.text = ""
                deliver { client.send(conversationUid, text) }
            }
        },
        onSendAgain = { message -> deliver { client.retry(conversationUid, message) } },
        onTryAgain = {
            model.reported = null
            model.restarts = 0
            model.restarting = false
            if (model.snapshot?.failure != null) model.starts++ else client.refresh(conversationUid)
        },
    )

    RxScaleTheme(rx) {
        ChatScreen(
            state = state,
            draft = draft.text,
            actions = actions,
            zone = zone,
            today = today(),
            modifier = modifier,
            announcement = model.firstShown?.let { announcement(state.messages, it) },
            onVisibleSequences = { visibleSequences = it },
        )
    }
}
