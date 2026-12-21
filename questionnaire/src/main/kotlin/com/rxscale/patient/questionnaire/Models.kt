package com.rxscale.patient.questionnaire

import kotlinx.serialization.json.JsonObject

/**
 * A questionnaire, as the API returns it.
 *
 * @property model the SurveyJS model: pages, questions, logic and translations.
 * @property theme the SurveyJS theme from the questionnaire editor, or `null` without one. On
 *   [RxQuestionnaireView] your app's colours and font are applied on top of it.
 * @property type the questionnaire's type, as set in the RxScale admin.
 * @property identifier the questionnaire's identifier, as set in the RxScale admin.
 * @property version the questionnaire's version, as text.
 *
 * Its text form leaves out [model] and [theme]: a model holds the questionnaire's whole content,
 * which has no place in a log.
 */
public data class Questionnaire(
    public val model: JsonObject,
    public val theme: JsonObject?,
    public val type: String,
    public val identifier: String,
    public val version: String,
) {
    override fun toString(): String =
        "Questionnaire(model=<redacted>, theme=${if (theme == null) "null" else "<redacted>"}, type=$type, identifier=$identifier, version=$version)"
}

/** A product of a questionnaire, which its product questions offer to the patient. */
public data class QuestionnaireProduct(
    public val uid: String,
    public val displayName: String,
)
