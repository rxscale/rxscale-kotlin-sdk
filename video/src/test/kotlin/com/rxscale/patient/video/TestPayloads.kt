package com.rxscale.patient.video

import com.rxscale.patient.core.JoinPayload
import org.robolectric.shadows.ShadowLog
import java.net.URLEncoder
import java.time.Instant
import java.util.Base64

internal val NOW: Instant = Instant.parse("2030-01-15T09:00:00Z")

internal const val ROOM = "room-0001"
internal const val TITLE = "Example Health consultation"
internal const val PATIENT = "Jane Doe"

private val encoder = Base64.getUrlEncoder().withoutPadding()

/** The claims part of [joinToken]: the video host, the expiry, and the participant and room the way join tokens carry them. */
internal fun joinTokenClaims(exp: Instant?): String {
    val claims = buildString {
        append("""{"sub":"meet.example.com"""")
        if (exp != null) append(""","exp":${exp.epochSecond}""")
        append(""","context":{"user":{"name":"$PATIENT"},"room":{"display_title":"$TITLE"}}}""")
    }
    return encoder.encodeToString(claims.encodeToByteArray())
}

/** An unsigned placeholder JWT that expires at [exp]; `null` leaves the claim out. */
internal fun joinToken(exp: Instant?): String {
    val header = encoder.encodeToString("""{"alg":"HS256","typ":"JWT"}""".encodeToByteArray())
    return "$header.${joinTokenClaims(exp)}.placeholder-signature"
}

internal fun joinPayload(exp: Instant? = NOW.plusSeconds(3600), displayTitle: String? = TITLE): JoinPayload =
    JoinPayload(
        roomName = ROOM,
        token = joinToken(exp),
        expiresAt = exp ?: NOW.plusSeconds(3600),
        serverUrl = "https://meet.example.com",
        displayTitle = displayTitle,
    )

/** A line in the form the Jitsi Meet SDK logs when it joins, with this test's placeholder values. */
internal fun jitsiJoinLogLine(token: String): String {
    val unsigned = token.substringBeforeLast('.')
    val subject = URLEncoder.encode("\"$TITLE\"", Charsets.UTF_8).replace("+", "%20")
    return "appNavigate to https://meet.example.com/$ROOM?jwt=$unsigned#jwt=%22$unsigned%22" +
        "&config.subject=$subject&config.readOnlyName=true"
}

/** Everything written to the device log during the test, as `<tag>: <message>` lines. */
internal fun deviceLog(): String = ShadowLog.getLogs().joinToString("\n") { "${it.tag}: ${it.msg}" }

/** What must never reach the device log: the token's claims, the title (plain and URL-encoded), the room and Jitsi's tag. */
internal fun patientDataIn(log: String): List<String> =
    listOf(joinTokenClaims(NOW.plusSeconds(3600)), PATIENT, TITLE, "Example%20Health", ROOM, "JitsiMeetSDK").filter { it in log }
