package com.lamboorg.calendar

import com.lamboorg.calendar.proton.ProtonCalendarService
import com.lamboorg.calendar.update.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtonFormatTest {
    @Test fun triggers() {
        assertEquals(15, ProtonCalendarService.parseTrigger("-PT15M"))
        assertEquals(1440, ProtonCalendarService.parseTrigger("-P1D"))
        assertEquals(-540, ProtonCalendarService.parseTrigger("PT9H"))
        assertEquals(0, ProtonCalendarService.parseTrigger("PT0S"))
        assertEquals(10080 + 90, ProtonCalendarService.parseTrigger("-P1WT1H30M"))
        for (m in listOf(0, 5, 15, 60, 90, 1440, 900, -540, 10080)) {
            assertEquals(m, ProtonCalendarService.parseTrigger(ProtonCalendarService.formatTrigger(m)))
        }
    }

    @Test fun versions() {
        assertTrue(Updater.isNewer("0.2.0", "0.1.9"))
        assertTrue(Updater.isNewer("0.1.10", "0.1.9"))
        assertFalse(Updater.isNewer("0.1.0", "0.1.0"))
        assertFalse(Updater.isNewer("0.1.0", "0.1.1-debug"))
    }
}
