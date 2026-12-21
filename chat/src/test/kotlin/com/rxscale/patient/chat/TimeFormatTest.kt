package com.rxscale.patient.chat

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** A message's time in the locale's format, in 24 hours or 12 as the device is set. */
@RunWith(RobolectricTestRunner::class)
class TimeFormatTest {
    private val morning = LocalTime.of(9, 1)
    private val evening = LocalTime.of(21, 5)

    @Test
    fun whenTheSettingAgreesWithTheLocaleTheLocalesOwnFormat() {
        for (locale in listOf(Locale.US, Locale.GERMANY)) {
            val own = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
            val twentyFour = locale == Locale.GERMANY
            assertEquals(own.format(evening), timeFormatter(locale, twentyFour).format(evening))
        }
    }

    @Test
    fun otherwiseTheLocalesPatternForTheOtherClock() {
        assertEquals("09:01", timeFormatter(Locale.US, twentyFourHours = true).format(morning))
        assertEquals("21:05", timeFormatter(Locale.US, twentyFourHours = true).format(evening))
        val twelve = timeFormatter(Locale.GERMANY, twentyFourHours = false).format(evening)
        assertEquals(twelve, true, twelve.startsWith("9:05"))
    }
}
