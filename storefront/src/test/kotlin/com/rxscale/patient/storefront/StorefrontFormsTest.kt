package com.rxscale.patient.storefront

import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.format.DateTimeFormatter

private fun model(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

class FileQuestionsTest {
    @Test
    fun aQuestionnaireWithoutFileOrSignatureQuestionsCanBeAnswered() {
        val plain = model(
            """{"pages":[{"name":"p1","elements":[
              {"type":"text","name":"height_cm"},
              {"type":"radiogroup","name":"kind","choices":[{"value":"file","text":"A file"},"signaturepad"]},
              {"type":"html","name":"note","html":"<p>type: file</p>"}
            ]}]}""",
        )
        assertFalse(asksForFiles(plain))
    }

    @Test
    fun aFileOrSignatureQuestionAnywhereIsFound() {
        for (json in listOf(
            """{"pages":[{"elements":[{"type":"file","name":"photo"}]}]}""",
            """{"pages":[{"elements":[{"type":"signaturepad","name":"signature"}]}]}""",
            """{"pages":[{"elements":[{"type":"panel","name":"p","elements":[{"type":"File","name":"photo"}]}]}]}""",
            """{"pages":[{"elements":[{"type":"paneldynamic","name":"d","templateElements":[{"type":"signaturepad","name":"s"}]}]}]}""",
            """{"pages":[{"elements":[{"type":"matrixdynamic","name":"m","columns":[{"name":"c","cellType":"file"}]}]}]}""",
            """{"elements":[{"type":"file","name":"photo"}]}""",
        )) {
            assertTrue(json, asksForFiles(model(json)))
        }
    }
}

class StorefrontFormsTest {
    private val today = TODAY

    @Test
    fun anEmailAddressNeedsSomethingAroundAnAtAndADot() {
        assertEquals(FieldProblem.REQUIRED, emailProblem("  "))
        for (bad in listOf("patient", "patient@example", "@example.com", "the patient@example.com", "patient@", "patient.example.com")) {
            assertEquals(bad, FieldProblem.EMAIL, emailProblem(bad))
        }
        for (good in listOf("patient@example.com", " patient@example.com ", "patient+shop@mail.example.org")) {
            assertNull(good, emailProblem(good))
        }
    }

    @Test
    fun aCodeIsExactlySixDigits() {
        for (bad in listOf("", "12345", "1234567", "12 3456", "abcdef", "１２３４５６")) {
            assertEquals(bad, FieldProblem.CODE, codeProblem(bad))
        }
        assertNull(codeProblem("042137"))
        assertNull("spaces around it are not counted", codeProblem(" 042137 "))
    }

    @Test
    fun aDateOfBirthIsReadInIsoOrGermanFormAndSentInIso() {
        val date = today.minusYears(18)
        assertEquals(date.toString(), isoDate(date.toString()))
        assertEquals(date.toString(), isoDate(date.inGermanForm()))
        assertEquals(date.toString(), isoDate(" ${date.inGermanForm()} "))
        val early = date.withMonth(4).withDayOfMonth(3)
        assertEquals("a day and a month of one digit", early.toString(), isoDate("${early.dayOfMonth}.${early.monthValue}.${early.year}"))
        // Every day of a year reads back as itself, in both forms.
        generateSequence(date.withDayOfYear(1)) { it.plusDays(1) }.takeWhile { it.year == date.year }.forEach { day ->
            assertEquals(day.toString(), isoDate(day.inGermanForm()))
            assertEquals(day.toString(), isoDate(day.toString()))
        }
        val year = date.year
        val bad = listOf(
            "$year-02-30",
            "30.02.$year",
            date.inGermanForm().replace('.', '/'),
            "$year",
            date.format(DateTimeFormatter.ofPattern("dd.MM.yy")),
            "tomorrow",
            "$year-${date.monthValue}-${date.dayOfMonth}",
        )
        for (text in bad) {
            assertNull(text, isoDate(text))
        }
    }

    @Test
    fun aDetailIsSentTrimmedAndADateOfBirthInIso() {
        val date = today.minusYears(18)
        assertEquals(date.toString(), profileValue(DATE_OF_BIRTH_FIELD, " ${date.inGermanForm()} "))
        assertEquals(date.toString(), profileValue(DATE_OF_BIRTH_FIELD, date.toString()))
        assertEquals("Example Insurance", profileValue(INSURANCE_FIELD, " Example Insurance "))
        val slashed = date.inGermanForm().replace('.', '/')
        assertEquals("a date only the server can judge is sent as typed", slashed, profileValue(DATE_OF_BIRTH_FIELD, " $slashed "))
    }

    @Test
    fun aDateOfBirthMustBeReadableAndEighteenYearsBack() {
        val dateOfBirth = DATE_OF_BIRTH_FIELD
        val eighteen = today.minusYears(18)
        assertEquals(FieldProblem.REQUIRED, profileProblem(dateOfBirth, " ", today))
        assertEquals(FieldProblem.DATE, profileProblem(dateOfBirth, eighteen.inGermanForm().replace('.', '/'), today))
        assertEquals("a day still to come", FieldProblem.DATE, profileProblem(dateOfBirth, today.plusDays(1).toString(), today))
        assertEquals("one day short of 18", FieldProblem.TOO_YOUNG, profileProblem(dateOfBirth, eighteen.plusDays(1).toString(), today))
        assertNull("18 today", profileProblem(dateOfBirth, eighteen.toString(), today))
        assertNull(profileProblem(dateOfBirth, eighteen.inGermanForm(), today))
    }

    @Test
    fun otherDetailsMustNotBeBlank() {
        val text = StorefrontProfileField("insurance_company", "Health insurance", "string")
        assertEquals(FieldProblem.REQUIRED, profileProblem(text, "", today))
        assertNull(profileProblem(text, "Example Insurance", today))
        val unknown = StorefrontProfileField("favourite_colour", "Favourite colour", "colour")
        assertNull("a type this SDK does not know is text", profileProblem(unknown, "blue", today))
    }

    @Test
    fun theAddressNeedsTwoCharactersOfEachNameEveryPartAndATwoLetterCountry() {
        val good = AddressDraft("Example", "Patient", "street-placeholder", "1", "00000", "city-placeholder", "de")
        assertEquals(emptyMap<String, FieldProblem>(), addressProblems(good))
        val bad = AddressDraft(" J ", "", "  ", "", "", "", "DEU")
        assertEquals(
            mapOf(
                FIRST_NAME to FieldProblem.NAME_TOO_SHORT,
                LAST_NAME to FieldProblem.REQUIRED,
                STREET to FieldProblem.REQUIRED,
                HOUSE_NUMBER to FieldProblem.REQUIRED,
                ZIP_CODE to FieldProblem.REQUIRED,
                CITY to FieldProblem.REQUIRED,
                COUNTRY to FieldProblem.COUNTRY,
            ),
            addressProblems(bad),
        )
        assertEquals(FieldProblem.COUNTRY, addressProblems(good.copy(country = "D1"))[COUNTRY])
        assertEquals(
            "sent trimmed, the country in capitals",
            StorefrontAddress("Example", "Patient", "street-placeholder", "1", "00000", "city-placeholder", "DE"),
            AddressDraft(" Example ", "Patient ", " street-placeholder", "1", "00000", "city-placeholder ", " de").toAddress(),
        )
    }

    @Test
    fun thePostcodeTakesLettersTooBecauseTheCountryIsNotAlwaysGermany() {
        assertEquals(KeyboardType.Ascii, addressKeyboard(ZIP_CODE).keyboardType)
        assertEquals(KeyboardCapitalization.Characters, addressKeyboard(ZIP_CODE).capitalization)
        assertEquals(KeyboardCapitalization.Characters, addressKeyboard(COUNTRY).capitalization)
        assertEquals(KeyboardCapitalization.Words, addressKeyboard(CITY).capitalization)
    }

    @Test
    fun aNameIsCountedInCodePointsAsTheServerCountsThem() {
        val good = AddressDraft("Example", "Patient", "street-placeholder", "1", "00000", "city-placeholder", "DE")
        // One code point outside the Basic Multilingual Plane: two UTF-16 units, one character.
        assertEquals(FieldProblem.NAME_TOO_SHORT, addressProblems(good.copy(firstName = "\uD835\uDD38"))[FIRST_NAME])
        // A letter and a combining accent: one character on screen, two code points.
        assertNull(addressProblems(good.copy(lastName = "e\u0301"))[LAST_NAME])
        assertNull(addressProblems(good.copy(firstName = "\uD835\uDD38\uD835\uDD39"))[FIRST_NAME])
    }

    @Test
    fun thePharmacyAddressMustBeAnAddressAndNotThePatientsOwnMailbox() {
        assertEquals(FieldProblem.REQUIRED, pharmacyEmailProblem("", "patient@example.com"))
        assertEquals(FieldProblem.EMAIL, pharmacyEmailProblem("pharmacy", "patient@example.com"))
        for (own in listOf("patient@example.com", " Patient@Example.com ", "patient+pharmacy@example.com")) {
            assertEquals(own, FieldProblem.OWN_ADDRESS, pharmacyEmailProblem(own, "patient@example.com"))
        }
        assertNull("a look-alike is another mailbox", pharmacyEmailProblem("patient1@example.com", "patient@example.com"))
        assertNull(pharmacyEmailProblem("pharmacy@example.org", "patient@example.com"))
    }
}
