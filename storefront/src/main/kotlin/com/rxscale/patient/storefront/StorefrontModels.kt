package com.rxscale.patient.storefront

import kotlinx.serialization.json.JsonObject
import java.time.Instant

/**
 * What a storefront offers, as set up in the RxScale admin: everything the patient's request form
 * needs.
 *
 * @property slug the storefront's slug.
 * @property displayName the storefront's name, for the patient.
 * @property supportEmail where patients ask about their requests; `null` without one.
 * @property continueUrl where the storefront sends patients after paying; `null` without one.
 * @property isTestMode payments are test payments: no money is taken.
 * @property reviewFee what the patient pays for the doctor's review.
 * @property questionnaire the questionnaire the patient answers.
 * @property acknowledgments the texts the patient confirms before paying, in the order to show.
 * @property profileFields further details the storefront asks for, in the order to show.
 */
public data class StorefrontConfigurator(
    public val slug: String,
    public val displayName: String,
    public val supportEmail: String?,
    public val continueUrl: String?,
    public val isTestMode: Boolean,
    public val reviewFee: StorefrontMoney,
    public val questionnaire: StorefrontQuestionnaire,
    public val acknowledgments: List<StorefrontAcknowledgment>,
    public val profileFields: List<StorefrontProfileField>,
)

/** An amount of money: [amount] in the currency's minor unit (cents), [currency] its ISO 4217 code. */
public data class StorefrontMoney(
    public val amount: Int,
    public val currency: String,
)

/**
 * The storefront's questionnaire: the SurveyJS [model] and [theme] (`null` without one).
 *
 * Its text form leaves out [model] and [theme]: a model holds the questionnaire's whole content,
 * which has no place in a log.
 */
public data class StorefrontQuestionnaire(
    public val model: JsonObject,
    public val theme: JsonObject?,
) {
    override fun toString(): String =
        "StorefrontQuestionnaire(model=<redacted>, theme=${if (theme == null) "null" else "<redacted>"})"
}

/**
 * A text the patient confirms before paying.
 *
 * @property key what the text is about, as set in the RxScale admin.
 * @property isRequired the patient must confirm it before paying.
 * @property textUid the exact wording shown; send it in [StorefrontRequest.acceptedTextUids] when
 *   the patient confirmed it. A new wording gets a new uid.
 * @property version the wording's version.
 * @property body the wording.
 */
public data class StorefrontAcknowledgment(
    public val key: String,
    public val isRequired: Boolean,
    public val textUid: String,
    public val version: Int,
    public val body: String,
)

/**
 * A detail the storefront asks the patient for, sent in [StorefrontRequest.profileFields] under
 * [key].
 *
 * @property name the field's label, as set in the RxScale admin.
 * @property type what the field holds, as the API names it: `date_of_birth` (a date as
 *   `YYYY-MM-DD`), `phone_number`, `name`, `last_name`, `gender` or `string`. Other values may
 *   come in later versions of the API; ask for them as text.
 */
public data class StorefrontProfileField(
    public val key: String,
    public val name: String,
    public val type: String,
)

/**
 * One request for a doctor's review, paid for at [SubmittedRequest.checkoutUrl].
 *
 * @property verificationToken what [StorefrontClient.confirm] returned for the patient's email
 *   address. The request is filed under that address.
 * @property questionnaireAnswers the answers to the configurator's questionnaire, as SurveyJS
 *   gives them. They must not contain files: the storefront takes no file answers.
 * @property pharmacyEmail where the signed prescription is sent. It must not be the patient's own
 *   email address.
 * @property deliveryAddress the patient's home address.
 * @property lines the medicines the patient asks for, in order; none leaves the whole prescription
 *   to the doctor.
 * @property acceptedTextUids [StorefrontAcknowledgment.textUid] of every text the patient
 *   confirmed.
 * @property profileFields the patient's answer to each [StorefrontProfileField], by its key.
 *
 * Its text form leaves out everything the patient entered.
 */
public data class StorefrontRequest(
    public val verificationToken: String,
    public val questionnaireAnswers: JsonObject,
    public val pharmacyEmail: String,
    public val deliveryAddress: StorefrontAddress,
    public val lines: List<StorefrontLine> = emptyList(),
    public val acceptedTextUids: List<String> = emptyList(),
    public val profileFields: Map<String, String> = emptyMap(),
) {
    override fun toString(): String =
        "StorefrontRequest(verificationToken=<redacted>, questionnaireAnswers=<redacted>, pharmacyEmail=<redacted>, " +
            "deliveryAddress=<redacted>, lines=${lines.size}, acceptedTextUids=$acceptedTextUids, profileFields=<redacted>)"
}

/**
 * The patient's home address. [country] is a two-letter code such as `DE`. Its text form leaves
 * out every part.
 */
public data class StorefrontAddress(
    public val firstName: String,
    public val lastName: String,
    public val street: String,
    public val houseNumber: String,
    public val zipCode: String,
    public val city: String,
    public val country: String,
) {
    override fun toString(): String = "StorefrontAddress(<redacted>)"
}

/**
 * A medicine the patient asks the doctor to consider: [medicationText] in their own words, a
 * [quantity] from 1 to 999 in [unit] (such as `Stück`, `Packung`, `g` or `ml`), and optionally a
 * [dosage], the [singleDose] and the [dailyDose] in their own words. Its text form leaves out the
 * patient's words.
 */
public data class StorefrontLine(
    public val medicationText: String,
    public val quantity: Int,
    public val unit: String,
    public val dosage: String? = null,
    public val singleDose: String? = null,
    public val dailyDose: String? = null,
) {
    override fun toString(): String = "StorefrontLine(medicationText=<redacted>, quantity=$quantity, unit=$unit, …)"
}

/**
 * A request that was submitted: the patient pays at [checkoutUrl], and [trackingToken] reads its
 * [StorefrontClient.status]. Both are credentials: keep them out of logs. Its text form leaves
 * them out.
 */
public data class SubmittedRequest(
    public val checkoutUrl: String,
    public val trackingToken: String,
) {
    override fun toString(): String = "SubmittedRequest(checkoutUrl=<redacted>, trackingToken=<redacted>)"
}

/** How far a request has come, when it was submitted, and where its prescription goes. */
public data class StorefrontRequestStatus(
    public val status: StorefrontStatus,
    public val submittedAt: Instant,
    public val destination: StorefrontDestination,
)

/** How far a request has come. */
public enum class StorefrontStatus {
    /** The payment has not arrived yet. */
    AWAITING_PAYMENT,

    /** The payment did not go through, expired or was cancelled: no money was taken. */
    PAYMENT_FAILED,

    /** The fee is paid; the request is on its way to a doctor. */
    AWAITING_REVIEW,

    /** A doctor has the request. */
    IN_REVIEW,

    /** A prescription was issued and sent to the pharmacy. */
    SIGNED,

    /** The doctor decided not to prescribe. */
    DECLINED,

    /** The fee was refunded. */
    REFUNDED,

    /** The payment arrived but the request did not reach a doctor: the patient should contact the storefront. */
    NEEDS_ATTENTION,

    /** A state this SDK version does not know yet. The request goes on; show it as being processed. */
    UNKNOWN,
}

/**
 * The pharmacy address a request's prescription is sent to: [pharmacyEmail] (`null` while none is
 * set), and whether the patient [canChange] it with [StorefrontClient.setDestinationPharmacyEmail].
 * Its text form leaves out the address.
 */
public data class StorefrontDestination(
    public val pharmacyEmail: String?,
    public val canChange: Boolean,
) {
    override fun toString(): String =
        "StorefrontDestination(pharmacyEmail=${if (pharmacyEmail == null) "null" else "<redacted>"}, canChange=$canChange)"
}
