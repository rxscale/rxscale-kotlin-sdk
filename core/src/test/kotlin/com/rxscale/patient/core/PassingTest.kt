package com.rxscale.patient.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PassingTest {
    @Test
    fun theConnectionATimeoutTooManyRequestsAndTheServersOwnFailurePass() {
        for (error in listOf(RxError.Network(IOException("offline")), RxError.Timeout(), RxError.RateLimited(null), RxError.Server(500), RxError.Server(503))) {
            assertTrue("$error", error.isPassing)
        }
    }

    @Test
    fun theApisFixedBadRequestPassesAndNoOtherRefusal() {
        assertTrue(RxError.Validation(emptyMap(), listOf("Bad request")).isPassing)
        assertFalse(RxError.Validation(emptyMap(), listOf("Bad request", "Other")).isPassing)
        assertFalse(RxError.Validation(mapOf("field" to listOf("Bad request")), listOf("Bad request")).isPassing)
        assertFalse(RxError.Validation(emptyMap(), listOf("Invalid or expired code")).isPassing)
    }

    @Test
    fun anAnswerTheSdkCannotReadAndEveryOtherErrorDoNotPass() {
        for (error in listOf(RxError.Server(200), RxError.Server(201), RxError.NotFound(), RxError.FeatureUnavailable("storefront"))) {
            assertFalse("$error", error.isPassing)
        }
    }
}
