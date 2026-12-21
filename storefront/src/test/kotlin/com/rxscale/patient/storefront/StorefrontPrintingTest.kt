package com.rxscale.patient.storefront

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The text forms of what the patient entered and of the credentials leave them out. */
class StorefrontPrintingTest {
    private val secrets = listOf(
        PATIENT_EMAIL, "pharmacy@example.org", "Example", "Patient", "street-placeholder", "city-placeholder", "00000",
        "verification-token-0001", "tracking-token-0001", "payments.example.com", "height_cm", "Example Insurance",
        "Example Medicine", "One tablet", "about_you",
    )

    private fun assertRedacted(text: String) {
        secrets.forEach { assertFalse("\"$it\" in $text", it in text) }
        assertTrue(text, "<redacted>" in text)
    }

    @Test
    fun theModelsPrintNothingThePatientEnteredAndNoCredential() {
        val address = StorefrontAddress("Example", "Patient", "street-placeholder", "1", "00000", "city-placeholder", "DE")
        val line = StorefrontLine("Example Medicine A", 20, "g", dosage = "One tablet in the morning", singleDose = "1 tablet", dailyDose = "1 tablet")
        assertRedacted(address.toString())
        assertRedacted(line.toString())
        assertRedacted(
            StorefrontRequest(
                verificationToken = "verification-token-0001",
                questionnaireAnswers = buildJsonObject { put("height_cm", 172) },
                pharmacyEmail = "pharmacy@example.org",
                deliveryAddress = address,
                lines = listOf(line),
                profileFields = mapOf("insurance_company" to "Example Insurance"),
            ).toString(),
        )
        assertRedacted(SubmittedRequest("https://payments.example.com/checkout/0001", "tracking-token-0001").toString())
        assertRedacted(StorefrontDestination("pharmacy@example.org", canChange = true).toString())
        assertRedacted(StorefrontRequestStatus(StorefrontStatus.SIGNED, Instant.EPOCH, StorefrontDestination("pharmacy@example.org", true)).toString())
        assertRedacted(StorefrontQuestionnaire(QUESTIONNAIRE_MODEL, theme = null).toString())
    }

    @Test
    fun theFlowsStatePrintsNothingThePatientEntered() {
        val address = AddressDraft("Example", "Patient", "street-placeholder", "1", "00000", "city-placeholder", "DE")
        val state = StorefrontState(
            step = StorefrontStep.REVIEW,
            email = PATIENT_EMAIL,
            verifiedEmail = PATIENT_EMAIL,
            profile = mapOf("insurance_company" to "Example Insurance"),
            address = address,
            pharmacyEmail = "pharmacy@example.org",
        )
        secrets.forEach { assertFalse("\"$it\" in $state", it in state.toString()) }
        assertRedacted(address.toString())
    }
}
