package com.rxscale.patient.storefront

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorefrontFixturesTest {
    @Test
    fun everyFixtureRuns() {
        val fixtures = loadStorefrontFixtures()
        assertTrue("the storefront fixtures are present", fixtures.size >= 40)
        assertEquals("every fixture is a client fixture", setOf("client"), fixtures.values.map { it.kind() }.toSet())
        fixtures.forEach { (name, fixture) -> runStorefrontFixture(name, fixture) }
    }

    @Test
    fun noRequestHasAQuery() {
        // A failing request's URL can end up in an error and in a crash report: the storefront's
        // requests carry everything in the body or, as an opaque token, in the path.
        for ((name, fixture) in loadStorefrontFixtures()) {
            val expected = fixture.getValue("expected").jsonObject.getValue("requests").jsonArray.map { it.jsonObject }
            val routes = fixture.getValue("routes").jsonObject.keys + expected.map { it.getValue("route").jsonPrimitive.content }
            routes.forEach { assertFalse("$name: a route is a path without a query: $it", '?' in it) }
            expected.forEach { assertEquals("$name: ${it["route"]} has no query", null, it["query"]) }
        }
    }

    @Test
    fun everyRequestNamesTheStorefrontByItsSlugAndKeyAndNoOtherCredential() {
        var checked = 0
        for ((name, fixture) in loadStorefrontFixtures()) {
            val storefront = fixture["storefront"] as? JsonObject ?: continue
            val slug = storefront.getValue("slug").jsonPrimitive.content
            val key = storefront.getValue("publishableKey").jsonPrimitive.content
            val expected = fixture.getValue("expected").jsonObject.getValue("requests").jsonArray.map { it.jsonObject }
            for (request in expected) {
                val route = request.getValue("route").jsonPrimitive.content
                val headers = request.getValue("headers").jsonObject
                assertTrue("$name: $route is under the storefront's slug", route.substringAfter(' ').startsWith("/v1/storefront/$slug/"))
                assertEquals("$name: $route sends the publishable key", JsonPrimitive(key), headers["X-Storefront-Key"])
                assertEquals("$name: $route sends no Authorization", JsonNull, headers["Authorization"])
                assertFalse("$name: $route sends no booking token", request.getValue("bookingToken").jsonPrimitive.content.toBoolean())
                checked++
            }
        }
        assertTrue("the guard sees requests", checked > 30)
    }
}
