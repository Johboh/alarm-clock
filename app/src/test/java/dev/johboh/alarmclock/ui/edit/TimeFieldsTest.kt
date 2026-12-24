package dev.johboh.alarmclock.ui.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeFieldsTest {
    private val hours = 0..23
    private val hours12 = 1..12
    private val minutes = 0..59

    @Test
    fun `only a number of the clock can be typed`() {
        for (text in listOf("", "0", "9", "09", "23")) assertTrue(text, canType(text, hours))
        for (text in listOf("24", "123", "-1", "a", "1.", "٣")) assertFalse(text, canType(text, hours))
        assertTrue(canType("0", hours12))
        assertTrue(canType("12", hours12))
        assertFalse(canType("00", hours12))
        assertFalse(canType("13", hours12))
        assertTrue(canType("59", minutes))
        assertFalse(canType("60", minutes))
    }

    @Test
    fun `it goes on when nothing can follow`() {
        for (text in listOf("3", "9", "00", "07", "23")) assertTrue(text, isFull(text, hours))
        for (text in listOf("", "0", "1", "2")) assertFalse(text, isFull(text, hours))
        assertTrue(isFull("2", hours12))
        assertFalse(isFull("1", hours12))
        assertTrue(isFull("6", minutes))
        assertFalse(isFull("5", minutes))
    }

    @Test
    fun `every hour survives the 12-hour clock`() {
        for (hour in hours) assertEquals(hour, to24Hour(to12Hour(hour), pm = hour >= 12))
        assertEquals(12, to12Hour(0))
        assertEquals(12, to12Hour(12))
        assertEquals(1, to12Hour(13))
        assertEquals(0, to24Hour(12, pm = false))
        assertEquals(12, to24Hour(12, pm = true))
    }
}
