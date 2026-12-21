package com.rxscale.patient.core

import kotlinx.serialization.DeserializationStrategy
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * One API request. [path] is relative to the environment's base URL, e.g. `/v1/patient/...`, and
 * is a template: a segment `{name}` is filled with [pathArguments]`[name]`, sent as one encoded
 * path segment, which must pass [isPathSegment]. Errors name the path as written here, with its
 * placeholders, so a value in the path (a uid, a room name) never reaches an error message: pass
 * every value as an argument.
 *
 * @property timeout how long each attempt may wait to connect, to send, and for each read of the
 *   answer; the HTTP stack's own timeouts when `null`. A timeout is [RxError.Timeout] and is not
 *   retried. It must be between 1 ms and [Int.MAX_VALUE] ms (OkHttp reads 0 as no timeout).
 *
 * @suppress
 */
@RxScaleInternalApi
public class RxRequest(
    public val method: String,
    public val path: String,
    public val pathArguments: Map<String, String> = emptyMap(),
    public val query: Map<String, String> = emptyMap(),
    public val headers: Map<String, String> = emptyMap(),
    public val body: RxRequestBody? = null,
    public val auth: RxAuth = RxAuth.None,
    public val timeout: Duration? = null,
) {
    init {
        val placeholders = pathPlaceholders(path)
        require(placeholders == pathArguments.keys) {
            "RxRequest.pathArguments must name exactly the placeholders of $path: ${placeholders.sorted()}, was ${pathArguments.keys.sorted()}"
        }
        for ((name, value) in pathArguments) {
            // The value stays out of the message, like out of every error: it can be a credential.
            require(isPathSegment(value)) { "RxRequest.pathArguments[$name] is not one path segment" }
        }
        if (timeout != null) {
            require(timeout >= 1.milliseconds && timeout.inWholeMilliseconds <= Int.MAX_VALUE) {
                "RxRequest.timeout must be between 1 ms and ${Int.MAX_VALUE} ms, was $timeout"
            }
        }
    }
}

private val PLACEHOLDER = Regex("^\\{([A-Za-z][A-Za-z0-9_]*)\\}$")

/** The placeholder of a [RxRequest.path] segment such as `{uid}`, or `null` for a literal segment. */
internal fun placeholderOf(segment: String): String? = PLACEHOLDER.matchEntire(segment)?.groupValues?.get(1)

private fun pathPlaceholders(path: String): Set<String> = path.split('/').mapNotNull(::placeholderOf).toSet()

/**
 * @suppress
 */
@RxScaleInternalApi
public class RxRequestBody(public val bytes: ByteArray, public val contentType: String) {
    public companion object {
        public fun json(text: String): RxRequestBody = RxRequestBody(text.encodeToByteArray(), "application/json")
    }
}

/**
 * A successful (`2xx`) response. Header names are lower case.
 *
 * @suppress
 */
@RxScaleInternalApi
public class RxResponse(
    public val status: Int,
    public val headers: Map<String, List<String>>,
    public val body: ByteArray,
) {
    public fun header(name: String): String? = headers[name.lowercase()]?.firstOrNull()

    public fun bodyText(): String = body.decodeToString()

    /**
     * The body decoded with [RxJson]. A body that does not match [deserializer] is the server's
     * failure: [RxError.Server] with this response's status.
     */
    public fun <T> decode(deserializer: DeserializationStrategy<T>): T = try {
        RxJson.decodeFromString(deserializer, bodyText())
    }
    catch (_: IllegalArgumentException) {
        // SerializationException, the parser's error for malformed JSON and wrong shapes alike,
        // is an IllegalArgumentException.
        throw RxError.Server(status)
    }
}

/**
 * How a request authenticates.
 *
 * @suppress
 */
@RxScaleInternalApi
public sealed interface RxAuth {
    public data object None : RxAuth

    /**
     * A token from [tokens] sent in [headerName], prefixed with [scheme] and a space when set
     * (`Authorization: Bearer <token>`).
     */
    public class Token(
        public val headerName: String,
        public val scheme: String?,
        public val tokens: RxTokenCache,
    ) : RxAuth
}
