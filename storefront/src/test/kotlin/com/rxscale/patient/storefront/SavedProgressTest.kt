package com.rxscale.patient.storefront

import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.time.Duration.Companion.milliseconds

/** What the storefront keeps across the death of the app's process, as the saved state holds it. */
@RunWith(RobolectricTestRunner::class)
class SavedProgressTest {
    @Test
    fun theStepTheAddressAndTheCodeRequestComeBackAsSaved() {
        for (progress in listOf(
            SavedProgress(StorefrontStep.CODE, "patient@example.com", 12_345_678.milliseconds),
            SavedProgress(StorefrontStep.EMAIL, "patient@example.com", null),
        )) {
            assertEquals(progress, progress.toBundle().toSavedProgress())
        }
    }

    @Test
    fun anEmptyOrUnreadableBundleRestoresNothing() {
        assertNull("nothing saved", Bundle().toSavedProgress())
        val unknownStep = SavedProgress(StorefrontStep.CODE, "patient@example.com", null).toBundle().apply { putString("step", "NO_SUCH_STEP") }
        assertNull("a step this version does not know", unknownStep.toSavedProgress())
    }
}
