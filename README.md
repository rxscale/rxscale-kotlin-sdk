# RxScale Patient SDK for Android

Kotlin libraries that connect your Android app to the RxScale patient APIs. The SDK holds the
configuration, fetches tokens from your backend when it needs them, sends every request with
retries and maps failures to typed errors.

| Artifact | What it contains |
|---|---|
| `com.rxscale.patient:core` | `RxScale`, its configuration, token handling, errors and logging. No UI dependencies. |
| `com.rxscale.patient:ui` | The Compose theme the SDK's screens share; `video` brings it in. It has no API for apps: you set your theme with `RxTheme` in `core`. |
| `com.rxscale.patient:scheduling` | Appointment booking without UI: appointment types, free slots, hold, confirm, cancel, rebook and join. |
| `com.rxscale.patient:video` | The video call as a Jetpack Compose screen: a pre-join screen, then the call. The on-demand waiting room, with and without its screen. |
| `com.rxscale.patient:questionnaire` | Questionnaires as a Jetpack Compose screen, and without UI: read a questionnaire and its products, submit the patient's answers. |
| `com.rxscale.patient:chat` | The chat between the patient and their doctor as a Jetpack Compose screen, and without UI: messages, sending, read marker and typing. |
| `com.rxscale.patient:storefront` | Requests for a doctor's review through your storefront, as a Jetpack Compose flow from the email code to the paid request's status, and without UI. |

## Requirements

- Android 8.0 (API 26) or later
- Kotlin 2.2 or later
- `compileSdk` 36 or later, and the Android Gradle Plugin 8.9.1 or later: the libraries the SDK
  depends on (OkHttp, and the AndroidX `activity` and `browser` libraries of the screens) require
  both, and the build of an app with an older setting fails

## Installation

The artifacts are published to Maven Central. `video` is built on the Jitsi Meet SDK, which is
published in Jitsi's own Maven repository; add that repository only if you use `video`.

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // Only for com.rxscale.patient:video, and only for the Jitsi Meet SDK's artifacts
        maven("https://raw.githubusercontent.com/jitsi/jitsi-maven-repository/master/releases") {
            content {
                includeGroup("org.jitsi")
                includeGroup("org.jitsi.react")
                includeVersionByRegex("com\\.facebook\\.react", ".*", ".*-jitsi-.*")
            }
        }
    }
}

// app/build.gradle.kts
dependencies {
    implementation("com.rxscale.patient:core:0.1.0")
    implementation("com.rxscale.patient:scheduling:0.1.0")
    implementation("com.rxscale.patient:video:0.1.0")
    implementation("com.rxscale.patient:questionnaire:0.1.0")
    implementation("com.rxscale.patient:chat:0.1.0")
    implementation("com.rxscale.patient:storefront:0.1.0")
}
```

## Quick start

Create one `RxScale` per signed-in patient and drop it when the patient signs out: the tokens and
sessions it fetched for that patient live in the instance, so the next patient on the device must
not use it. The SDK has no sign-out call; dropping the instance, and the screens that use it, is
the sign-out.

```kotlin
class App : Application() {
    /** The SDK for the signed-in patient; `null` while nobody is signed in. */
    var rxScale: RxScale? = null
        private set

    fun onPatientSignedIn() {
        rxScale = RxScale(
            context = this,
            configuration = RxScaleConfiguration(
                // Your backend signs the booking token for the signed-in patient.
                bookingTokenProvider = { myBackend.fetchRxScaleBookingToken() },
            ),
        )
    }

    fun onPatientSignedOut() {
        // With the storefront, first call rxScale?.storefront?.forgetTrackingToken() (see Storefront).
        rxScale = null
    }
}
```

`bookingTokenProvider` is a `suspend` function. The SDK calls it when it needs a token,
keeps the token in memory, and calls it again when the token's `exp` is less than 30 seconds
away. SDK calls that need a token at the same time share one call. An SDK call that is cancelled
stops waiting for it; the call goes on while another SDK call still waits, and is cancelled when
none does. The SDK sets no timeout of its own on the provider call. A call that sent the
booking token and receives 404 asks for a new token and sends that call once more, without
waiting. A second 404 is `NotFound`. A call that did not send the booking token is not sent
again.

- **Slow providers.** If your app cancels SDK calls after a timeout of its own that is shorter
  than your provider takes to answer, an attempt that times out while no other SDK call waits for
  the provider cancels it, and the next attempt starts it again, so it never finishes. Give SDK
  calls more time than your provider needs.
- **Cancellation.** Your provider should honour cancellation, for example by wrapping a callback
  in `suspendCancellableCoroutine` rather than `suspendCoroutine`. A provider that ignores it
  keeps running after the SDK cancels it, and its answer is dropped.

Mint the token on your own backend: the signing secret must never be in the app. How to mint
booking tokens is described in the
[RxScale API reference](https://docs.rxscale.com/api-reference/scheduling/appointments).

## Theme

Colours, logo and font are set in code. Every value is optional; what you leave out comes from
your app's `MaterialTheme`.

```kotlin
RxScaleConfiguration(
    bookingTokenProvider = { myBackend.fetchRxScaleBookingToken() },
    theme = RxTheme(
        colors = RxColors(
            primary = 0xFF0B5FFF.toInt(),
            onPrimary = 0xFFFFFFFF.toInt(),
        ),
        darkColors = null, // dark mode keeps your primary colour on your app's dark surfaces
        logo = RxLogo(R.drawable.logo, contentDescription = "Example Health"),
        font = RxFont(regular = R.font.inter_regular, medium = R.font.inter_medium, bold = R.font.inter_semibold),
    ),
)
```

Colours are ARGB colour ints. The tokens are `primary` (required), `onPrimary`, `background`,
`surface`, `text`, `textSecondary`, `border`, `error` and `success`. An unset `onPrimary` is
black or white, whichever reads better on your `primary`. In a debuggable build the SDK logs a
`theme_low_contrast` warning when a text colour has less than 4.5:1 contrast with its background
(WCAG AA) and at least one of the two is a colour you set.

## Scheduling

`rxScale.scheduling` books appointments for the signed-in patient. Every call is a `suspend`
function and throws an `RxError` when it fails. Times are `java.time.Instant`. `hold`, `confirm`,
`cancel`, `rebook` and `join` act for the patient and need `bookingTokenProvider`; without one
they throw `IllegalStateException` before sending anything.

```kotlin
val scheduling = rxScale.scheduling

// No booking token needed for these two.
val types = scheduling.appointmentTypes(shopUid = "your-shop-uid")
val now = Instant.now()
val slots = scheduling.searchSlots(
    SlotQuery(
        shopUid = "your-shop-uid",
        appointmentTypeUid = types.first().uid,
        from = now,
        to = now.plus(7, ChronoUnit.DAYS), // at most 31 days after `from`
    ),
)

// These use the booking token from your bookingTokenProvider.
val hold = scheduling.hold(slots.first(), visitReason = "Follow-up on my prescription")
when (val result = scheduling.confirm(hold)) {
    is ConfirmResult.Confirmed -> showBooked(result.appointment)
    ConfirmResult.PaymentRequired -> showPaidBookingNotSupported()
}
```

- `hold` reserves the slot until `hold.expiresAt`; `confirm` turns it into an `Appointment`.
  When `hold` fails, for example on a network error, call it again with the same slot and visit
  reason: the SDK repeats the request with the same idempotency key, so the slot is never held
  twice. `rebook` works the same way.
- `confirm` sends an idempotency key and keeps it for every retry of the same hold. A network
  failure or a `502`, `503` or `504` is retried. A timeout is not retried by itself; call
  `confirm` again with the same hold and it sends the same key. When the appointment was already
  booked, that call returns the appointment. A 404 is sent once more after a fresh booking token;
  a second 404 is `RxError.NotFound`.
- This version books **unpriced appointment types only**. For an appointment type with a price,
  `confirm` returns `ConfirmResult.PaymentRequired` and the appointment is not booked.
- A slot search whose window is longer than 31 days, or that does not end after it starts, fails
  with `RxError.Validation` without a request.
- `cancel(appointmentUid, reason)` cancels; `rebook(appointmentUid, newStartDate, newDoctorUid)`
  moves the appointment and returns the new appointment's uid.
- `Hold.toString()` and `Appointment.toString()` show `<redacted>` instead of the visit and
  cancellation reasons, so logging them does not log what the patient wrote.

### Joining the video call

```kotlin
if (canJoin(appointment)) {
    try {
        val payload = scheduling.join(appointment.uid)
        // payload.roomName, payload.token, payload.expiresAt, payload.serverUrl, payload.displayTitle
    }
    catch (error: RxError) {
        if (error.isOutsideJoinWindow) showJoinOpensLater() else showGenericError()
    }
}
```

An appointment can be joined from 10 minutes before its start until 60 minutes after its end.
`canJoin(appointment, now)` applies the same window on the device, so you can show a countdown
instead of an error. It checks the time only, not the appointment's status: for an appointment
that was cancelled (`rebook` cancels the old one) it is `true` inside the window, and `join`
fails with `RxError.NotFound`. `JoinPayload.serverUrl` is the video server for this appointment's token;
`displayTitle` is `null` when the room's title could not be loaded. Each request `join` makes for
the video server and for the room title gives up after 5 seconds without an answer; `join` then
uses the video server named in the join token, or no title.
`JoinPayload.toString()` shows `<redacted>` instead of the room name and the token.

## Video call

`RxVideoCallView` shows the call for a `JoinPayload` from `scheduling.join`. It starts with a
pre-join screen in your theme's colours, with your logo. When the patient taps "Join call", the
screen asks for the camera and the microphone, and the call opens full screen.

```kotlin
RxVideoCallView(
    rx = rxScale,
    payload = payload,
    onEvent = { event ->
        when (event) {
            RxVideoEvent.Joined -> Unit
            RxVideoEvent.Left -> closeCallScreen()
            is RxVideoEvent.Failed -> when (event.failure) {
                RxVideoFailure.TokenExpired -> joinAgain() // a new payload from scheduling.join
                RxVideoFailure.Offline -> Unit // the screen shows the offline state with "Try again"
                RxVideoFailure.CameraDenied, RxVideoFailure.MicrophoneDenied -> Unit // the screen links to Settings
                is RxVideoFailure.Sdk -> showGenericError()
            }
        }
    },
)
```

- The screen refuses to start, and reports `Failed`, when the payload's token has less than 30
  seconds left by its `exp`, when the device is offline, or when the patient does not allow the
  camera or the microphone. A denied permission shows a link to your app's settings.
- The SDK checks the token's expiry before starting; a call the server ends straight away reports `Left`.
- `Sdk(message)` carries the video SDK's error name. When a call ends, the screen shows the
  pre-join screen again, or the expired or offline state.
- Each event reaches `onEvent` once, also when your activity is recreated during the call. If
  your app's process ended during the call, the restored screen offers to join again and reports
  nothing, because how the call ended is not known.
- Show `RxVideoCallView` in a `ComponentActivity` (any Compose activity): it asks for the permissions
  through the Activity Result API.
- The screen's texts are in English and German.
- For screen readers, the title is a heading, and each change of state is announced politely
  through the status line, a live region: what went wrong when the start was refused, else the
  message.
- For UI automation, the screen's test tags are stable and exposed as resource ids: the screen
  is `rx_video_state_<state>` (`ready`, `camera_denied`, `microphone_denied`,
  `camera_and_microphone_denied`, `expired`, `offline`, `in_call`), its elements `rx_video_logo`,
  `rx_video_title`, `rx_video_status`, `rx_video_message`, `rx_video_join`,
  `rx_video_open_settings`, `rx_video_try_again` and `rx_video_retry_connection`.
- The SDK keeps the video SDK's own log lines out of the device log. Timber's trees are shared,
  though: while a call runs, the Timber trees your app plants receive those lines, and they can
  contain the patient's name and the consultation title. If your trees send logs off the device,
  drop the lines from the video SDK's logger (a `Timber.DebugTree` tags them `JitsiMeetLogger`;
  other trees get them without a tag).

### What `video` adds to your app

The Jitsi Meet SDK and the React Native modules it is built with merge these entries into your
app's manifest:

- Permissions: `CAMERA`, `RECORD_AUDIO`, `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`,
  `CHANGE_NETWORK_STATE`, `BLUETOOTH`, `MODIFY_AUDIO_SETTINGS`, `MANAGE_OWN_CALLS`, `WAKE_LOCK`,
  `POST_NOTIFICATIONS`, `READ_CALENDAR`, `WRITE_CALENDAR`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`,
  `FOREGROUND_SERVICE_MEDIA_PROJECTION`, and the Play install referrer's
  `BIND_GET_INSTALL_REFERRER_SERVICE`.
- Foreground services: the ongoing-call service (types `mediaPlayback` and `microphone`) and the
  screen-sharing service (type `mediaProjection`).
- An exported telecom `ConnectionService`, which only the system can bind
  (`BIND_TELECOM_CONNECTION_SERVICE`).
- Google Sign-In's activities and service, and two content providers that are not exported.
- Startup initializers (androidx.startup): the Jitsi Meet SDK's, which loads React Native at every
  start of your app and installs an uncaught-exception handler, this SDK's own, which keeps
  the video SDK's log lines out of the device log, and androidx.lifecycle's process lifecycle,
  which tells the waiting room whether your app is in the foreground. Keep them: if your manifest
  removes this SDK's initializer, or removes androidx.startup's `InitializationProvider`, a call
  that Android restores after your app's process ended can write the video SDK's log lines to the
  device log. Without the process lifecycle the waiting room cannot tell when your app is in the
  background: it keeps reading the status and shows no warning when the patient leaves the app.

Google Play asks apps that target Android 14 or later to declare each foreground service type
they use in the Play Console.

## Waiting room

The waiting room is the way into a video consultation without an appointment: the patient
queues, and the next free doctor takes them into a call. It is part of `video`, as
`rxScale.waitingRoom` and the composable `RxWaitingRoomView`.

```kotlin
val waitingRoom = rxScale.waitingRoom

// Offer the waiting room when someone can take the patient.
val doctors = waitingRoom.onlineDoctors(shopUid = "your-shop-uid")

// Your backend knows the patient's profile uid from the Management API.
val entry = waitingRoom.register(
    shopUid = "your-shop-uid",
    patientProfileUid = patientProfileUid,
    visitReason = "Follow-up on my prescription", // optional, like preferredDoctorUid
)

RxWaitingRoomView(
    rx = rxScale,
    entry = entry,
    onEvent = { event ->
        when (event) {
            RxWaitingRoomEvent.Allocated -> Unit // the screen now shows the video call's pre-join screen
            is RxWaitingRoomEvent.Video -> handleVideoEvent(event.event)
            RxWaitingRoomEvent.RejoinRequested -> registerAgain()
            RxWaitingRoomEvent.TimedOut, RxWaitingRoomEvent.Cancelled, RxWaitingRoomEvent.Left,
            is RxWaitingRoomEvent.Failed -> Unit // the screen offers "Join the queue again"
        }
    },
)
```

- `register` works for shops that let patients register themselves; otherwise, and for a patient
  or preferred doctor the shop does not know, it fails with `RxError.NotFound`. Each call adds an
  entry, so the SDK does not repeat a failed one. If your backend registers the patient through
  the Management API instead, make the entry from the queue uid it got:
  `WaitingRoomEntry(queueUid)`.
- On a shop that lets patients register themselves, the patient's profile uid works like a
  password: whoever has it can register that patient in the waiting room, read and set the phone
  number, and get the video token. Hand it only to that patient's app, and do not log it. Where
  you can, register the patient from your backend through the Management API, so the app gets
  only the queue uid.
- The queue uid is the patient's credential for the entry: whoever has it can read the status,
  leave the queue and add a phone number. Keep it in memory and do not log it.
  `WaitingRoomEntry.toString()` shows `<redacted>` instead of the queue uid and the visit reason.
- **Keep the app open.** The screen reads the status every 15 seconds while the app is in the
  foreground, and not at all in the background. About two minutes after the patient leaves the
  app (two minutes after the last status read), doctors no longer see them in the waiting room
  until they come back; the entry keeps its place in the queue, and the next status read brings
  the patient back. When the app goes to
  the background, the screen says so. Back after more than two minutes, it checks the status
  before it shows a position again. If the server reports the entry as timed out, the screen shows
  "You lost your place in the queue" with "Join the queue again".
- When a doctor takes the patient, the screen loads the call (`joinPayload`) and shows the video
  call's pre-join screen, as `RxVideoCallView` does; its events arrive as `RxWaitingRoomEvent.Video`.
  When the call's link expires on the pre-join screen, the screen loads a new one.
- The screen shows the place in the queue, the estimated wait, how many doctors are online, the
  visit reason, and a field for a phone number when none is on file. A number on file is never
  replaced: `setPhone` then fails with `RxError.Conflict`, and the screen shows the masked number
  on file. What the patient types stays out of the activity's saved state.
- "Leave the queue" takes the entry out of the queue (`leave`) and reports `Left`.
- The screen's texts are in English and German.

Without the screen, `updates(entry)` is a `Flow` of `WaitingRoomStatus` (`Waiting(position,
estimatedWaitMinutes, doctorsOnline)`, `Allocated`, `TimedOut`, `Cancelled`). It reads the status
at once and then every 15 seconds while the app is in the foreground, nothing in the background,
and at once when the app returns (15 seconds after the last read at the earliest, counted on the
device's elapsed real time, which goes on while the device sleeps). It ends after
`Allocated`, `TimedOut` or `Cancelled`. A read that fails with `Network`, `Timeout`, `RateLimited`
or `Server` is skipped, and so is the API's fixed `400 {"error": "Bad request"}`, which it answers
for some failures of its own (`Validation` with that message and no fields): the next read follows
15 seconds later, and the entry keeps its place. Any other error ends the flow with that error. A
position from before a long stay in the background is stale: wait for the next status before you
show one. `status`,
`joinPayload`, `leave`, `phone` and `setPhone` are there for your own screens.

For UI automation, the waiting-room screen's test tags are stable and exposed as resource ids: the
screen is `rx_waiting_state_<state>` (`checking`, `waiting`, `connecting`, `connect_failed`,
`timed_out`, `cancelled`, `left`, `unavailable`), its elements `rx_waiting_logo`,
`rx_waiting_title`, `rx_waiting_status`, `rx_waiting_message`, `rx_waiting_position`,
`rx_waiting_estimated_wait`, `rx_waiting_doctors_online`, `rx_waiting_visit_reason`,
`rx_waiting_keep_open`, `rx_waiting_leave_warning`, `rx_waiting_reconnecting`,
`rx_waiting_phone_on_file`, `rx_waiting_phone_prompt`, `rx_waiting_phone_input`,
`rx_waiting_phone_save`, `rx_waiting_phone_error`, `rx_waiting_leave`, `rx_waiting_leave_failed`,
`rx_waiting_retry` and `rx_waiting_rejoin`. After the hand-over, the video call's `rx_video_*` tags
apply.

## Questionnaire

`questionnaire` shows a questionnaire from the RxScale admin for the patient to fill in, and
submits the answers. The pages are rendered by the SDK's own copy of the SurveyJS renderer in a
WebView, so every question type, the logic and the translations of the questionnaire editor work as
on the web.

```kotlin
RxQuestionnaireView(
    rx = rxScale,
    questionnaireId = "your-questionnaire-uid",
    locale = Locale.GERMAN,
    onResult = { result ->
        when (result) {
            is RxQuestionnaireResult.Completed -> myBackend.attachAnamnesis(result.anamnesisUid)
            RxQuestionnaireResult.Cancelled -> navigateBack()
            is RxQuestionnaireResult.Failed -> showError(result.error)
        }
    },
)
```

- **One result.** `Completed(anamnesisUid)` comes only after the API accepted the answers.
  `Cancelled` comes when the patient taps "Close" in the header (or presses Escape on a keyboard).
  `Failed(error)` comes when the questionnaire cannot be filled in:
  - `RxError.NotFound` for an unknown questionnaire, or for an archived one when the answers are
    sent: an archived questionnaire still loads and can be filled in, and the server refuses its
    answers;
  - `RxError.Server` with a `2xx` status for a model that cannot be shown;
  - `RxError.FeatureUnavailable` with `webview` when the device's Android System WebView is
    missing or too old to pass messages securely (it lacks `WebViewFeature.WEB_MESSAGE_LISTENER`);
  - `RxError.FeatureUnavailable` with `renderer` when the page itself does not load: the app was
    built without the module's assets (under `assets/com.rxscale.patient.questionnaire/`, for
    example left out by an `androidResources.ignoreAssetsPattern`), so only a new build fixes it.

  System back is your navigation's, and the screen reports nothing when it leaves, except while
  the answers are being sent: then the screen consumes back until the server answered, so that the
  patient cannot leave before the result arrives (and send the same answers again on a second
  visit).
- **The submission is anonymous.** Link the anamnesis to the patient from your backend with the
  [Management API](https://docs.rxscale.com/api-reference/management/anamnesis), or attach it to
  the order.
- **Failed sends keep the answers.** When the server refuses the answers (`400`) or they cannot be
  sent (no connection, or `502` while the server cannot check them), the page stays where the
  patient was, with their answers, and says why; the patient sends them again. When the
  questionnaire cannot be loaded, the screen offers "Try again".
- **The answers stay on the device until they are sent,** in the page's memory only. They survive a
  configuration change such as a rotation or a dark-mode switch, but not leaving the screen or the
  end of the app's process. After a dark-mode switch the page keeps the colours it started with:
  repainting it would mean loading it again, without the answers. The answers never reach your
  `RxLogger`, an `RxError` or the device log.
- **Theme.** The questionnaire's own theme from the RxScale admin styles the pages, with your
  `RxTheme` colours on top (the resolved colours, so your `MaterialTheme` where `RxTheme` leaves a
  colour unset). Your `RxFont` is served to the page from your app's font resources; only `.ttf`,
  `.otf` and `.ttc` files can be served, not XML or downloadable font families. Your logo appears in
  the header.
- **Languages.** The questionnaire shows in `locale`'s language when it has a translation in
  English, German or Czech, otherwise in the questionnaire's default language. The screen's own
  texts are in English and German and follow your app's language.
- **The page loads nothing from the network but questionnaire images.** The SDK reads the questionnaire and its products and
  submits the answers itself. The page may only show images of the questionnaire hosted on
  `https://api.rxscale.com`; every other request and every navigation is refused, and links in a
  questionnaire do not open.
- **Questions whose choices come from a URL (`choicesByUrl`) do not work in the app**: the page
  requests nothing, and SurveyJS shows a request error under such a question. Put the choices into
  the questionnaire, or use the product question for the questionnaire's products.
- **File and signature questions.** A file question opens the system's file picker, for one file
  or, when the question allows several, for several at once; the page gets no access to the camera
  or the microphone, so a photo comes through the apps the picker offers.
  The answers are sent inside the request as base64 data URLs: large photos make large requests.
  The server takes at most 32 MiB per submission, which leaves about 24 MB of files, since base64
  makes them a third larger. The SDK sends at most 32 MiB less 64 KiB of answers, which leaves room
  for the request's headers; answers over that are not sent: the page tells the patient to use
  smaller files. Set SurveyJS's `maxSize` on your file questions to keep each file well below it.
  The API keeps the answers of file and signature questions at the top level of the questionnaire
  as files of the anamnesis; a file question inside a dynamic panel or a matrix keeps its data in
  the answers.

Show it in a `ComponentActivity`: the file picker uses the Activity Result API, and the page is
kept across configuration changes through the activity's view models.

Without the screen, `rxScale.questionnaires` has `questionnaire(id)` (the SurveyJS `model` and
`theme` as `JsonObject`s, and `type`, `identifier` and `version`), `products(questionnaireId)` and
`submit(questionnaireId, data)`, which returns the anamnesis uid. `submit` sends `data` as it is;
file and signature answers go as the data URLs SurveyJS stores. A refused submit is
`RxError.Validation` without fields or messages, because the server's messages can quote answers.
Answers larger than the server takes fail with `RxError.Validation` whose one message is the
server's `Request body too large`; the SDK does not send a body over 32 MiB less 64 KiB (counted
in UTF-8 bytes).
Each `submit` creates an anamnesis, so the SDK does not repeat a failed one.

For UI automation, the questionnaire screen's test tags are stable and exposed as resource ids: the screen is `rx_questionnaire_state_<state>` (`loading`, `ready`, `submitting`, `sent`, `load_failed`, `unavailable`, `closed`), its elements `rx_questionnaire_logo`, `rx_questionnaire_close`, `rx_questionnaire_progress`, `rx_questionnaire_page` (the WebView with the questions), `rx_questionnaire_status`, `rx_questionnaire_message` and `rx_questionnaire_retry`. The questions themselves are web content: UI Automator and Maestro find them by their text.

## Chat

`chat` is the chat between the patient and their doctor, one conversation at a time: the screen
`RxChatView`, and without UI `rxScale.chat`. The doctor starts a conversation; your backend learns
its uid from RxScale.

The SDK gets into a conversation with an **invite**: a single-use token your backend gets from the
RxScale Management API for the patient's conversation. Pass a provider for it:

```kotlin
RxScaleConfiguration(
    // Your backend fetches a new invite for the conversation on every call.
    chatTokenProvider = { conversationUid -> myBackend.fetchRxScaleChatInvite(conversationUid) },
)
```

The SDK redeems the invite for a session of that conversation, which it keeps in memory only and
never writes to disk. Before the session runs out (30 seconds before its expiry), and when the API
refuses it, the SDK asks your provider for a new invite. An invite works once: return a new one on
every call. When the API refuses an invite (expired, used before, or for another conversation),
the SDK asks once more; when that one is refused too, the call fails with
`RxError.Unauthorized`. An organisation without chat cannot redeem invites: the API refuses them
the same way, without saying why, so that is `RxError.Unauthorized` too. `RxError.FeatureUnavailable`
with `chat` comes only from a chat route, when chat is switched off for your organisation while a
conversation is open. A provider that throws is `RxError.TokenProvider`, as for the booking token, and the
SDK calls it on the dispatcher of the SDK call that needs it. Without a `chatTokenProvider`, every
chat call throws `IllegalStateException`.

The SDK has no sign-out call. Create one `RxScale` per signed-in patient and drop it when the
patient signs out: sessions and messages are held only in that instance's memory.

```kotlin
RxChatView(
    rx = rxScale,
    conversationUid = conversationUid,
    onEvent = { event ->
        when (event) {
            RxChatEvent.Opened, RxChatEvent.MessageSent -> Unit
            is RxChatEvent.SendFailed -> Unit // the message stays on the screen with "Send again"
            is RxChatEvent.Failed -> showChatError(event.error)
        }
    },
)
```

- **The conversation.** The screen shows the latest 100 messages and everything that comes after,
  with the patient's and the doctor's messages apart and a separator for each day. Older history is
  not shown. A message the doctor deleted keeps its place as "This message was deleted." Times
  are in the device's time zone, in the language's format, in 24 hours or 12 as the device is set;
  a change of that setting shows when the app comes back to the foreground.
- **Reading.** While the app is in the foreground the screen reads new messages every 4 seconds,
  and the latest 100 again every 15 seconds. In the background it reads nothing; back in the
  foreground it reads at once. When reads fail, it waits longer each time: 4, 8, 16 and 32
  seconds, then every 60 seconds, until a read works or the app comes back to the foreground. While
  the screen is resumed, it marks the conversation as read up to the newest message in the list's
  visible area. A message the patient has not scrolled to is not marked. The screen does not mark
  while it is stopped, including when another screen of the app is in front. A mark that did not
  reach the API is sent again. The SDK learns whether your app is in the foreground, for reading
  new messages, from androidx.lifecycle's process lifecycle, whose startup initializer comes with
  every module: if your manifest removes it, the chat reads in the background too.
- **Sending.** The patient's message shows at once, as "Sending…". One that cannot be sent stays
  with "Not sent" and "Send again"; the SDK does not send it again by itself. The API takes a
  message once, however often it is sent: "Send again" after a lost answer does not add it twice.
  When a send's answer is lost after the API took the message, the message shows twice until
  "Send again": as sent, in the conversation, and as not sent; "Send again" then answers the sent
  message, and the copy goes. A send goes on when the patient leaves the screen. Texts are sent
  without the white space around them, with 1 to 8192 characters; the field says when a text is
  too long.
- **Typing.** "Your doctor is typing…" shows while the doctor types. The screen tells the doctor
  when the patient types, at most once every 4 seconds.
- **States.** When the chat cannot be loaded, for example because your provider fails without a
  connection (`RxError.TokenProvider`) or the first read fails on the server's side, the screen
  says "The conversation could not be loaded" and offers "Try again". It also tries again by itself while the app is in the foreground: after 4
  seconds, then 8, 16 and 32 seconds, then every 60 seconds, and at once when the app comes back
  to the foreground. When the chat is open but its first read fails for the connection, the screen
  says the patient is offline and loads by itself once the connection is back, reading as above.
  When a read fails while the conversation shows, it says "Connection problem. Trying again…" above
  the messages. When chat is switched off for your organisation while the chat is open
  (`RxError.FeatureUnavailable` with `chat`) or there is no such conversation for the patient
  (`RxError.NotFound`), it says the chat is not available. When the API refuses the patient's access
  (`RxError.Unauthorized`, also for an organisation without chat), it offers "Try again", which asks
  your provider for a new invite. These last two do not try again by themselves.
- **Events.** `RxChatEvent.Opened` comes once per screen, when it first shows the conversation.
  `RxChatEvent.Failed` comes when the screen comes to a state that cannot show the chat, the three
  above. Neither comes again after a configuration change, and `Failed` not again while the screen
  tries again by itself; after "Try again", or after a read that worked, a new failure is
  reported. Events reach `onEvent` only while the screen is shown: a send under way when the
  patient leaves the screen still finishes, and its message is sent or stays as not sent, but its
  `MessageSent` or `SendFailed` is not reported. Across a configuration change, an event waits for
  the recreated screen.
- **Privacy.** Message texts, what the patient types and both tokens never reach your `RxLogger`,
  an `RxError` or an event. `ChatMessage.toString()` shows `<redacted>` instead of the text. What
  the patient types survives a configuration change in memory, never in the saved instance state.
- **Senders and kinds of message.** A message from a sender this SDK version does not name
  (`ChatSender.OTHER`, for example a kind of sender the API adds later) shows in the middle, in a
  neutral bubble labelled "Message" ("Nachricht"), and reads "Message" for screen readers where a
  doctor's message reads "Your doctor": the SDK does not attribute it to the doctor. A message that is not text shows "This
  message cannot be shown.", like one whose text the server cannot return.
- **Accessibility.** The title is a heading. Each message is one element for screen readers, with
  its sender, its time and its text. A message from the other side that arrives while the screen
  shows is announced politely, through one node that is always there and takes the newest such
  message as its description; "Your doctor is typing…" is announced politely too.
- The screen's texts are in English and German.

Show it in a `ComponentActivity`: the text the patient types is kept through the activity's view
models. Each showing of the screen also keeps a small state object in the `ViewModelStore` of its
owner (the activity, or a navigation library's destination) until that owner is cleared. Once the
screen has left it holds no message text, only message ids and counters. The SDK cannot remove it
earlier: Compose cannot tell a screen that left for good from one a navigation library brings
back. An app that shows and hides the chat many times in one activity, without a navigation
library, keeps one such object per showing.

Without the screen, `rxScale.chat` has:

- `open(conversationUid)`: opens the conversation and returns its `ChatSession` (`conversationUid`,
  `expiresAt`). The other calls open it themselves; call it to learn early whether the patient can
  get in.
- `messages(conversationUid)`: a `Flow` of the messages (`ChatMessage`: `uid`, `sequenceNumber`,
  `sender` `PATIENT`, `DOCTOR` or `OTHER`, `body`, `isDeleted`, `createdAt`, `clientMessageUuid`,
  `delivery` `SENDING`, `SENT` or `FAILED`), oldest first, with the ones this device has not sent
  yet at the end. It reads as the screen does, and collectors of one conversation share the reads,
  which stop when the last collector stops. A read that fails with `Network`, `Timeout`,
  `RateLimited` or `Server` is skipped, and so is the API's fixed `400 {"error": "Bad request"}`,
  which it answers for some failures of its own (`Validation` with that message and no fields).
  The next read waits as the screen's does. Any other error ends the flow with that error, also
  another `Validation` and an answer the SDK cannot read (`Server` with a `2xx` status).
- `send(conversationUid, text)`: sends the message and returns it as the API answered. It is in `messages` at
  once; when the send fails, it stays there as `FAILED`, and `retry(conversationUid, message)`
  sends it again with the same `clientMessageUuid`. A text that is empty or too long is
  `RxError.Validation` on the field `body`, without a request.
- `markRead(conversationUid, upTo)`: marks the conversation as read up to a sequence number. The
  marker never moves backwards, and a call that failed does not move it: a number at or below the
  last one the API accepted is not sent.
- `typing(conversationUid)`: tells the doctor the patient is typing; at most one call in 4
  seconds is sent.
- `typingStatus(conversationUid)`: a `Flow` of whether the doctor is typing, read as often as the
  API asks while the app is in the foreground. Its failures pass as for `messages`; after one, the
  next read waits at least 5 seconds, then twice as long after each further failure, at most 60
  seconds.

A conversation uid that cannot be sent in a URL path is `RxError.NotFound`, without asking your
provider.

For UI automation, the chat screen's test tags are stable and exposed as resource ids: the screen is `rx_chat_state_<state>` (`loading`, `ready`, `empty`, `offline`, `load_failed`, `unavailable`, `unauthorized`), its elements `rx_chat_logo`, `rx_chat_title`, `rx_chat_status`, `rx_chat_status_detail`, `rx_chat_try_again`, `rx_chat_messages` (the list), `rx_chat_empty`, `rx_chat_day`, `rx_chat_message` (each message, with its sender, time and text as its description), `rx_chat_message_text`, `rx_chat_message_deleted`, `rx_chat_message_unavailable`, `rx_chat_message_time`, `rx_chat_message_sending`, `rx_chat_message_failed`, `rx_chat_send_again`, `rx_chat_reconnecting`, `rx_chat_typing`, `rx_chat_input`, `rx_chat_send`, `rx_chat_too_long`, `rx_chat_message_sender` (the label of a message from a sender this SDK version does not name) and `rx_chat_announcement` (the node screen readers hear new messages through, with the newest one as its description).

## Storefront

`storefront` lets a patient ask a doctor to review a request through your storefront, and pay the
review fee: the flow `RxStorefrontView`, and without UI `rxScale.storefront`. Name the storefront
in the configuration, with the slug and the publishable key the RxScale admin shows for it. The
publishable key only names the storefront; it may be shipped in the app.

```kotlin
RxScaleConfiguration(
    storefront = RxStorefrontAddress(slug = "your-storefront", publishableKey = "<the storefront's publishable key>"),
)
```

Without a storefront in the configuration, every storefront call fails with
`RxError.FeatureUnavailable` with `storefront`, and the flow says the storefront is not available.

```kotlin
RxStorefrontView(
    rx = rxScale,
    onEvent = { event ->
        when (event) {
            RxStorefrontEvent.Verified, RxStorefrontEvent.Submitted -> Unit
            is RxStorefrontEvent.StatusChanged -> Unit // event.status, for example to update your own screens
            is RxStorefrontEvent.Failed -> showStorefrontError(event.error)
        }
    },
)
```

The flow goes step by step:

1. **Email.** The patient's email address. The storefront sends a 6-digit code to it; the request
   is filed under that address.
2. **Code.** The code from the email, valid for 15 minutes, with "Send a new code" (which voids the
   earlier one). After 5 wrong codes even the right one is refused; the patient asks for a new one.
3. **Questionnaire.** The storefront's questionnaire, on the questionnaire screen of `questionnaire`
   (see there). Its answers go with the request.
4. **Details.** The further details the storefront asks for, if any. A date of birth is typed as
   DD.MM.YYYY or YYYY-MM-DD; the patient must be 18 or older.
5. **Address and pharmacy.** The patient's home address, and the email address of the pharmacy the
   signed prescription is sent to, which must not be the patient's own. The country code starts as
   `DE`; a patient who lives elsewhere changes it.
6. **Before paying.** The review fee and the texts the storefront asks the patient to confirm; the
   required ones must be ticked. In test mode the screen says that no money is taken.
7. **Payment.** The payment page opens in a Custom Tab, and only an `https` page. The patient pays
   and closes it; "Open the payment page again" opens it once more.
8. **Status.** How far the request has come, and the pharmacy address the prescription goes to (or
   went to, once it was sent); none for a request that sends no prescription. While the request
   awaits payment, "Open the payment page again" is here too.

- **Back.** Back goes to the previous step and keeps everything the patient entered. A confirmed
  address stays confirmed for an hour from the code request: back on the email step with the same
  address, "Continue" goes on without a new code. Going back to the questionnaire starts it over,
  because the questionnaire screen cannot be given earlier answers yet; its new answers replace the
  ones before. On the code, questionnaire, details, address and review steps, system back waits for
  a call under way. On the other steps (email, payment and status, and the steps that load the
  storefront or say it cannot be used), system back is your navigation's: it leaves the screen and
  cancels a call under way. Leaving the screen drops what the
  patient entered.
- **An expired confirmation.** If the confirmation is no longer usable when the patient pays (an
  hour after the code request, say), the flow asks the patient to confirm the address again and then
  comes back to the review, with the answers and everything else kept. A new address that is the
  pharmacy's goes to the address step first.
- **Medicines.** The flow's request names no medicines: the doctor reviews the questionnaire's
  answers and writes the prescription. To name medicines, build the request yourself (below).
- **Status reads.** The status is read only while the app is in the foreground, and at once when it
  comes back, for example when the patient closes the payment page: every 4 seconds while the
  payment is awaited, every 15 seconds once it is paid, and every minute while a doctor has the
  request. A finished request (a prescription sent, a decline, a refund, a payment that did not go
  through) is read again only when the app comes back to the foreground. After failed reads the
  flow waits longer each time, at most a minute, and says the status could not be updated. A state
  this SDK version does not know shows that the request is being processed. The SDK learns whether
  your app is in the foreground from androidx.lifecycle's process lifecycle, as the chat does.
- **Coming back.** The tracking token of the submitted request, and its payment page while the
  request may await payment, are kept, encrypted, in the app's private storage (an AES-GCM key in
  the Android Keystore), one request per storefront: they are the patient's way back to the request.
  When the flow opens and a request is kept, it shows that request's status. While the request
  awaits payment, it offers "Open the payment page again", for example after the patient left the
  payment step with back, or the app's process ended while the payment page was open; the page is
  dropped once a status read says anything else. Once nothing more happens to the request, it
  offers "Start a new request", and only then. A new request replaces the kept one; if it cannot be
  kept, the one before is forgotten all the same, so that it is never taken for the new one. The
  kept request is lost with the app's data, when the app's data is restored onto another device (the
  key stays on the device), and when the device's key can no longer be used (the SDK then replaces
  the key).
- **Backups.** Exclude the file of the kept requests from Auto Backup and device transfer: a
  restored copy can never be opened, so the SDK drops it and logs
  `storefront_tracking_token_unreadable`. In your backup rules:

  ```xml
  <exclude domain="sharedpref" path="com.rxscale.patient.storefront.tracking_tokens.xml" />
  ```

  in `full-backup-content`, and on Android 12 and later in both `cloud-backup` and
  `device-transfer` of your `data-extraction-rules`.
- **Signing out.** Call `rxScale.storefront.forgetTrackingToken()` when the patient signs out, so
  the next patient on the device does not see the request. It forgets the kept payment page too.
- **What is kept.** Everything else the patient enters lives in memory only: it survives back and
  a configuration change, such as a rotation, but not leaving the screen, nor the end of the app's
  process. It is dropped once the request is submitted.
- **Questionnaires with files.** The storefront takes no file answers. A storefront whose
  questionnaire has a file or signature question is refused before the patient starts: the screen
  says the storefront is not available here, and `RxStorefrontEvent.Failed` carries
  `RxError.FeatureUnavailable` with `file_questions`. Change the questionnaire in the RxScale admin.
- **Events.** `Verified` when the patient confirmed the code, `Submitted` when the request was sent
  and the payment page opens, `StatusChanged` once per state the screen shows, and `Failed` when the
  flow cannot start: `FeatureUnavailable` (`storefront`, `file_questions`, or the questionnaire
  screen's `webview` or `renderer`), `NotFound` (no storefront with this slug and key), `Server`
  with a `2xx` status (a questionnaire the SDK cannot show), or anything else when the storefront
  could not be loaded and the screen offers "Try again". No event carries anything the patient
  entered, or a token. Across a configuration change the flow keeps its state and reports nothing
  again.
- **Privacy.** The email address, the code, the details, the address, the pharmacy address, the
  answers, the verification and tracking tokens and the payment page's address never reach your
  `RxLogger`, an `RxError`, an event or a test tag. The models' `toString()` shows `<redacted>`
  for them.
- **Accessibility.** Each step's title is a heading, and screen readers announce each new step by
  its title. Each field is one element for screen readers, with its label, its value and its
  problem; each text to confirm is one checkbox element with its text. A change of status and a
  step's message are announced through one polite live region that stays from step to step.
- The flow's texts are in English and German.

Show it in a `ComponentActivity`: the questionnaire step uses the Activity Result API, and the flow
keeps its state through the activity's view models. As for the chat, each showing keeps a small
holder in the `ViewModelStore` of its owner until that owner is cleared; once the screen has left
it holds nothing the patient entered.

Without the flow, `rxScale.storefront` has:

- `configurator()`: what the storefront offers (`StorefrontConfigurator`: `slug`, `displayName`,
  `supportEmail`, `continueUrl`, `isTestMode`, `reviewFee` in cents, `questionnaire` with its
  `model` and `theme`, `acknowledgments`, `profileFields`). A storefront that cannot take payments
  at the moment is `RxError.Validation` with the message `This storefront cannot take payments right
  now`.
- `requestCode(email)`: sends the patient a code. The API answers the same whether or not it sent
  one, so that nobody learns which addresses it knows: if no code arrives, the patient checks the
  address and asks again a minute later.
- `confirm(email, code)`: returns the verification token for the request. A wrong, expired, used or
  void code is `RxError.Validation` with the message `Invalid or expired code`.
- `submitRequest(StorefrontRequest(...))`: submits the request (the verification token, the
  questionnaire's answers, the pharmacy's email, the delivery address, the medicines as
  `StorefrontLine`s if any, the uids of the confirmed texts, the details by key) and returns the
  `SubmittedRequest` with `checkoutUrl` and `trackingToken`. It keeps the tracking token before it
  returns, also when the caller is cancelled once the request exists. The SDK keeps the payment
  page only for its own screen: without the screen, keep `checkoutUrl` yourself if you want to
  offer the page again. A refusal is `RxError.Validation` naming the field
  (`delivery_address.country`), or with messages that belong to no field. Medicine quantities over
  the storefront's limit name the limit and every line: `cart_quantity`, `max_grams` and
  `lines.<index>.quantity`. A verification token that expired (an hour after the code was asked
  for), was used or belongs to another storefront is `RxError.NotFound`.
- `status(trackingToken)`: the request's `StorefrontRequestStatus` (`status`, `submittedAt`,
  `destination` with `pharmacyEmail` and `canChange`). `StorefrontStatus` is `AWAITING_PAYMENT`,
  `PAYMENT_FAILED`, `AWAITING_REVIEW`, `IN_REVIEW`, `SIGNED`, `DECLINED`, `REFUNDED`,
  `NEEDS_ATTENTION`, or `UNKNOWN` for a state this SDK version does not know. An unknown, expired or
  withdrawn tracking token is `RxError.NotFound`.
- `setDestinationPharmacyEmail(trackingToken, email)`: sends the prescription to another pharmacy
  while `canChange` allows it; when a prescription was sent already, the new pharmacy gets it by
  email. It returns the new `StorefrontDestination`. It takes the tracking token because the API
  requires it: the token is what authorises the change, as it authorises the status read. Pass the
  kept one (`savedTrackingToken()`) or the one `submitRequest` returned.
- `savedTrackingToken()` and `forgetTrackingToken()`: the kept tracking token of this storefront,
  and forgetting the kept request.

`requestCode`, `submitRequest` and `setDestinationPharmacyEmail` are not repeated after a failure:
each sends an email or opens a payment. Too many calls from one device in a short time are
`RxError.RateLimited`; wait a minute. Treat the checkout address and the tracking token as
credentials: keep them out of your logs.

For UI automation, the flow's test tags are stable and exposed as resource ids: the screen is
`rx_storefront_state_<step>` (`loading`, `load_failed`, `unavailable`, `refused`, `email`, `code`,
`questionnaire`, `details`, `address`, `review`, `payment`, `status`), its elements
`rx_storefront_logo`, `rx_storefront_back`, `rx_storefront_title`, `rx_storefront_text`,
`rx_storefront_notice`, `rx_storefront_progress`, `rx_storefront_email`, `rx_storefront_send_code`,
`rx_storefront_code`, `rx_storefront_confirm`, `rx_storefront_resend`,
`rx_storefront_profile_<key>` (each detail, by its key), `rx_storefront_first_name`,
`rx_storefront_last_name`, `rx_storefront_street`, `rx_storefront_house_number`,
`rx_storefront_zip_code`, `rx_storefront_city`, `rx_storefront_country`,
`rx_storefront_pharmacy_email`, `rx_storefront_continue`, `rx_storefront_fee`,
`rx_storefront_test_mode`, `rx_storefront_acknowledgment_<n>` (each text to confirm, from 0),
`rx_storefront_pay`, `rx_storefront_open_payment`, `rx_storefront_status`,
`rx_storefront_status_detail`, `rx_storefront_status_stale`, `rx_storefront_destination`,
`rx_storefront_new_request`, `rx_storefront_try_again` and `rx_storefront_announcement` (it draws
nothing; screen readers hear a change of status and a step's message through it). On the email
step, `rx_storefront_send_code` reads "Continue" when the address is confirmed already. The
questionnaire step shows the questionnaire screen with its own `rx_questionnaire_*` tags.

## Errors

Every failure of an SDK call is an `RxError`, also when your token provider throws an exception
or returns a token that an HTTP header cannot carry (`RxError.TokenProvider`; a `java.lang.Error`
from the provider, such as the `NotImplementedError` of `TODO()`, is not caught). The other
exceptions: a call that needs a provider you did not configure throws `IllegalStateException`
before sending anything (a storefront call without a storefront in the configuration is
`RxError.FeatureUnavailable` with `storefront` instead), and a cancelled call throws `CancellationException`, as every coroutine
does.

```kotlin
try {
    // any SDK call
}
catch (error: RxError) {
    when (error) {
        is RxError.Validation -> showFieldErrors(error.fields, error.messages)
        is RxError.RateLimited -> retryLater(error.retryAfter)
        is RxError.NotFound -> showNotFound()
        is RxError.Network, is RxError.Timeout -> showOffline()
        else -> showGenericError()
    }
}
```

| Case | When |
|---|---|
| `Network` | The request did not reach the server or the connection broke. |
| `Timeout` | The server did not answer in time. |
| `RateLimited(retryAfter)` | Too many requests; `retryAfter` is set when the server sent `Retry-After`. |
| `NotFound` | The resource does not exist, or the token does not grant access to it. |
| `Validation(fields, messages)` | The request was refused as invalid. |
| `Conflict(message)` | The request conflicts with the current state, e.g. a time slot already taken. |
| `PaymentRequired` | Payment is required first. |
| `Server(status)` | The server failed. |
| `Unauthorized(code)` | The token was refused; for the chat, the invites or the session. |
| `FeatureUnavailable(feature)` | The feature cannot be used: it is not enabled for your organisation, or it is not available on this device or in this app. For the chat, `chat` comes when chat is switched off while a conversation is open; an organisation without chat gets `Unauthorized` when the SDK redeems an invite. The questionnaire screen reports `webview` when the device's WebView cannot show it, and `renderer` when the app cannot load the SDK's questionnaire page. The storefront reports `storefront` without a storefront in the configuration, and `file_questions` for a questionnaire with file or signature questions. |
| `TokenProvider(cause)` | Your token provider threw `cause` (your exception, as thrown), or returned a token with a line break or another character that HTTP headers do not allow. The error never contains a token your provider returned. |

Requests that are safe to repeat (GET, HEAD, PUT, DELETE, and POST with an `Idempotency-Key`
header) are retried up to twice after a network failure or a `502`, `503` or `504`. A 404 on a
call that sent the booking token is sent once more after a fresh token, including a POST with
no `Idempotency-Key`. The same request is sent again, so a key it already carries is reused.
There is no wait. A second 404 is the result.

## Logging

Pass an `RxLogger` to receive the SDK's events, for example to forward them to your crash
reporting:

```kotlin
RxScaleConfiguration(
    logger = RxLogger { event -> Log.i("RxScale", "${event.name} ${event.attributes}") },
)
```

Events carry names and status codes only, never request or response bodies, tokens, names or
answers.

The questionnaire screen adds `questionnaire_message_refused` (a message from another frame or
origin than the page's), `questionnaire_message_ignored` (a message that is not one of the page's,
or not expected now) and `questionnaire_page_error` (the page reported an error; its `code` is
`invalid_message`, `invalid_init`, `render_failed` or `unknown`).

The chat adds `chat_invite_refused` (warning: the API refused an invite from your chat token
provider; `attempt` is `1` or `2`) and `chat_session_refused` (info: the API refused the session,
and the SDK asks your provider for a new invite). A chat token provider that throws is logged as
`http_error` with `status` `token_provider`, as the booking-token provider is.

The storefront adds `storefront_tracking_token_not_saved` (warning: the request could not be kept,
and the one kept before was forgotten; the request goes on, and the flow shows its status until it
leaves), `storefront_tracking_token_unreadable` (warning: a kept tracking token or payment page
could not be read, for example after the app's data was restored onto another device, and was
dropped) and `storefront_tracking_token_unavailable` (warning: the Android Keystore could not open
a kept value now; the value stays for the next read, and `error` is the name of the exception's
class).

## Verifying a release

Every release commit and version tag in this repository is signed with this SSH key
(fingerprint `SHA256:sdumAstf/kwim7krvQz1fAkJmDMgdKfMYzBejbwomAQ`):

```text
ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPidTeL/tvgbOzM6ZkbX6wn31L4dIKCZa1nXbaokjmaN
```

To check a tag, name the key as an allowed signer and let Git verify the tag:

```bash
echo 'noreply@rxscale.com namespaces="git" ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPidTeL/tvgbOzM6ZkbX6wn31L4dIKCZa1nXbaokjmaN' > allowed_signers
git -c gpg.ssh.allowedSignersFile=allowed_signers verify-tag v0.1.0
```

Git answers `Good "git" signature for noreply@rxscale.com`, followed by the fingerprint above.
GitHub shows these commits and tags as "Unverified", because the key belongs to no GitHub
account. `git verify-tag` is the check to rely on.

This covers the source in this repository. The artifacts on Maven Central carry their own PGP
signatures (the `.asc` file next to each file of a version).

## Building from source

```bash
./gradlew build test
```

Needs JDK 17 or later and the Android SDK (set `ANDROID_HOME`).

The screenshot tests of `video`, `questionnaire`, `chat` and `storefront` compare their screens with the images
in `<module>/src/test/snapshots` on every `./gradlew test`. After a deliberate change to a screen,
record new images with `./gradlew :<module>:recordRoborazziDebug` and commit them.

## License

Apache License 2.0, see [LICENSE](LICENSE) and [NOTICE](NOTICE).

`video` depends on the Jitsi Meet SDK (Apache License 2.0), which Gradle downloads from Jitsi's
Maven repository [jitsi/jitsi-maven-repository](https://github.com/jitsi/jitsi-maven-repository);
it is not part of this repository. The Jitsi Meet SDK brings its own dependencies, such as React Native, Hermes and WebRTC, each
under its own licence. Your app ships them, so list them in your app's acknowledgements.

`questionnaire` bundles a build of [SurveyJS](https://github.com/surveyjs/survey-library) (MIT) and
the libraries it is built with; their licences are in
`questionnaire/src/main/assets/com.rxscale.patient.questionnaire/renderer/THIRD_PARTY_NOTICES.txt`.

Questions and bug reports: open an issue in this repository.
