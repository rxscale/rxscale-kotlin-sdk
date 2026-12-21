package com.rxscale.patient.core

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

/**
 * What a video call needs to start: the room, the patient's token for it, and the video server.
 *
 * @property roomName the video room.
 * @property token the patient's token for the room; it expires at [expiresAt].
 * @property serverUrl the video server, e.g. `https://meet.example.com`.
 * @property displayTitle the room's title for the patient, or `null` when it could not be loaded.
 *
 * [toString] leaves out [roomName] and [token]: each of them opens the consultation room on the
 * video server, so logging a payload must not log the patient's access to the room.
 */
public data class JoinPayload(
    public val roomName: String,
    public val token: String,
    public val expiresAt: Instant,
    public val serverUrl: String,
    public val displayTitle: String?,
) {
    override fun toString(): String =
        "JoinPayload(roomName=<redacted>, token=<redacted>, expiresAt=$expiresAt, serverUrl=$serverUrl, displayTitle=$displayTitle)"
}

/**
 * Completes a join token into a [JoinPayload]: finds the video server and the room's title.
 *
 * The video server comes from `GET /v1/patient/sdk-config`, read again for every join, and must
 * be the host the token was issued for (its `sub` claim). When the two differ the configuration is
 * read once more; when they still differ the token's host is used and `video_host_mismatch` is
 * logged. When the configuration cannot be read, the token's host is used.
 *
 * Each request for the configuration and for the title gives up after 5 s without an answer
 * (per attempt; a mismatch reads the configuration twice, and failures the HTTP stack retries are
 * retried). A timeout is not retried and gives the token's host or a `null` title.
 *
 * @suppress
 */
@RxScaleInternalApi
public class RxJoinPayloads(private val http: RxHttpClient, private val logger: RxLogger?) {
    /** The payload for [token], or `null` when the token names no usable video host. */
    public suspend fun resolve(roomName: String, token: String, expiresAt: Instant): JoinPayload? {
        val host = jwtVideoHost(token) ?: return null
        return coroutineScope {
            val title = async { displayTitle(roomName) }
            JoinPayload(roomName, token, expiresAt, serverUrl(host), title.await())
        }
    }

    private suspend fun serverUrl(tokenHost: String): String {
        var mismatched = false
        repeat(CONFIG_READS) {
            val configured = configuredAuthority() ?: return fallback(tokenHost, mismatched)
            if (configured.equals(tokenHost, ignoreCase = true)) {
                return "https://$configured"
            }
            mismatched = true
        }
        return fallback(tokenHost, mismatched)
    }

    /** The token's host; logged when the configuration named another one and none that matched. */
    private fun fallback(tokenHost: String, mismatched: Boolean): String {
        if (mismatched) {
            // Neither host goes into the event: they would tell which deployment the patient uses.
            logger?.log(RxLogEvent("video_host_mismatch", RxLogLevel.WARNING))
        }
        return "https://$tokenHost"
    }

    private suspend fun configuredAuthority(): String? {
        val config = try {
            http.send(RxRequest("GET", "/v1/patient/sdk-config", timeout = SOFT_READ_TIMEOUT)).decode(SdkConfig.serializer())
        }
        catch (_: RxError) {
            return null
        }
        val video = config.video ?: return null
        if (video.provider != "jitsi") {
            return null
        }
        return video.serverUrl?.let(::serverUrlAuthority)
    }

    private suspend fun displayTitle(roomName: String): String? {
        if (!isPathSegment(roomName)) {
            return null
        }
        return try {
            http.send(displayTitleRequest(roomName))
                .decode(DisplayTitle.serializer())
                .displayTitle
        }
        catch (_: RxError) {
            null
        }
    }

    internal companion object {
        private const val CONFIG_READS = 2

        /** The wait of each attempt of the two reads that a join can do without. */
        val SOFT_READ_TIMEOUT = 5.seconds

        /** The title read of [roomName]: the room is an argument, so an error names `{room}`, never the room. */
        fun displayTitleRequest(roomName: String): RxRequest = RxRequest(
            "GET",
            "/v1/patient/meeting-rooms/{room}/display-title",
            pathArguments = mapOf("room" to roomName),
            timeout = SOFT_READ_TIMEOUT,
        )
    }
}

@Serializable
private class SdkConfig(val video: Video? = null) {
    @Serializable
    class Video(val provider: String? = null, @SerialName("server_url") val serverUrl: String? = null)
}

@Serializable
private class DisplayTitle(@SerialName("display_title") val displayTitle: String? = null)

private const val AUTHORITY = "[A-Za-z0-9.-]+(?::[0-9]{1,5})?"
private val HOST = Regex("^$AUTHORITY$")
private val SERVER_URL = Regex("^[Hh][Tt][Tt][Pp][Ss]://($AUTHORITY)/?$")

/** The video host of a join token: its `sub` claim, a host with an optional port; `null` otherwise. */
internal fun jwtVideoHost(token: String): String? {
    val sub = jwtClaims(token)?.get("sub") as? JsonPrimitive ?: return null
    return sub.takeIf { it.isString }?.content?.takeIf { HOST.matches(it) }
}

/** The host and port of an `https` server URL without a path; `null` for any other URL. */
internal fun serverUrlAuthority(url: String): String? = SERVER_URL.matchEntire(url)?.groupValues?.get(1)

/**
 * Whether [value] can be sent as one path segment: not empty and not `.` or `..`, which OkHttp
 * drops or resolves against the segment before it, and no `/` or `\`, which the HTTP stack
 * encodes but a server can decode into a separator before it routes.
 *
 * @suppress
 */
@RxScaleInternalApi
public fun isPathSegment(value: String): Boolean =
    value.isNotEmpty() && value != "." && value != ".." && '/' !in value && '\\' !in value
