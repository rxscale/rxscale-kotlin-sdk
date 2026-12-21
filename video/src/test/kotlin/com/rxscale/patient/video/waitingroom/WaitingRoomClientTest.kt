package com.rxscale.patient.video.waitingroom

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaitingRoomFixturesTest {
    @Test
    fun everyFixtureRuns() {
        val fixtures = loadWaitingRoomFixtures()
        assertTrue("the waiting-room fixtures are present", fixtures.size >= 20)
        assertEquals("every fixture is a client fixture", setOf("client"), fixtures.values.map { it.kind() }.toSet())
        fixtures.forEach { (name, fixture) -> runWaitingRoomFixture(name, fixture) }
    }

    @Test
    fun noRequestHasAQueryParameterThatCouldCarryPatientData() {
        // A failing request's URL can end up in an error and in a crash report, so its query may
        // only name what is not about the patient.
        val allowed = setOf("shop_uid")
        val keys = mutableSetOf<String>()
        for ((name, fixture) in loadWaitingRoomFixtures()) {
            val expected = fixture.getValue("expected").jsonObject.getValue("requests").jsonArray.map { it.jsonObject }
            val routes = fixture.getValue("routes").jsonObject.keys + expected.map { it.getValue("route").jsonPrimitive.content }
            routes.forEach { assertFalse("$name: a route is a path without a query: $it", '?' in it) }
            expected.forEach { request -> (request["query"] as? JsonObject)?.let { keys += it.keys } }
        }
        assertEquals("query parameters outside the allowlist", emptySet<String>(), keys - allowed)
        assertTrue("the guard sees the one query the client sends", "shop_uid" in keys)
    }

    @Test
    fun everyRouteWithAQueueUidCarriesItAsTheQueueCredentialAndNoOtherRouteDoes() {
        for ((name, fixture) in loadWaitingRoomFixtures()) {
            val expected = fixture.getValue("expected").jsonObject.getValue("requests").jsonArray.map { it.jsonObject }
            for (request in expected) {
                val route = request.getValue("route").jsonPrimitive.content
                val headers = request["headers"]?.jsonObject.orEmpty()
                // JsonNull is a primitive that is not a string: "must be absent".
                val credential = (headers["Authorization"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                assertTrue("$name: $route checks Authorization", "Authorization" in headers)
                if ("/queue-0001" in route) {
                    assertEquals("$name: $route", "Queue queue-0001", credential)
                }
                else {
                    assertEquals("$name: $route sends no credential", null, credential)
                }
            }
        }
    }
}

class RegisterTest {
    @Test
    fun registersWithTheShopThePatientAndTheOptionalFields() = runWaitingRoomFixtures("register-created", "register-without-optional-fields")

    @Test
    fun aShopWithoutSelfRegistrationIsNotFound() = runWaitingRoomFixtures("register-not-allowed-for-shop")

    @Test
    fun registerIsNotRepeatedAfterA502() = runWaitingRoomFixtures("register-not-retried")
}

class StatusTest {
    @Test
    fun statusCasesDecodeFromFixtures() = runWaitingRoomFixtures(
        "status-waiting",
        "status-waiting-without-doctors",
        "status-allocated",
        "status-timed-out",
        "status-cancelled",
    )

    @Test
    fun anUnknownStateIsAServerFailure() = runWaitingRoomFixtures("status-unknown-state")

    @Test
    fun anUnknownEntryIsNotFound() = runWaitingRoomFixtures("status-not-found")

    @Test
    fun theApisFixedBadRequestOnAStatusReadIsReadAgainAndTheEntryKeepsItsPlace() =
        runWaitingRoomFixtures("status-api-failure-is-read-again")

    @Test
    fun aQueueUidThatCannotBeSentIsNotFoundWithoutARequest() =
        runWaitingRoomFixtures("queue-uid-not-a-path-segment", "queue-uid-not-a-header-value")
}

class WaitingRoomJoinTest {
    @Test
    fun theJoinPayloadExpiresWithTheTokensExp() = runWaitingRoomFixtures("join-payload")

    @Test
    fun anEntryNoDoctorAcceptedHasNoJoinPayload() = runWaitingRoomFixtures("join-payload-not-allocated")

    @Test
    fun aTokenWithoutExpiryOrHostIsAServerFailure() =
        runWaitingRoomFixtures("join-payload-token-without-expiry", "join-payload-token-without-host")
}

class LeaveTest {
    @Test
    fun leaveDeletesTheEntry() = runWaitingRoomFixtures("leave")
}

class PhoneTest {
    @Test
    fun phoneReadsTheMaskedNumberOrNone() = runWaitingRoomFixtures("phone-on-file", "phone-none")

    @Test
    fun setPhoneSendsPut() = runWaitingRoomFixtures("set-phone")

    @Test
    fun aNumberOnFileIsAConflict() = runWaitingRoomFixtures("set-phone-already-on-file")

    @Test
    fun theServersLengthRuleIsAValidationError() = runWaitingRoomFixtures("set-phone-invalid")
}

class OnlineDoctorsTest {
    @Test
    fun listsTheDoctorsOnline() = runWaitingRoomFixtures("online-doctors", "online-doctors-none")

    @Test
    fun anUnknownShopIsNotFound() = runWaitingRoomFixtures("online-doctors-unknown-shop")
}
