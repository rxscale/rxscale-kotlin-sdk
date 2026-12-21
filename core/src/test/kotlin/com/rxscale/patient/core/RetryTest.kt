package com.rxscale.patient.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryTest {
    @Test
    fun retriesOnlyIdempotentRequests() {
        val fixtures = loadFixtures("core").filterValues { it.kind == "retry" }
        assertTrue("the retry fixtures are present", fixtures.size >= 10)
        fixtures.forEach { (name, fixture) -> runFixture(name, fixture) }

        val get502 = fixtures.getValue("retry-get-502-then-200")
        assertEquals(2, get502.expected.requests)
        val post502 = fixtures.getValue("retry-post-without-idempotency-key-502")
        assertEquals(1, post502.expected.requests)
    }
}
