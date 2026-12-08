package com.jrb.utils

import java.time.DateTimeException
import java.time.LocalDate

// Rules for the profile data: phone (E.164), birth date (ISO yyyy-MM-dd) and gender. All three are optional.
object ProfilePolicy {

    val GENDERS = setOf("MALE", "FEMALE", "OTHER", "PREFER_NOT_TO_SAY")

    private val phoneRegex = Regex("^\\+[1-9][0-9]{6,14}$")
    private val phoneSeparators = Regex("[\\s().-]")

    // Blank text means "not provided"
    fun normalizeText(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }

    fun normalizePhone(phone: String?): String? = normalizeText(phone?.replace(phoneSeparators, ""))

    fun normalizeGender(gender: String?): String? = normalizeText(gender)?.uppercase()

    fun isValidBirthDate(value: String): Boolean = try {
        val date = LocalDate.parse(value)
        date.year >= Constants.Validation.BIRTH_DATE_MIN_YEAR && !date.isAfter(LocalDate.now())
    } catch (e: DateTimeException) {
        false
    }

    fun isValidPhone(normalizedPhone: String): Boolean = phoneRegex.matches(normalizedPhone)

    fun requireValidPhone(normalizedPhone: String?) {
        if (normalizedPhone != null && !isValidPhone(normalizedPhone)) {
            rejectBadRequest(Constants.Messages.INVALID_PHONE)
        }
    }

    fun requireValidBirthDate(birthDate: String?) {
        if (birthDate != null && !isValidBirthDate(birthDate)) rejectBadRequest(Constants.Messages.INVALID_BIRTH_DATE)
    }

    fun requireValidProfile(name: String, phone: String?, birthDate: String?, gender: String?) {
        RequestValidation.requireValidPersonName(name, Constants.Validation.USER_NAME_MAX_LENGTH, Constants.Messages.INVALID_NAME)
        requireValidPhone(phone)
        requireValidBirthDate(birthDate)
        if (gender != null && gender !in GENDERS) rejectBadRequest(Constants.Messages.INVALID_GENDER)
    }
}
