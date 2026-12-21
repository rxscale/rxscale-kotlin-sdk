package com.rxscale.patient.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration.Companion.seconds

/**
 * Maps a response that is not `2xx` to its [RxError] case. A body that is not a JSON object
 * falls back to the case of the status alone.
 */
internal fun mapHttpError(status: Int, retryAfterHeader: String?, body: ByteArray): RxError {
    val json = parseObject(body)
    val error = json?.get("error")
    return when (status) {
        401, 403 -> {
            val feature = json?.string("feature")
            if (status == 403 && feature != null) RxError.FeatureUnavailable(feature) else RxError.Unauthorized(json?.string("code"))
        }
        402 -> RxError.PaymentRequired()
        404 -> RxError.NotFound()
        409 -> RxError.Conflict(firstMessage(error) ?: "")
        429 -> RxError.RateLimited(retryAfterHeader?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.seconds)
        in 400..499 -> validation(error)
        else -> RxError.Server(status)
    }
}

private fun parseObject(body: ByteArray): JsonObject? = try {
    RxJson.parseToJsonElement(body.decodeToString()) as? JsonObject
}
catch (_: IllegalArgumentException) {
    null
}

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonElement.messageText(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

private fun firstMessage(error: JsonElement?): String? = when (error) {
    is JsonArray -> error.firstNotNullOfOrNull { it.messageText() }
    else -> error?.messageText()
}

private fun validation(error: JsonElement?): RxError.Validation = when (error) {
    is JsonObject -> RxError.Validation(fields = buildMap { flattenFields("", error) }, messages = emptyList())
    is JsonArray -> RxError.Validation(fields = emptyMap(), messages = error.mapNotNull { it.messageText() })
    else -> RxError.Validation(fields = emptyMap(), messages = listOfNotNull(error?.messageText()))
}

/** `{"address": {"postal_code": ["…"]}}` becomes `address.postal_code`; a single string becomes a list. */
private fun MutableMap<String, List<String>>.flattenFields(prefix: String, errors: JsonObject) {
    for ((key, value) in errors) {
        val field = prefix + key
        when (value) {
            is JsonObject -> flattenFields("$field.", value)
            is JsonArray -> value.mapNotNull { it.messageText() }.takeIf { it.isNotEmpty() }?.let { put(field, it) }
            else -> value.messageText()?.let { put(field, listOf(it)) }
        }
    }
}
