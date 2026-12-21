package com.rxscale.patient.scheduling

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FixturesTest {
    @Test
    fun everyFixtureRuns() {
        val fixtures = loadSchedulingFixtures()
        assertTrue("the scheduling fixtures are present", fixtures.size >= 30)
        assertEquals("every fixture has a kind this runner knows", setOf("client", "join-window"), fixtures.values.map { it.kind() }.toSet())
        fixtures.forEach { (name, fixture) -> runSchedulingFixture(name, fixture) }
    }

    @Test
    fun noRequestHasAQueryParameterThatCouldCarryPatientData() {
        // The runner checks that each request sends exactly the query of its fixture. A failing
        // request's URL can end up in an error and in a crash report, so its query may only
        // name what is not about the patient.
        val allowed = setOf("shop_uid")
        val clients = loadSchedulingFixtures().filterValues { it.kind() == "client" }
        val keys = mutableSetOf<String>()
        for ((name, fixture) in clients) {
            val expected = fixture.getValue("expected").jsonObject.getValue("requests").jsonArray.map { it.jsonObject }
            val routes = fixture.getValue("routes").jsonObject.keys + expected.map { it.getValue("route").jsonPrimitive.content }
            routes.forEach { assertFalse("$name: a route is a path without a query: $it", '?' in it) }
            expected.forEach { request -> (request["query"] as? JsonObject)?.let { keys += it.keys } }
        }
        assertEquals("query parameters outside the allowlist", emptySet<String>(), keys - allowed)
        assertTrue("the guard sees the one query the client sends", "shop_uid" in keys)
    }
}
