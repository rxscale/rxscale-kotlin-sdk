package com.rxscale.patient.chat

import android.text.format.DateFormat
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.rxscale.patient.ui.RxScaleTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.LocalDate
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

/** The logo's height in the chat's header; its width follows the image. */
private val LOGO_HEIGHT = 28.dp

private val BUBBLE = RoundedCornerShape(16.dp)

/**
 * The screen's test tags, a stable contract for UI automation: the screen exposes them as
 * resource ids. The screen itself carries the tag of its state, `rx_chat_state_<state>`
 * ([ChatPhase.tag]), on a node of its own.
 */
internal object ChatTags {
    const val LOGO = "rx_chat_logo"
    const val TITLE = "rx_chat_title"
    const val STATUS = "rx_chat_status"
    const val STATUS_DETAIL = "rx_chat_status_detail"
    const val TRY_AGAIN = "rx_chat_try_again"
    const val MESSAGES = "rx_chat_messages"
    const val EMPTY = "rx_chat_empty"
    const val DAY = "rx_chat_day"
    const val MESSAGE = "rx_chat_message"
    const val MESSAGE_TEXT = "rx_chat_message_text"
    const val MESSAGE_DELETED = "rx_chat_message_deleted"
    const val MESSAGE_UNAVAILABLE = "rx_chat_message_unavailable"
    const val MESSAGE_TIME = "rx_chat_message_time"
    const val MESSAGE_SENDING = "rx_chat_message_sending"
    const val MESSAGE_FAILED = "rx_chat_message_failed"
    const val SEND_AGAIN = "rx_chat_send_again"
    const val RECONNECTING = "rx_chat_reconnecting"
    const val TYPING = "rx_chat_typing"
    const val INPUT = "rx_chat_input"
    const val SEND = "rx_chat_send"
    const val TOO_LONG = "rx_chat_too_long"
    const val ANNOUNCEMENT = "rx_chat_announcement"
    const val MESSAGE_SENDER = "rx_chat_message_sender"

    fun state(phase: ChatPhase): String = "rx_chat_state_${phase.tag}"
}

/** What the patient can do on the chat screen. */
internal class ChatActions(
    val onDraft: (String) -> Unit = {},
    val onSend: () -> Unit = {},
    val onSendAgain: (ChatMessage) -> Unit = {},
    val onTryAgain: () -> Unit = {},
)

/**
 * The chat screen for [state], in the app's theme. Screen readers announce [announcement] when it
 * changes; [zone] and [today] place the day separators.
 */
@Composable
internal fun ChatScreen(
    state: ChatScreenState,
    draft: String,
    actions: ChatActions,
    zone: ZoneId,
    today: LocalDate,
    modifier: Modifier = Modifier,
    announcement: ChatMessage? = null,
    onVisibleSequences: (Set<Long>) -> Unit = {},
) {
    val locale = locale()
    val twentyFourHours = twentyFourHours()
    val timeFormat = remember(locale, twentyFourHours) { timeFormatter(locale, twentyFourHours) }
    CompositionLocalProvider(LocalTimeFormat provides timeFormat) {
        Screen(state, draft, actions, zone, today, modifier, announcement, onVisibleSequences)
    }
}

/** The time format of the messages on this screen. */
private val LocalTimeFormat = staticCompositionLocalOf { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT) }

/**
 * The device's 24-hour setting. The patient changes it in the system settings, outside the app, so
 * it is read again each time the activity resumes.
 */
@Composable
private fun twentyFourHours(): Boolean {
    val context = LocalContext.current
    val lifecycle = (LocalActivity.current as? LifecycleOwner)?.lifecycle
    var twentyFourHours by remember(context) { mutableStateOf(DateFormat.is24HourFormat(context)) }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                twentyFourHours = DateFormat.is24HourFormat(context)
            }
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    return twentyFourHours
}

@Composable
private fun Screen(
    state: ChatScreenState,
    draft: String,
    actions: ChatActions,
    zone: ZoneId,
    today: LocalDate,
    modifier: Modifier,
    announcement: ChatMessage?,
    onVisibleSequences: (Set<Long>) -> Unit,
) {
    val colors = RxScaleTheme.colors
    // As on the other screens: the state's tag sits on a node of its own, so a test tag the app
    // passes in with [modifier] does not replace it.
    Box(modifier.fillMaxSize().background(colors.background), propagateMinConstraints = true) {
        Column(
            Modifier
                .semantics { testTagsAsResourceId = true }
                .testTag(ChatTags.state(state.phase))
                .imePadding(),
        ) {
            Header()
            HorizontalDivider(color = colors.border)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (state.phase) {
                    ChatPhase.LOADING -> Loading()
                    ChatPhase.READY, ChatPhase.EMPTY -> Conversation(state, zone, today, actions, onVisibleSequences)
                    ChatPhase.OFFLINE -> Status(R.string.rx_chat_offline, R.string.rx_chat_offline_message, actions)
                    ChatPhase.LOAD_FAILED -> Status(R.string.rx_chat_load_failed, R.string.rx_chat_load_failed_message, actions)
                    ChatPhase.UNAVAILABLE -> Status(R.string.rx_chat_unavailable, R.string.rx_chat_unavailable_message, actions = null)
                    ChatPhase.UNAUTHORIZED -> Status(R.string.rx_chat_unauthorized, R.string.rx_chat_unauthorized_message, actions)
                }
                if (state.phase.showsConversation) {
                    Announcement(announcement, zone, Modifier.align(Alignment.BottomCenter))
                }
            }
            if (state.phase.showsConversation) {
                Typing(state.doctorTyping)
                Composer(draft, actions)
            }
        }
    }
}

@Composable
private fun Header() {
    val colors = RxScaleTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        RxScaleTheme.logo?.let { logo ->
            Image(
                painter = painterResource(logo.drawableRes),
                contentDescription = logo.contentDescription,
                modifier = Modifier.height(LOGO_HEIGHT).testTag(ChatTags.LOGO),
            )
            Spacer(Modifier.width(12.dp))
        }
        Text(
            stringResource(R.string.rx_chat_title),
            modifier = Modifier.testTag(ChatTags.TITLE).semantics { heading() },
            color = colors.text,
            style = MaterialTheme.typography.titleLarge,
        )
    }
}

@Composable
private fun Loading() {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(color = RxScaleTheme.colors.primary)
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.rx_chat_loading),
            modifier = Modifier.testTag(ChatTags.STATUS).semantics { liveRegion = LiveRegionMode.Polite },
            color = RxScaleTheme.colors.textSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** A state without the conversation: what happened, what it means, and "Try again" when it can help. */
@Composable
private fun Status(@StringRes headline: Int, @StringRes message: Int, actions: ChatActions?) {
    val colors = RxScaleTheme.colors
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(headline),
            modifier = Modifier.widthIn(max = 480.dp).testTag(ChatTags.STATUS).semantics { liveRegion = LiveRegionMode.Polite },
            color = colors.text,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(message),
            modifier = Modifier.widthIn(max = 480.dp).testTag(ChatTags.STATUS_DETAIL),
            color = colors.textSecondary,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
        if (actions != null) {
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = actions.onTryAgain,
                modifier = Modifier.widthIn(min = 200.dp).testTag(ChatTags.TRY_AGAIN),
                colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
            ) {
                Text(stringResource(R.string.rx_chat_try_again))
            }
        }
    }
}

@Composable
private fun Conversation(
    state: ChatScreenState,
    zone: ZoneId,
    today: LocalDate,
    actions: ChatActions,
    onVisibleSequences: (Set<Long>) -> Unit,
) {
    val colors = RxScaleTheme.colors
    Column(Modifier.fillMaxSize()) {
        if (state.reconnecting) {
            Text(
                stringResource(R.string.rx_chat_reconnecting),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag(ChatTags.RECONNECTING)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.error,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
        }
        if (state.phase == ChatPhase.EMPTY) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.rx_chat_empty),
                    modifier = Modifier.testTag(ChatTags.EMPTY),
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
            return
        }
        // The newest message at the bottom, where the list starts (the list runs from the bottom up).
        val rows = chatRows(state.messages, zone).asReversed()
        val list = rememberLazyListState()
        // New rows at the bottom keep the list there, unless the patient scrolled up to read; the
        // patient's own new message brings it down in any case. Whether the list showed the bottom is
        // read while the new rows are composed, before the list lays them out: it keeps its place by
        // key, and afterwards points above them (a message can bring its day's separator too).
        val newest = rows.firstOrNull()
        val ownSend = (newest as? ChatRow.Message)?.message?.delivery == ChatDelivery.SENDING
        val follow = remember(newest?.key) { ownSend || Snapshot.withoutReadObservation { list.firstVisibleItemIndex <= 1 } }
        LaunchedEffect(newest?.key) {
            if (follow) {
                list.scrollToItem(0)
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag(ChatTags.MESSAGES),
            state = list,
            reverseLayout = true,
            // Bottom: a short conversation sits above the field, as in every chat.
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        ) {
            items(rows, key = { it.key }) { row ->
                when (row) {
                    is ChatRow.Day -> Day(row.date, today)
                    is ChatRow.Message -> Bubble(row.message, zone, actions)
                }
            }
        }
        val rowsState = rememberUpdatedState(rows)
        val reportVisible = rememberUpdatedState(onVisibleSequences)
        LaunchedEffect(list) {
            snapshotFlow {
                sequencesForVisibleKeys(rowsState.value, list.layoutInfo.visibleItemsInfo.map { it.key })
            }
                .distinctUntilChanged()
                .collect { reportVisible.value(it) }
        }
    }
}

@Composable
private fun Day(date: LocalDate, today: LocalDate) {
    val label = when (date) {
        today -> stringResource(R.string.rx_chat_today)
        today.minusDays(1) -> stringResource(R.string.rx_chat_yesterday)
        else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale()).format(date)
    }
    Text(
        label,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag(ChatTags.DAY),
        color = RxScaleTheme.colors.textSecondary,
        style = MaterialTheme.typography.labelMedium,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun locale(): Locale = LocalConfiguration.current.locales[0]

/** How a message reads: who wrote it, when (or that it is being sent or was not sent), and its text. */
private data class MessageText(val status: String, val text: String, val textTag: String, val description: String, val sender: String)

/**
 * The short time format of [locale], in 24 hours or in 12 as the device is set: the locale's own
 * format when it agrees with the setting, otherwise the locale's best pattern for the other one.
 */
internal fun timeFormatter(locale: Locale, twentyFourHours: Boolean): DateTimeFormatter {
    val pattern = DateTimeFormatterBuilder.getLocalizedDateTimePattern(null, FormatStyle.SHORT, IsoChronology.INSTANCE, locale)
    val localeTwentyFourHours = 'H' in pattern || 'k' in pattern
    if (localeTwentyFourHours == twentyFourHours) {
        return DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
    }
    return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, if (twentyFourHours) "Hm" else "hm"), locale)
}

@Composable
private fun messageText(message: ChatMessage, zone: ZoneId): MessageText {
    val time = LocalTimeFormat.current.format(message.createdAt.atZone(zone))
    val status = when (message.delivery) {
        ChatDelivery.SENT -> time
        ChatDelivery.SENDING -> stringResource(R.string.rx_chat_sending)
        ChatDelivery.FAILED -> stringResource(R.string.rx_chat_not_sent)
    }
    val (text, textTag) = when {
        message.isDeleted -> stringResource(R.string.rx_chat_deleted) to ChatTags.MESSAGE_DELETED
        message.body.isEmpty() -> stringResource(R.string.rx_chat_text_unavailable) to ChatTags.MESSAGE_UNAVAILABLE
        else -> message.body to ChatTags.MESSAGE_TEXT
    }
    val sender = stringResource(
        when (message.sender) {
            ChatSender.PATIENT -> R.string.rx_chat_sender_patient
            ChatSender.DOCTOR -> R.string.rx_chat_sender_doctor
            // Not attributed to the doctor: the SDK does not know who wrote it.
            ChatSender.OTHER -> R.string.rx_chat_sender_other
        },
    )
    return MessageText(status, text, textTag, stringResource(R.string.rx_chat_message_description, sender, status, text), sender)
}

/**
 * Screen readers hear a new message from the other side through this one node: it is always there
 * while the conversation shows, a polite live region whose description changes. A node that
 * appears with the message is not announced. It draws nothing.
 */
@Composable
private fun Announcement(message: ChatMessage?, zone: ZoneId, modifier: Modifier) {
    val description = message?.let { messageText(it, zone).description }
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .testTag(ChatTags.ANNOUNCEMENT)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                if (description != null) {
                    contentDescription = description
                }
            },
    )
}

/** One message, read by screen readers as one element: who wrote it, when, and its text. */
@Composable
private fun Bubble(message: ChatMessage, zone: ZoneId, actions: ChatActions) {
    val colors = RxScaleTheme.colors
    val outgoing = message.sender == ChatSender.PATIENT
    // Someone this SDK version does not name: apart from both sides, in a neutral bubble that says
    // it is a message, so a sighted patient does not take it for the doctor's either.
    val other = message.sender == ChatSender.OTHER
    val (status, text, textTag, description, sender) = messageText(message, zone)
    val placeholder = message.isDeleted || message.body.isEmpty()
    val content = if (outgoing) colors.onPrimary else colors.text
    val alignment = when {
        outgoing -> Alignment.End
        other -> Alignment.CenterHorizontally
        else -> Alignment.Start
    }
    val fill = when {
        outgoing -> colors.primary
        other -> colors.background
        else -> colors.surface
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = alignment) {
        Column(
            Modifier
                .widthIn(max = 300.dp)
                .testTag(ChatTags.MESSAGE)
                .semantics(mergeDescendants = true) { contentDescription = description }
                .then(if (outgoing) Modifier else Modifier.border(1.dp, colors.border, BUBBLE))
                .background(fill, BUBBLE)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (other) {
                Text(
                    sender,
                    modifier = Modifier.testTag(ChatTags.MESSAGE_SENDER),
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.labelSmall,
                )
                Spacer(Modifier.height(2.dp))
            }
            Text(
                text,
                modifier = Modifier.testTag(textTag),
                color = content,
                style = MaterialTheme.typography.bodyLarge,
                fontStyle = if (placeholder) FontStyle.Italic else FontStyle.Normal,
            )
            if (message.delivery != ChatDelivery.FAILED) {
                Spacer(Modifier.height(2.dp))
                Text(
                    status,
                    modifier = Modifier
                        .align(Alignment.End)
                        .testTag(if (message.delivery == ChatDelivery.SENDING) ChatTags.MESSAGE_SENDING else ChatTags.MESSAGE_TIME),
                    color = content,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        if (message.delivery == ChatDelivery.FAILED) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    status,
                    modifier = Modifier.testTag(ChatTags.MESSAGE_FAILED),
                    color = colors.error,
                    style = MaterialTheme.typography.labelMedium,
                )
                TextButton(onClick = { actions.onSendAgain(message) }, modifier = Modifier.testTag(ChatTags.SEND_AGAIN)) {
                    // The text colour, not the brand colour: it is readable on the background in light and dark.
                    Text(stringResource(R.string.rx_chat_send_again), color = colors.text, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

/** "Your doctor is typing…" in a polite live region, so screen readers say when it appears. */
@Composable
private fun Typing(typing: Boolean) {
    Box(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        if (typing) {
            Text(
                stringResource(R.string.rx_chat_typing),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag(ChatTags.TYPING),
                color = RxScaleTheme.colors.textSecondary,
                style = MaterialTheme.typography.bodySmall,
                fontStyle = FontStyle.Italic,
            )
        }
    }
}

@Composable
private fun Composer(draft: String, actions: ChatActions) {
    val colors = RxScaleTheme.colors
    val composer = composerState(draft)
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (composer.tooLong) {
            Text(
                stringResource(R.string.rx_chat_too_long),
                modifier = Modifier.padding(bottom = 4.dp).testTag(ChatTags.TOO_LONG).semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = draft,
                onValueChange = actions.onDraft,
                modifier = Modifier.weight(1f).testTag(ChatTags.INPUT),
                label = { Text(stringResource(R.string.rx_chat_input_label)) },
                maxLines = 5,
                isError = composer.tooLong,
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
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = actions.onSend,
                enabled = composer.canSend,
                modifier = Modifier.testTag(ChatTags.SEND),
                colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
            ) {
                Text(stringResource(R.string.rx_chat_send))
            }
        }
    }
}
