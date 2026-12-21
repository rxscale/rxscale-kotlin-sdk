package com.rxscale.patient.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pre-join screen judges the join token by its own `exp`, read on the device. It refuses a
 * token with less than 30 seconds left: connecting takes a few seconds, and the device clock may
 * be a little ahead of or behind the video server's. The margin is the same 30 seconds the SDK
 * uses to replace a booking token before it expires.
 */
class TokenExpiryTest {
    @Test
    fun tokenWithMoreThanThirtySecondsLeftStarts() {
        assertFalse(isTokenExpired(joinToken(NOW.plusSeconds(3600)), NOW))
        assertFalse("exactly 30 seconds left still starts", isTokenExpired(joinToken(NOW.plusSeconds(30)), NOW))
    }

    @Test
    fun tokenWithLessThanThirtySecondsLeftIsRefused() {
        assertTrue(isTokenExpired(joinToken(NOW.plusSeconds(29)), NOW))
        assertTrue(isTokenExpired(joinToken(NOW), NOW))
        assertTrue(isTokenExpired(joinToken(NOW.minusSeconds(3600)), NOW))
    }

    @Test
    fun tokenWithoutReadableExpiryIsLeftToTheServer() {
        assertFalse(isTokenExpired(joinToken(exp = null), NOW))
        assertFalse(isTokenExpired("opaque-token", NOW))
    }
}
