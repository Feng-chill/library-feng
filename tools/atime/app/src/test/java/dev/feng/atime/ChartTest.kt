// Copyright (c) 2026 Feng-chill
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.feng.atime

import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Test

class ChartTest {
    private val end = LocalDate.of(2027,1,2)

    @Test fun hourlyDetailsUseMillisecondsNotRoundedBlocks() {
        val bins = LongArray(24)
        val recorded = BooleanArray(24) { true }
        bins[0] = 1_227_999
        bins[23] = 3_600_000
        assertEquals("00:00–01:00" to "00:20:27",chartReading(end,bins,recorded,0))
        assertEquals("23:00–24:00" to "01:00:00",chartReading(end,bins,recorded,23))
    }

    @Test fun dayLabelsCrossMonthAndYear() {
        for (n in listOf(7,30)) {
            val bins = LongArray(n) { 3_723_001 }
            val recorded = BooleanArray(n) { true }
            val first = if (n==7) "2026-12-27" else "2026-12-04"
            assertEquals(first to "01:02:03",chartReading(end,bins,recorded,0))
            assertEquals("2027-01-02" to "01:02:03",chartReading(end,bins,recorded,n-1))
        }
    }

    @Test fun missingIsDistinctFromZero() {
        val bins = LongArray(7)
        val recorded = BooleanArray(7) { it>0 }
        assertEquals("--:--:--",chartReading(end,bins,recorded,0).second)
        assertEquals("00:00:00",chartReading(end,bins,recorded,1).second)
    }

    @Test fun touchIncludesFullColumnAndClampsAtEdges() {
        for (n in listOf(7,24,30)) {
            val width = 313f
            for (i in 0 until n) {
                assertEquals(i,chartColumn((i+.1f)*width/n,width,n))
                assertEquals(i,chartColumn((i+.99f)*width/n,width,n))
            }
            assertEquals(0,chartColumn(-1f,width,n))
            assertEquals(n-1,chartColumn(width,width,n))
        }
    }

    @Test fun monthBoundariesAndLeapYear() {
        val grid = CalendarGrid(YearMonth.of(2024,2),LocalDate.of(2023,12,4),LocalDate.of(2024,3,5))
        assertEquals(3,grid.firstColumn)
        assertEquals(5,grid.rows)
        assertTrue(grid.available(LocalDate.of(2024,2,29)))
        assertFalse(grid.available(grid.oldest.minusDays(1)))
        assertFalse(grid.available(grid.today.plusDays(1)))
        assertEquals(YearMonth.of(2023,12),grid.move(-12))
        assertEquals(YearMonth.of(2024,3),grid.move(1))
        assertEquals(YearMonth.of(2024,3),grid.move(12))
        assertEquals(6,grid.copy(month=YearMonth.of(2024,12)).rows)
    }
}
