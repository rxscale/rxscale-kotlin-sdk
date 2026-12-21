package com.rxscale.patient.questionnaire

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.rxscale.patient.core.RxJson
import com.rxscale.patient.ui.RxResolvedColors
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Locale

/**
 * A message from the questionnaire page. The bridge protocol has no message that completes the
 * questionnaire: only the SDK's own submit, once the server returned the anamnesis uid, does.
 */
internal sealed interface PageMessage {
    data object Ready : PageMessage

    data class PageChanged(val index: Int, val count: Int) : PageMessage

    /** The patient completed the form; [data] are the answers. Its text form leaves them out. */
    class Submit(val data: JsonObject) : PageMessage {
        override fun toString(): String = "Submit(data=<redacted>)"
    }

    data object CloseRequested : PageMessage

    data class Error(val code: String) : PageMessage

    /**
     * A message too long to be read. Only a submit with large files can be that long, and its
     * answers would be larger than the server takes.
     */
    data object Oversized : PageMessage
}

/**
 * The deepest nesting of objects and arrays the SDK reads in a page message. Answers stay well
 * below it: the API accepts answers nested at most 100 levels deep, and the message adds one.
 */
internal const val MAX_MESSAGE_DEPTH: Int = 128

/** The longest page message the SDK reads: a submit with the largest answers the SDK sends, and its envelope. */
internal const val MAX_MESSAGE_LENGTH: Int = MAX_SUBMISSION_BYTES + 1024

/** The page's error codes that mean nothing can be shown. */
internal val RENDER_FAILURES: Set<String> = setOf("invalid_init", "render_failed")

/** The page's error codes, the only ones the SDK logs. */
internal val PAGE_ERROR_CODES: Set<String> = RENDER_FAILURES + "invalid_message"

/**
 * [data], the text the page posted, as a [PageMessage]; `null` for anything that is not one of
 * the page's messages with valid fields, a `completed` claim included. A text longer than
 * [MAX_MESSAGE_LENGTH] is [PageMessage.Oversized], and one nested deeper than [MAX_MESSAGE_DEPTH]
 * is `null`; neither is parsed.
 */
internal fun parsePageMessage(data: String?): PageMessage? {
    if (data == null) {
        return null
    }
    if (data.length > MAX_MESSAGE_LENGTH) {
        return PageMessage.Oversized
    }
    if (nestsDeeperThan(data, MAX_MESSAGE_DEPTH)) {
        // The parser recurses for each level: a deep enough message would overflow the main thread's stack.
        return null
    }
    val json = try {
        RxJson.parseToJsonElement(data) as? JsonObject
    }
    catch (_: IllegalArgumentException) {
        null
    } ?: return null
    return when ((json["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
        "ready" -> PageMessage.Ready
        "pageChanged" -> {
            val index = (json["index"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            val count = (json["count"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            if (index == null || count == null || index < 0 || count < 0) null else PageMessage.PageChanged(index, count)
        }
        "submit" -> (json["data"] as? JsonObject)?.let { PageMessage.Submit(it) }
        "closeRequested" -> PageMessage.CloseRequested
        "error" -> (json["code"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { PageMessage.Error(it) }
        else -> null
    }
}

/**
 * Whether [text] nests objects and arrays deeper than [limit], read in one pass without parsing:
 * brackets inside strings do not count. Text that is not JSON gets an answer as well; the parser
 * refuses it after.
 */
internal fun nestsDeeperThan(text: String, limit: Int): Boolean {
    var depth = 0
    var inString = false
    var escaped = false
    for (char in text) {
        when {
            escaped -> escaped = false
            inString && char == '\\' -> escaped = true
            char == '"' -> inString = !inString
            inString -> Unit
            char == '{' || char == '[' -> if (++depth > limit) return true
            char == '}' || char == ']' -> depth -= 1
        }
    }
    return false
}

/** What the page shows: the questionnaire's model and theme, and the products its product questions offer. */
internal class QuestionnaireContent(
    val model: JsonObject,
    val theme: JsonObject?,
    val products: List<QuestionnaireProduct>,
)

/** How the page looks: the app's resolved colours, its font, and the questionnaire's language. */
internal data class PageSettings(val colors: RxResolvedColors, val hasAppFont: Boolean, val locale: Locale)

/** The page's `init`: the content, the app's theme tokens, the language and the font URLs. */
internal fun initMessage(content: QuestionnaireContent, settings: PageSettings): String = buildJsonObject {
    put("type", "init")
    put("model", content.model)
    put("theme", content.theme ?: JsonNull)
    putJsonObject("tokens") {
        putJsonObject("colors") {
            val colors = settings.colors
            put("primary", colors.primary.toHex())
            put("onPrimary", colors.onPrimary.toHex())
            put("background", colors.background.toHex())
            put("surface", colors.surface.toHex())
            put("text", colors.text.toHex())
            put("textSecondary", colors.textSecondary.toHex())
            put("border", colors.border.toHex())
            put("error", colors.error.toHex())
            put("success", colors.success.toHex())
        }
        if (settings.hasAppFont) {
            put("fontFamily", Renderer.FONT_FAMILY)
        }
    }
    put("locale", settings.locale.toLanguageTag())
    putJsonArray("products") {
        for (product in content.products) {
            add(
                buildJsonObject {
                    put("uid", product.uid)
                    put("display_name", product.displayName)
                },
            )
        }
    }
    if (settings.hasAppFont) {
        putJsonObject("fontUrls") { Renderer.FONT_URLS.forEach { (weight, url) -> put(weight, url) } }
    }
}.toString()

/** The page's `submitResult`: the API accepted the answers, or the submit failed with [message] shown to the patient. */
internal fun submitResultMessage(message: String?): String = buildJsonObject {
    put("type", "submitResult")
    put("ok", message == null)
    message?.let { put("message", it) }
}.toString()

/** `#RRGGBB`, or `#RRGGBBAA` for a translucent colour: the notation the page accepts. */
internal fun Color.toHex(): String {
    val argb = toArgb()
    val rgb = String.format(Locale.ROOT, "#%06X", argb and 0xFFFFFF)
    val alpha = argb ushr 24
    return if (alpha == 0xFF) rgb else rgb + String.format(Locale.ROOT, "%02X", alpha)
}
