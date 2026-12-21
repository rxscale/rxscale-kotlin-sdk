package com.rxscale.patient.storefront

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.DateTimeException
import java.time.LocalDate
import java.time.Period

/** What is wrong with what the patient entered in one field. */
internal enum class FieldProblem {
    REQUIRED,
    EMAIL,
    CODE,

    /** The API refused the code: wrong, expired, used, or void after too many wrong ones. */
    CODE_REFUSED,
    NAME_TOO_SHORT,
    COUNTRY,
    DATE,
    TOO_YOUNG,
    OWN_ADDRESS,

    /** A required text the patient has not confirmed. */
    NOT_CONFIRMED,

    /** The API refused what the field holds. */
    NOT_ACCEPTED,
}

/** The fields of the delivery address, named as the API names them. */
internal const val FIRST_NAME: String = "first_name"
internal const val LAST_NAME: String = "last_name"
internal const val STREET: String = "street"
internal const val HOUSE_NUMBER: String = "house_number"
internal const val ZIP_CODE: String = "zip_code"
internal const val CITY: String = "city"
internal const val COUNTRY: String = "country"

/** The delivery address as the patient types it. */
internal data class AddressDraft(
    val firstName: String = "",
    val lastName: String = "",
    val street: String = "",
    val houseNumber: String = "",
    val zipCode: String = "",
    val city: String = "",
    val country: String = "DE",
) {
    operator fun get(field: String): String = when (field) {
        FIRST_NAME -> firstName
        LAST_NAME -> lastName
        STREET -> street
        HOUSE_NUMBER -> houseNumber
        ZIP_CODE -> zipCode
        CITY -> city
        COUNTRY -> country
        else -> error("no address field $field")
    }

    fun with(field: String, value: String): AddressDraft = when (field) {
        FIRST_NAME -> copy(firstName = value)
        LAST_NAME -> copy(lastName = value)
        STREET -> copy(street = value)
        HOUSE_NUMBER -> copy(houseNumber = value)
        ZIP_CODE -> copy(zipCode = value)
        CITY -> copy(city = value)
        COUNTRY -> copy(country = value)
        else -> error("no address field $field")
    }

    /** The address to send: every part trimmed, the country in capitals. */
    fun toAddress(): StorefrontAddress = StorefrontAddress(
        firstName = firstName.trim(),
        lastName = lastName.trim(),
        street = street.trim(),
        houseNumber = houseNumber.trim(),
        zipCode = zipCode.trim(),
        city = city.trim(),
        country = country.trim().uppercase(),
    )

    override fun toString(): String = "AddressDraft(<redacted>)"

    companion object {
        val FIELDS: List<String> = listOf(FIRST_NAME, LAST_NAME, STREET, HOUSE_NUMBER, ZIP_CODE, CITY, COUNTRY)
    }
}

private val QUESTION_TYPES_WITH_FILES = setOf("file", "signaturepad")

/**
 * Whether the questionnaire [model] has a file or a signature question anywhere: in a page, a
 * panel, a dynamic panel's template or a matrix column. The storefront takes no file answers, so
 * such a questionnaire cannot be answered.
 */
internal fun asksForFiles(model: JsonElement): Boolean = when (model) {
    is JsonObject -> listOf("type", "cellType").any { key ->
        (model[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.lowercase() in QUESTION_TYPES_WITH_FILES
    } || model.values.any(::asksForFiles)
    is JsonArray -> model.any(::asksForFiles)
    else -> false
}

private val EMAIL = Regex("^\\S+@\\S+\\.\\S+$")

/** An email address the patient typed: something before an `@`, and a dot after it. */
internal fun emailProblem(value: String): FieldProblem? = when {
    value.isBlank() -> FieldProblem.REQUIRED
    !EMAIL.matches(value.trim()) -> FieldProblem.EMAIL
    else -> null
}

/** The code from the email: exactly six digits. */
internal fun codeProblem(value: String): FieldProblem? {
    val code = value.trim()
    return if (code.length == 6 && code.all { it in '0'..'9' }) null else FieldProblem.CODE
}

private val ISO_DATE = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$")
private val GERMAN_DATE = Regex("^(\\d{1,2})\\.(\\d{1,2})\\.(\\d{4})$")

/** A date typed as `YYYY-MM-DD` or `DD.MM.YYYY`, as `YYYY-MM-DD`; `null` when it is no date. */
internal fun isoDate(value: String): String? {
    val text = value.trim()
    val (year, month, day) = ISO_DATE.matchEntire(text)?.destructured?.let { (y, m, d) -> Triple(y, m, d) }
        ?: GERMAN_DATE.matchEntire(text)?.destructured?.let { (d, m, y) -> Triple(y, m, d) }
        ?: return null
    return try {
        LocalDate.of(year.toInt(), month.toInt(), day.toInt()).toString()
    }
    catch (_: DateTimeException) {
        null
    }
}

/** The age from which the API takes a request with a date of birth. */
private const val MINIMUM_AGE_YEARS = 18

/**
 * A detail the storefront asks for: never blank; a date of birth a readable date, not in the
 * future, of a patient who is 18 on [today].
 */
internal fun profileProblem(field: StorefrontProfileField, value: String, today: LocalDate): FieldProblem? {
    if (value.isBlank()) {
        return FieldProblem.REQUIRED
    }
    if (field.type != DATE_OF_BIRTH) {
        return null
    }
    val born = isoDate(value)?.let(LocalDate::parse) ?: return FieldProblem.DATE
    return when {
        born.isAfter(today) -> FieldProblem.DATE
        Period.between(born, today).years < MINIMUM_AGE_YEARS -> FieldProblem.TOO_YOUNG
        else -> null
    }
}

/** The type of a profile field that holds a date of birth. */
internal const val DATE_OF_BIRTH: String = "date_of_birth"

/** The type of a profile field that holds a phone number. */
internal const val PHONE_NUMBER: String = "phone_number"

/** The value of a profile field as it is sent: trimmed, a date of birth as `YYYY-MM-DD`. */
internal fun profileValue(field: StorefrontProfileField, value: String): String =
    if (field.type == DATE_OF_BIRTH) isoDate(value) ?: value.trim() else value.trim()

/** The address's problems by field: names of at least 2 characters, every part, a two-letter country. */
internal fun addressProblems(address: AddressDraft): Map<String, FieldProblem> = buildMap {
    for (field in listOf(FIRST_NAME, LAST_NAME)) {
        val name = address[field].trim()
        when {
            name.isEmpty() -> put(field, FieldProblem.REQUIRED)
            name.codePointCount(0, name.length) < MINIMUM_NAME_LENGTH -> put(field, FieldProblem.NAME_TOO_SHORT)
        }
    }
    for (field in listOf(STREET, HOUSE_NUMBER, ZIP_CODE, CITY)) {
        if (address[field].isBlank()) {
            put(field, FieldProblem.REQUIRED)
        }
    }
    val country = address.country.trim()
    when {
        country.isEmpty() -> put(COUNTRY, FieldProblem.REQUIRED)
        country.length != 2 || !country.all { it in 'A'..'Z' || it in 'a'..'z' } -> put(COUNTRY, FieldProblem.COUNTRY)
    }
}

/**
 * The API takes names of at least this many characters, counted in code points as the server counts
 * them, white space around them not counted.
 */
private const val MINIMUM_NAME_LENGTH = 2

/**
 * The pharmacy's email address: an address, and not the patient's own mailbox, which is the same
 * address in any case and with or without a `+tag`.
 */
internal fun pharmacyEmailProblem(value: String, patientEmail: String): FieldProblem? =
    emailProblem(value) ?: FieldProblem.OWN_ADDRESS.takeIf { mailbox(value) == mailbox(patientEmail) }

private fun mailbox(email: String): String {
    val address = email.trim().lowercase()
    val at = address.indexOf('@')
    return if (at < 0) address else address.substring(0, at).substringBefore('+') + address.substring(at)
}
