# Changelog

## 0.1.0 — 2026-12-21

### Features

- First release of `com.rxscale.patient:core` and `com.rxscale.patient:ui` (minSdk 26), with `RxScale(context, RxScaleConfiguration(...))` as the entry point. `bookingTokenProvider` fetches tokens from your backend; the SDK keeps them in memory and asks again shortly before they expire. Failures are typed `RxError` cases, safe requests are retried, and an `RxLogger` receives events without personal data. `RxTheme` sets colours, logo and font; unset values come from your `MaterialTheme`.

- Apps that use the SDK build with `compileSdk` 36 and the Android Gradle Plugin 8.9.1 or later, which the SDK's dependencies require.

- New `com.rxscale.patient:chat`: `RxChatView(rx, conversationUid, onEvent)` shows the patient's chat with their doctor in your theme, with "Send again", typing and read marker; messages from a sender type this version does not know show with a neutral label. A chat that cannot load tries again by itself. Without UI: `rxScale.chat` (`open`, `messages`, `send`, `retry`, `markRead`, `typing`, `typingStatus`). Invites come from `chatTokenProvider`; the session stays in memory. Test tags: `rx_chat_*`.

- `com.rxscale.patient:core` depends on `androidx.lifecycle:lifecycle-process`. Its startup initializer, which comes with every module, tells the SDK whether your app is in the foreground: the waiting room, the chat and the storefront read the API only then. Keep the initializer in your manifest.

- `RxError.Network` names the method and the route of the failed request in its message, for example `The network request failed: POST /v1/scheduling/slots/search`. Values in the path, such as uids and room names, appear only as placeholders (`{uid}`), and the query string never appears.

- Create one `RxScale` per signed-in patient and drop it when the patient signs out: the tokens and sessions it fetched for that patient live in the instance, and the SDK has no sign-out call.

- `RxQuestionnaireView` shows the standard question types, product dropdowns and date pickers. A question of another custom type does not appear on the page, and the patient's other answers are submitted without it.

- New `com.rxscale.patient:questionnaire`: `RxQuestionnaireView(rx, questionnaireId, locale, onResult)` shows a questionnaire in your theme and submits the answers; `onResult` gets `Completed(anamnesisUid)`, `Cancelled` or `Failed(error)`. Without UI: `rxScale.questionnaires` (`questionnaire`, `products`, `submit`). A bundled SurveyJS build renders the pages in a WebView that loads only questionnaire images on `api.rxscale.com`, so `choicesByUrl` questions fail. Test tags: `rx_questionnaire_*`.

- New `com.rxscale.patient:scheduling`, used as `rxScale.scheduling`: `appointmentTypes`, `searchSlots` (windows of up to 31 days), `hold`, `confirm`, `cancel`, `rebook` and `join`. A repeated `hold` or `rebook` sends the same idempotency key. Only unpriced appointment types can be confirmed; a priced one gives `PaymentRequired`. `join` returns a `JoinPayload`; `canJoin` and `isOutsideJoinWindow` cover the join window. Printing these values hides the token, the room name and the patient's reasons.

- New `com.rxscale.patient:storefront`: `RxStorefrontView(rx, onEvent)` runs a request for a doctor's review through your storefront, from the email code to the paid request's status, in your theme; a questionnaire with file questions is refused. Without UI: `rxScale.storefront` (`configurator`, `requestCode`, `confirm`, `submitRequest`, `status`, `setDestinationPharmacyEmail`, `savedTrackingToken`, `forgetTrackingToken`). Test tags: `rx_storefront_*`.

- SDK calls that need a booking token at the same time share one call of your `bookingTokenProvider`. Cancelling one SDK call cancels the provider call only when no other SDK call waits for it; the SDK sets no timeout of its own. When your provider throws, or returns a token that an HTTP header cannot carry, the call fails with `RxError.TokenProvider(cause)`, which never contains the token, and your `RxLogger` gets an `http_error` event with `error` `tokenProvider`.

- New `com.rxscale.patient:video` with the composable `RxVideoCallView(rx, payload, onEvent)`. It shows a pre-join screen in your theme, asks for the camera and the microphone, and then starts the call full screen. `onEvent` receives `Joined`, `Left` or `Failed` with `CameraDenied`, `MicrophoneDenied`, `Offline`, `TokenExpired` or `Sdk(message)`. Test tags: `rx_video_*`. Built on the Jitsi Meet SDK 13.3.3; add its Maven repository as shown in the README.

- New waiting room in `com.rxscale.patient:video` for consultations without an appointment: `rxScale.waitingRoom` (`register`, `status`, `updates`, `joinPayload`, `leave`, `phone`, `setPhone`, `onlineDoctors`) and the composable `RxWaitingRoomView(rx, entry, onEvent)`. `updates` reads the status every 15 seconds while the app is in the foreground. The screen warns when the app goes to the background and hands over to the video call when a doctor takes the patient. Its test tags are `rx_waiting_*`.

### Fixes

- A call that sends the booking token and receives 404 asks your `bookingTokenProvider` for a new token and sends that call once more, without waiting. The same request is sent again, so an `Idempotency-Key` it already carries is reused. A second 404 is still `RxError.NotFound`. A call that did not send the booking token is unchanged.

- The chat screen marks a conversation as read up to the newest message on screen, and only while that screen is showing. A message the list has not reached is not marked, and a mark that did not reach the API is sent again.

- `confirm` sends an idempotency key and keeps it for every retry of the same hold. A network failure or a 502, 503 or 504 is retried with that key. A timeout is not retried by itself; call `confirm` again with the same hold and it sends the same key. When the appointment is already booked, that call returns the appointment.

- Questionnaire images load from the origin of the configured `RxEnvironment`. Before, the questionnaire page allowed images from the production API only, so they did not show with any other environment. The environment must use `https` for images to show. The page still makes no other network connection.

- A storefront request kept on the device is no longer lost when the Android Keystore fails for a moment while a new request is saved. The key that protects kept requests is replaced only when the Keystore reports it as permanently invalid or unrecoverable.

- The storefront reads a request that awaits payment every 30 seconds instead of every 4 once the app has been in the foreground for two minutes. Returning to the app reads every 4 seconds again. A status read answered with `RxError.RateLimited` waits at least its `retryAfter`.

- When Android ends the app's process while the patient is away, for example reading the code in a mail app, the storefront comes back on the code step with the email address filled in, and no new code is sent. This also holds when the storefront first fails to load and the patient tries again. After an hour, or a device restart, it comes back on the email step. Answers, details and the delivery address are kept in memory only.

- In the storefront, a new code for the same email address can be sent 60 seconds after the last one. The wait applies on the code step and on the email step, and the button counts the seconds down. A corrected address gets its code at once. After a `RxError.RateLimited` answer, no code is sent to any address until its `retryAfter` has passed (60 seconds without one).

- The SDK's screens take light or dark mode from your `MaterialTheme`'s colour scheme instead of the system setting. A light app on a phone in system dark mode no longer gets dark backgrounds with your light-theme text colours.

- The README and the NOTICE file link the Jitsi repository your package manager downloads the Jitsi Meet SDK from, and the README says that the Jitsi Meet SDK brings its own dependencies (React Native, Hermes, WebRTC) under their own licences, which your app's acknowledgements must list.

- A questionnaire question whose type this SDK does not render is left out of the form. It is not shown, and a required question of such a type does not block completing the questionnaire. When every question is of such a type, the questionnaire can still be completed and submits the answers that remain.

- The README explains how to check that a release tag is signed by RxScale: it lists the SSH key that signs every release commit and tag, and the `git verify-tag` command that checks it.

<!-- released-fragments: a66e5a7cf70fba24,83de9958d708a80e,d5befa0e982b4db5,337406a4717f9711,5ef589c94f4a5982,9c3e765694e5e5c5,c2291dad32bbf621,901aff10825356de,c89973840d9deed8,67238990e525cce7,91653a22b2ac3a94,539ac6b24e40f20d,7d4f3913f4a23ec2,bd8a88ab669d4813,55d24d87e74e2279,c8fafed0d0953aeb,0f8ca8b661e51f9a,51a691896e0d02ab,0ad5151e511b8c27,a45b4f8d09083110,ccd0040cc992a1b2,22d8cd9c092f7e5b,6be4e0bb936bc622,f076ccce791afc30,2b2d33911462e0f8 -->
