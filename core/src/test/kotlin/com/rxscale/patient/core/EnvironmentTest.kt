package com.rxscale.patient.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class EnvironmentTest {
    @Test
    fun productionIsTheRxScaleApi() {
        assertEquals("https://api.rxscale.com", RxEnvironment.Production.baseUrl)
        assertEquals(RxEnvironment.Production, RxScaleConfiguration().environment)
    }

    @Test
    fun customTakesAnHttpUrlWithoutTrailingSlash() {
        assertEquals("http://localhost:8080", RxEnvironment.custom("http://localhost:8080/").baseUrl)
        assertEquals("https://api.example.com/base", RxEnvironment.custom("https://api.example.com/base/").baseUrl)
        assertThrows(IllegalArgumentException::class.java) { RxEnvironment.custom("ftp://example.com") }
    }
}
