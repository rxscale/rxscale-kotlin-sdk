package com.rxscale.patient.storefront

import com.rxscale.patient.core.RxError
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.Instant

@Serializable
internal class ConfiguratorWire(
    val slug: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("support_email") val supportEmail: String? = null,
    @SerialName("continue_url") val continueUrl: String? = null,
    @SerialName("payment_mode") val paymentMode: String? = null,
    @SerialName("review_fee") val reviewFee: MoneyWire,
    val questionnaire: QuestionnaireWire,
    val acknowledgments: List<AcknowledgmentWire> = emptyList(),
    @SerialName("profile_fields") val profileFields: List<ProfileFieldWire> = emptyList(),
) {
    /** The configurator; `null` when its questionnaire has no model to show. */
    fun toModel(): StorefrontConfigurator? {
        val model = questionnaire.model as? JsonObject ?: return null
        return StorefrontConfigurator(
            slug = slug,
            displayName = displayName,
            supportEmail = supportEmail,
            continueUrl = continueUrl,
            isTestMode = paymentMode == "test",
            reviewFee = StorefrontMoney(reviewFee.amount, reviewFee.currency),
            questionnaire = StorefrontQuestionnaire(model, questionnaire.theme as? JsonObject),
            acknowledgments = acknowledgments.map {
                StorefrontAcknowledgment(it.key, it.isRequired, it.textUid, it.version, it.body)
            },
            profileFields = profileFields.map { StorefrontProfileField(it.key, it.name, it.type) },
        )
    }
}

@Serializable
internal class MoneyWire(val amount: Int, val currency: String)

@Serializable
internal class QuestionnaireWire(val model: JsonElement? = null, val theme: JsonElement? = null)

@Serializable
internal class AcknowledgmentWire(
    @SerialName("acknowledgment_key") val key: String,
    @SerialName("is_required") val isRequired: Boolean,
    @SerialName("acknowledgment_text_uid") val textUid: String,
    val version: Int,
    val body: String,
)

@Serializable
internal class ProfileFieldWire(
    @SerialName("field_key") val key: String,
    @SerialName("field_name") val name: String,
    @SerialName("field_type") val type: String,
)

@Serializable
internal class ConfirmedWire(@SerialName("verification_token") val verificationToken: String? = null)

@Serializable
internal class CreatedWire(
    @SerialName("checkout_url") val checkoutUrl: String? = null,
    @SerialName("tracking_token") val trackingToken: String? = null,
)

@Serializable
internal class StatusWire(
    val status: String,
    @SerialName("submitted_at") val submittedAt: Long,
    @SerialName("destination_pharmacy_email") val pharmacyEmail: String? = null,
    val change: String? = null,
) {
    fun toModel(): StorefrontRequestStatus = StorefrontRequestStatus(
        status = storefrontStatusOf(status),
        submittedAt = Instant.ofEpochSecond(submittedAt),
        destination = DestinationWire(pharmacyEmail, change).toModel(),
    )
}

@Serializable
internal class DestinationWire(
    @SerialName("destination_pharmacy_email") val pharmacyEmail: String? = null,
    val change: String? = null,
) {
    fun toModel(): StorefrontDestination = StorefrontDestination(pharmacyEmail, canChange = change == "allowed")
}

/** The API's name of a state; one this SDK version does not know is [StorefrontStatus.UNKNOWN]. */
internal fun storefrontStatusOf(value: String): StorefrontStatus = when (value) {
    "awaiting_payment" -> StorefrontStatus.AWAITING_PAYMENT
    "payment_failed" -> StorefrontStatus.PAYMENT_FAILED
    "awaiting_review" -> StorefrontStatus.AWAITING_REVIEW
    "in_review" -> StorefrontStatus.IN_REVIEW
    "signed" -> StorefrontStatus.SIGNED
    "declined" -> StorefrontStatus.DECLINED
    "refunded" -> StorefrontStatus.REFUNDED
    "needs_attention" -> StorefrontStatus.NEEDS_ATTENTION
    else -> StorefrontStatus.UNKNOWN
}

/**
 * The body of a request, with exactly the keys the API accepts: it refuses any other. Optional
 * fields of a medicine are left out when unset.
 */
internal fun StorefrontRequest.toBody(): JsonObject = buildJsonObject {
    put("verification_token", verificationToken)
    put("questionnaire_answers", questionnaireAnswers)
    put("pharmacy_email", pharmacyEmail)
    putJsonObject("delivery_address") {
        put("first_name", deliveryAddress.firstName)
        put("last_name", deliveryAddress.lastName)
        put("street", deliveryAddress.street)
        put("house_number", deliveryAddress.houseNumber)
        put("zip_code", deliveryAddress.zipCode)
        put("city", deliveryAddress.city)
        put("country", deliveryAddress.country)
    }
    putJsonArray("lines") {
        for (line in lines) {
            add(
                buildJsonObject {
                    put("medication_text", line.medicationText)
                    put("quantity", line.quantity)
                    put("unit", line.unit)
                    line.dosage?.let { put("dosage", it) }
                    line.singleDose?.let { put("single_dose", it) }
                    line.dailyDose?.let { put("daily_dose", it) }
                },
            )
        }
    }
    putJsonArray("accepted_text_uids") { acceptedTextUids.forEach { add(JsonPrimitive(it)) } }
    putJsonObject("profile_fields") { profileFields.forEach { (key, value) -> put(key, value) } }
}

/** [value], unless it is missing or empty: then the answer with [status] cannot be used. */
internal fun required(value: String?, status: Int): String = value?.takeIf { it.isNotEmpty() } ?: throw RxError.Server(status)
