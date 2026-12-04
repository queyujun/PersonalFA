package com.yingjing.pfa.ui.screens.sentiment

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class FearFormatTest {

    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    @Test
    fun `long span pads two digit year`() {
        // 2001-09 曾显示为 1/09（年份未补零）
        assertEquals("01/09", FearFormat.axisDay(day(2001, 9, 15), 1_827))
        assertEquals("09/01", FearFormat.axisDay(day(2009, 1, 15), 1_827))
        assertEquals("26/12", FearFormat.axisDay(day(2026, 12, 3), 1_827))
        assertEquals("00/01", FearFormat.axisDay(day(2000, 1, 2), 5_000))
    }

    @Test
    fun `short span pads month and day`() {
        assertEquals("03/05", FearFormat.axisDay(day(2026, 3, 5), 366))
        assertEquals("12/31", FearFormat.axisDay(day(2026, 12, 31), 92))
    }

    @Test
    fun `day format stays yyyy mm dd`() {
        assertEquals("2001-09-15", FearFormat.day(day(2001, 9, 15)))
    }
}
