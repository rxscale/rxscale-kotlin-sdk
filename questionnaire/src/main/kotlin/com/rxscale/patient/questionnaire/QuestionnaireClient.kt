package com.rxscale.patient.questionnaire

import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxRequest
import com.rxscale.patient.core.RxRequestBody
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.isPathSegment
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The questionnaire client of this [RxScale]: one instance per [RxScale]. */
public val RxScale.questionnaires: QuestionnaireClient
    get() = client(QuestionnaireClient::class) { QuestionnaireClient(it.http) }

/**
 * Reads questionnaires and their products and submits a patient's answers. Every call throws an
 * [RxError] when it fails. The questionnaire routes are public: no call needs a token.
 *
 * An id that cannot be sent as one URL path segment (empty, `.`, `..`, or with `/` or `\`)
 * names no questionnaire: those calls fail with [RxError.NotFound] without a request.
 */
public class QuestionnaireClient internal constructor(private val http: RxHttpClient) {
    /** The questionnaire [id]: its SurveyJS model and theme, its type, identifier and version. */
    public suspend fun questionnaire(id: String): Questionnaire =
        http.send(RxRequest("GET", "$BASE/{questionnaire_id}", pathArguments = idArgument(id)))
            .decode(QuestionnaireWire.serializer())
            .toModel()

    /** The products of the questionnaire [questionnaireId], which its product questions offer. */
    public suspend fun products(questionnaireId: String): List<QuestionnaireProduct> =
        http.send(RxRequest("GET", "$BASE/{questionnaire_id}/products", pathArguments = idArgument(questionnaireId)))
            .decode(ProductsWire)
            .map { it.toModel() }

    /**
     * Submits the patient's answers [data], SurveyJS's answer object, to the questionnaire
     * [questionnaireId] and returns the uid of the new anamnesis. Your backend links it to the
     * patient or attaches it to an order.
     *
     * The API checks the answers against the questionnaire first. File and signature answers go
     * as the data URLs SurveyJS keeps (`data:<type>;base64,…`); the API keeps those of the
     * questions at the top level of [data] as files of the anamnesis.
     *
     * - Answers the server refuses fail with [RxError.Validation], without fields or messages:
     *   the server's messages can quote answers, and answers never go into an error.
     * - Answers larger than the server takes (32 MiB of request; about 24 MB of files, which grow
     *   by a third as data URLs) fail with [RxError.Validation] whose only message is the server's
     *   `Request body too large`. The SDK does not send a body over 32 MiB less 64 KiB, which leaves
     *   room for the request's headers.
     * - [RxError.Server] with `502` means the check was not available; trying again can succeed.
     * - Every call creates an anamnesis, so a failed call is not repeated by the SDK. When its
     *   answer was lost ([RxError.Network], [RxError.Timeout]), one may have been created all the
     *   same.
     */
    public suspend fun submit(questionnaireId: String, data: JsonObject): String {
        val path = idArgument(questionnaireId)
        val body = RxRequestBody.json(buildJsonObject { put("data", data) }.toString())
        if (body.bytes.size > MAX_SUBMISSION_BYTES) {
            throw answersTooLarge()
        }
        val response = try {
            http.send(RxRequest("POST", "$BASE/{questionnaire_id}/submissions", pathArguments = path, body = body))
        }
        catch (error: RxError) {
            throw error.withoutServerText()
        }
        return response.decode(SubmissionWire.serializer()).uid
    }

    private companion object {
        const val BASE = "/v4/anamnesis/questionnaires"

        /**
         * [id] as the `{questionnaire_id}` of a route. An id that cannot be one path segment names
         * no questionnaire: notFound, as the server would say.
         */
        fun idArgument(id: String): Map<String, String> = if (isPathSegment(id)) mapOf("questionnaire_id" to id) else throw RxError.NotFound()

        /** What the server answers to answers larger than it takes. */
        fun answersTooLarge(): RxError.Validation = RxError.Validation(fields = emptyMap(), messages = listOf(BODY_TOO_LARGE))

        /**
         * The error of a failed submit without any text from the server's answer: a validator's
         * message can quote what the patient answered. The `413`'s fixed text quotes nothing and stays.
         */
        fun RxError.withoutServerText(): RxError = when {
            isAnswersTooLarge -> this
            this is RxError.Validation -> RxError.Validation(fields = emptyMap(), messages = emptyList())
            this is RxError.Conflict -> RxError.Conflict("")
            this is RxError.Unauthorized -> RxError.Unauthorized(code = null)
            else -> this
        }
    }
}

/**
 * The largest request body the SDK sends, in UTF-8 bytes: 32 MiB less 64 KiB. The API refuses
 * requests over 32 MiB, and counts the whole request, headers included; a request just over that
 * can be refused without the API's JSON answer, so the SDK leaves room for the headers.
 */
internal const val MAX_SUBMISSION_BYTES: Int = 32 * 1024 * 1024 - 64 * 1024

/** The `error` of the API's `413`, the one text of an API answer a submit error keeps. */
internal const val BODY_TOO_LARGE: String = "Request body too large"

/**
 * The submit was refused because the answers are larger than the server takes: the server's `413`
 * as the HTTP stack maps it, which [QuestionnaireClient.submit] also throws without sending
 * answers it knows are too large.
 */
internal val RxError.isAnswersTooLarge: Boolean
    get() = this is RxError.Validation && fields.isEmpty() && messages == listOf(BODY_TOO_LARGE)
