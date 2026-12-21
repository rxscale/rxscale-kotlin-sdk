package com.rxscale.patient.core

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadersTest {
    @Test
    fun sendsSdkVersionHeaders() = runTest {
        assertTrue("SDK_VERSION is a semantic version", Regex("""\d+\.\d+\.\d+""").matches(BuildConfig.SDK_VERSION))
        assertEquals(BuildConfig.SDK_VERSION, RxScale.sdkVersion)
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(200).body("{}").build())
            server.start()
            val info = FakeClientInfo(appId = "com.example.clinic", appVersion = "3.2.1", osVersion = "14", languageTag = "de-DE")
            testClient(server, info = info).send(RxRequest("GET", "/v1/patient/sdk-config"))

            val request = server.takeRequest()
            val version = BuildConfig.SDK_VERSION
            assertEquals("android/$version", request.headers["X-RxScale-SDK"])
            assertEquals("RxScaleSDK/$version (android 14; com.example.clinic/3.2.1)", request.headers["User-Agent"])
            assertEquals("de-DE", request.headers["Accept-Language"])
            assertEquals("application/json", request.headers["Accept"])
            assertEquals("/v1/patient/sdk-config", request.url.encodedPath)
        }
    }

    @Test
    fun keepsTheUserAgentAscii() {
        val info = FakeClientInfo(appId = "com.example.app", appVersion = "2.0 β\n", osVersion = "15")
        assertEquals("RxScaleSDK/9.8.7 (android 15; com.example.app/2.0 ??)", userAgent("9.8.7", info))
        assertEquals("android/9.8.7", sdkHeader("9.8.7"))
    }

    @Test
    fun sdkHeadersWinOverRequestHeaders() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(204).build())
            server.start()
            testClient(server).send(RxRequest("GET", "/v1/x", headers = mapOf("User-Agent" to "other", "X-Extra" to "1")))
            val request = server.takeRequest()
            assertTrue(request.headers["User-Agent"]!!.startsWith("RxScaleSDK/"))
            assertEquals("1", request.headers["X-Extra"])
        }
    }
}
