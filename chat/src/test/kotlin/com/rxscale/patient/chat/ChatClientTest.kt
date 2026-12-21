package com.rxscale.patient.chat

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatFixturesTest {
    @Test
    fun everyFixtureRuns() {
        val fixtures = loadChatFixtures()
        assertTrue("the chat fixtures are present", fixtures.size >= 30)
        assertEquals("every fixture is a client fixture", setOf("client"), fixtures.values.map { it.kind() }.toSet())
        fixtures.forEach { (name, fixture) -> runChatFixture(name, fixture) }
    }

    @Test
    fun noRequestHasAQueryParameterThatCouldCarryPatientData() {
        // A failing request's URL can end up in an error and in a crash report, so its query may
        // only name what is not about the patient: a sequence number and a page size.
        val allowed = setOf("after_sequence", "limit")
        val keys = mutableSetOf<String>()
        for ((name, fixture) in loadChatFixtures()) {
            val expected = fixture.getValue("expected").jsonObject.getValue("requests").jsonArray.map { it.jsonObject }
            val routes = fixture.getValue("routes").jsonObject.keys + expected.map { it.getValue("route").jsonPrimitive.content }
            routes.forEach { assertFalse("$name: a route is a path without a query: $it", '?' in it) }
            expected.forEach { request -> (request["query"] as? JsonObject)?.let { keys += it.keys } }
        }
        assertEquals("query parameters outside the allowlist", emptySet<String>(), keys - allowed)
        assertTrue("the guard sees the query the client sends", "limit" in keys)
    }

    @Test
    fun everyConversationRouteCarriesTheSessionAndRedeemCarriesNone() {
        for ((name, fixture) in loadChatFixtures()) {
            val expected = fixture.getValue("expected").jsonObject.getValue("requests").jsonArray.map { it.jsonObject }
            for (request in expected) {
                val route = request.getValue("route").jsonPrimitive.content
                val headers = request["headers"]?.jsonObject.orEmpty()
                // JsonNull is a primitive that is not a string: "must be absent".
                val credential = (headers["Authorization"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                assertTrue("$name: $route checks Authorization", "Authorization" in headers)
                if (route.endsWith("/v1/patient/chat/token/redeem")) {
                    assertEquals("$name: $route sends no credential", null, credential)
                }
                else {
                    assertTrue("$name: $route sends the session as a Bearer token: $credential", credential?.startsWith("Bearer \$jwt:") == true)
                }
            }
        }
    }
}

class OpenTest {
    @Test
    fun opensWithAnInviteFromTheProvider() = runChatFixtures("open", "open-reuses-the-session")

    @Test
    fun aRefusedInviteIsFollowedByOneMoreThenUnauthorized() =
        runChatFixtures("open-invite-refused-once", "open-invite-refused-twice", "open-invite-for-another-conversation")

    @Test
    fun aSessionWithoutExpiryIsAServerFailure() = runChatFixtures("open-session-without-expiry", "messages-session-without-expiry")

    @Test
    fun aSessionThatCannotGoIntoAHeaderIsAServerFailure() = runChatFixtures("open-session-outside-visible-ascii")

    @Test
    fun redeemIsNotRepeated() = runChatFixtures("open-redeem-not-retried")

    @Test
    fun aFailingProviderIsTokenProvider() = runChatFixtures("open-token-provider-fails")

    @Test
    fun aSessionAboutToExpireIsReplacedBeforeARequest() = runChatFixtures("open-expired-session-is-redeemed-again")

    @Test
    fun aConversationUidThatCannotBeSentIsNotFoundWithoutARequest() = runChatFixtures("conversation-uid-not-a-path-segment")
}

class MessagesTest {
    @Test
    fun startsWithTheLatestWindow() = runChatFixtures("messages-latest-window", "messages-empty", "messages-text-not-available")

    @Test
    fun theApisOwnFailureOnAReadPassesAndTheNextReadFollows() = runChatFixtures("messages-api-failure-is-read-again")

    @Test
    fun aRefusedQueryEndsTheRead() = runChatFixtures("messages-refused-query-ends-the-read")

    @Test
    fun anUnknownSenderIsSomeoneOtherAndAnUnknownMessageTypeHasNoText() = runChatFixtures("messages-unknown-sender", "messages-unknown-message-type")

    @Test
    fun theFeatureGateIsFeatureUnavailable() = runChatFixtures("messages-feature-unavailable")

    @Test
    fun anUnknownConversationIsNotFound() = runChatFixtures("messages-not-found")

    @Test
    fun a401RedeemsOnceAndRetries() = runChatFixtures("messages-session-refused-redeems-again", "messages-session-refused-twice")

    @Test
    fun aRefusalWithoutTheSessionCodeDoesNotSpendAnotherInvite() = runChatFixtures("messages-refused-without-the-session-code")
}

class SendTest {
    @Test
    fun sendsTheTrimmedTextWithAClientMessageUuid() =
        runChatFixtures("send", "send-trims-the-text", "send-keeps-what-is-not-white-space", "send-two-messages-two-uuids")

    @Test
    fun blankTextIsRefusedWithoutARequest() = runChatFixtures("send-blank-text-refused")

    @Test
    fun aRepeatedSendReusesTheUuidAndTheAnswerWithTheMessageIsSuccess() =
        runChatFixtures("send-repeated-after-disconnect-with-the-same-uuid", "send-retry-reuses-the-uuid")

    @Test
    fun theFeatureGateIsFeatureUnavailable() = runChatFixtures("send-feature-unavailable")

    @Test
    fun anAnswerForAnotherMessageIsAServerFailure() = runChatFixtures("send-answer-for-another-message")

    @Test
    fun theApisOwnFailureOnASendIsAFailedSend() = runChatFixtures("send-api-failure-fails-the-send")
}

class MarkReadTest {
    @Test
    fun postsTheSequenceNumber() = runChatFixtures("mark-read")

    @Test
    fun theMarkerNeverMovesBackwards() =
        runChatFixtures("mark-read-never-moves-backwards", "mark-read-failure-does-not-move-the-marker", "mark-read-before-the-first-message")
}

class TypingTest {
    @Test
    fun postsTyping() = runChatFixtures("typing")

    @Test
    fun typingIsThrottledUnlessItFailed() = runChatFixtures("typing-throttled", "typing-failure-is-not-throttled")

    @Test
    fun typingStatusReadsTheDoctorsState() =
        runChatFixtures("typing-status", "typing-status-not-typing", "typing-status-feature-unavailable")
}
