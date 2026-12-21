package com.rxscale.patient.core

import org.junit.Assert.assertEquals
import org.junit.Test

class FixturesTest {
    private val fixtures = loadFixtures("core")

    @Test
    fun everyFixtureHasAKindThatATestRuns() {
        // ErrorMappingTest, RetryTest and TokenTest each run one kind; any other kind would run nowhere.
        val unknown = fixtures.filterValues { it.kind !in setOf("error", "retry", "token") }
        assertEquals("fixtures whose kind no test runs", emptyMap<String, String>(), unknown.mapValues { it.value.kind })
    }

    @Test
    fun everyRetryAndTokenFixturePinsItsBackoff() {
        // Without `backoff` a fixture would not notice a wait the SDK must not make, or a missing one.
        val unpinned = fixtures.filterValues { it.kind in setOf("retry", "token") && it.expected.backoff == null }
        assertEquals("retry and token fixtures without expected.backoff", emptySet<String>(), unpinned.keys)
    }
}
