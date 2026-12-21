package com.rxscale.patient.chat

import com.rxscale.patient.core.RxError

/** What [RxChatView] tells the app. Events carry no message text. */
public sealed class RxChatEvent {
    /**
     * The screen shows the conversation for the first time. Reported once per screen; a
     * configuration change does not report it again.
     */
    public data object Opened : RxChatEvent()

    /** A message the patient wrote on the screen was sent. */
    public data object MessageSent : RxChatEvent()

    /**
     * A message the patient wrote on the screen could not be sent: [error] is why. It stays in the
     * list as not sent, with "Send again".
     */
    public data class SendFailed(public val error: RxError) : RxChatEvent()

    /**
     * The chat cannot be shown: [error] is why.
     *
     * - [RxError.Unauthorized]: the API refused the invites from your chat token provider or the
     *   session, also for an organisation without chat (the API does not say why it refuses an
     *   invite). The screen offers "Try again", which asks your provider again.
     * - [RxError.FeatureUnavailable] (chat was switched off for the organisation while the chat was
     *   open) and [RxError.NotFound] (no such conversation for this patient) end the screen.
     * - Anything else, for example [RxError.TokenProvider] when your provider fails, or a first read
     *   that fails on the server's side ([RxError.Server], [RxError.RateLimited], the API's fixed
     *   `400 "Bad request"`): the screen says the conversation could not be loaded, offers "Try
     *   again" and tries again by itself. A first read that fails for the connection shows that the
     *   patient is offline instead, and is not reported.
     *
     * Reported when the screen comes to one of these states: not again while it stays there, as it
     * tries again by itself or after a configuration change; again after "Try again", or after a
     * read that worked.
     */
    public data class Failed(public val error: RxError) : RxChatEvent()
}
