package com.rxscale.patient.questionnaire

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

@Serializable
internal class QuestionnaireWire(
    val model: JsonObject,
    val theme: JsonObject? = null,
    val type: String,
    val identifier: String,
    @Serializable(with = TextOrNumber::class) val version: String,
) {
    fun toModel(): Questionnaire = Questionnaire(model, theme, type, identifier, version)
}

@Serializable
internal class ProductWire(
    val uid: String,
    @SerialName("display_name") val displayName: String,
) {
    fun toModel(): QuestionnaireProduct = QuestionnaireProduct(uid, displayName)
}

internal val ProductsWire: KSerializer<List<ProductWire>> = ListSerializer(ProductWire.serializer())

@Serializable
internal class SubmissionWire(val uid: String)

/**
 * A text or a number, read as its text: `version` may arrive as text or as a number, although the
 * API documentation calls it an integer. `null` and booleans are not the documented shape.
 */
internal object TextOrNumber : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("TextOrNumber", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String {
        val json = decoder as? JsonDecoder ?: throw SerializationException("TextOrNumber reads JSON only")
        val element = json.decodeJsonElement()
        if (element !is JsonPrimitive || element is JsonNull || (!element.isString && element.booleanOrNull != null)) {
            throw SerializationException("expected a text or a number")
        }
        return element.content
    }

    override fun serialize(encoder: Encoder, value: String): Unit = encoder.encodeString(value)
}
