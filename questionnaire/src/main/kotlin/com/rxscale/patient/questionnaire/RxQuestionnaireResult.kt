package com.rxscale.patient.questionnaire

import com.rxscale.patient.core.RxError

/** How [RxQuestionnaireView] ended. It reports exactly one result. */
public sealed class RxQuestionnaireResult {
    /**
     * The API accepted the patient's answers as the anamnesis [anamnesisUid]. Your backend links
     * it to the patient or attaches it to the order.
     */
    public data class Completed(public val anamnesisUid: String) : RxQuestionnaireResult()

    /** The patient closed the questionnaire before sending it. Nothing was sent. */
    public data object Cancelled : RxQuestionnaireResult()

    /**
     * The questionnaire cannot be filled in: [error] is why.
     *
     * - [RxError.NotFound]: the questionnaire does not exist, or it is archived. An archived
     *   questionnaire still loads and can be filled in; the server refuses its answers when they
     *   are sent.
     * - [RxError.Server] with a `2xx` status: the questionnaire's model cannot be shown.
     * - [RxError.FeatureUnavailable] with `webview`: the device's Android System WebView is
     *   missing or too old to show the questionnaire securely.
     * - [RxError.FeatureUnavailable] with `renderer`: the app cannot load the SDK's questionnaire
     *   page, because the app was built without the module's assets or something else answered
     *   for them. Trying again cannot fix it; the app's build can.
     *
     * Failures that trying again can fix, such as no connection, are not results: the screen
     * offers to try again.
     */
    public data class Failed(public val error: RxError) : RxQuestionnaireResult()
}
