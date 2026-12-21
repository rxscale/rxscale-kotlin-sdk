package com.rxscale.patient.scheduling

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class IntentKeysTest {
    private fun keys(): IntentKeys {
        var next = 0
        return IntentKeys { "key-${next++}" }
    }

    @Test
    fun remembersTheSixteenNewestIntents() {
        val keys = keys()
        val first = (0 until 17).map { keys.key("intent-$it") }
        assertEquals("the 16 newest keep their keys", first.drop(1), (1 until 17).map { keys.key("intent-$it") })
        assertNotEquals("the oldest was forgotten", first[0], keys.key("intent-0"))
    }

    @Test
    fun finishingAnOlderKeyKeepsTheCurrentOne() {
        val keys = keys()
        val current = keys.key("intent")
        keys.finish("intent", "an-older-key")
        assertEquals(current, keys.key("intent"))
        keys.finish("intent", current)
        assertNotEquals(current, keys.key("intent"))
    }
}
