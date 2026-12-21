package com.rxscale.patient.storefront

import com.rxscale.patient.core.RxError

/** What [RxStorefrontView] tells the app. Events carry nothing the patient entered, and no token. */
public sealed class RxStorefrontEvent {
    /** The patient confirmed their email address with the code. */
    public data object Verified : RxStorefrontEvent()

    /** The request was submitted; its tracking token is kept ([StorefrontClient.savedTrackingToken]), and the payment page opens. */
    public data object Submitted : RxStorefrontEvent()

    /** The screen shows the request in [status]: once per state, the first one included. */
    public data class StatusChanged(public val status: StorefrontStatus) : RxStorefrontEvent()

    /**
     * The flow cannot go on: [error] is why.
     *
     * - [RxError.FeatureUnavailable] with `storefront`: the configuration has no storefront.
     * - [RxError.FeatureUnavailable] with `file_questions`: the storefront's questionnaire asks for
     *   files or a signature, which the storefront cannot take. Change the questionnaire in the
     *   RxScale admin.
     * - [RxError.FeatureUnavailable] with `webview` or `renderer`: the questionnaire screen cannot
     *   show the questionnaire on this device or in this app (see the questionnaire module).
     * - [RxError.NotFound]: there is no storefront with this slug and publishable key.
     * - [RxError.Server] with a `2xx` status: the storefront's questionnaire cannot be shown.
     * - Anything else, such as [RxError.Network] or [RxError.Validation] for a storefront that
     *   cannot take payments at the moment: the storefront could not be loaded, and the screen
     *   offers to try again.
     *
     * Reported each time the storefront cannot be loaded; not again after a configuration change.
     */
    public data class Failed(public val error: RxError) : RxStorefrontEvent()
}
