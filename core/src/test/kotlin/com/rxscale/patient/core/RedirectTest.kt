package com.rxscale.patient.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RedirectTest {
    @Test
    fun doesNotFollowRedirects() {
        val fixtures = loadFixtures("core").filterKeys { "redirect" in it }
        assertEquals(
            setOf("error-307-redirect-not-followed", "token-redirect-to-other-host-not-followed"),
            fixtures.keys,
        )
        fixtures.forEach { (name, fixture) -> runFixture(name, fixture) }

        val okHttp = RxHttpClient.defaultOkHttp()
        assertFalse("a redirect would carry the booking token to its target", okHttp.followRedirects)
        assertFalse("an https to http redirect would send the token in cleartext", okHttp.followSslRedirects)
    }
}
