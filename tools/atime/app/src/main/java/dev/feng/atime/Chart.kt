// Copyright (c) 2026 Feng-chill
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.feng.atime

import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

fun duration(ms: Long): String {
    val sec = ms / 1000
    return "%02d:%02d:%02d".format(Locale.ROOT,sec/3600,sec/60%60,sec%60)
}

fun chartColumn(x: Float, width: Float, count: Int): Int =
    (x * count / width).toInt().coerceIn(0,count-1)

fun chartReading(end: LocalDate, bins: LongArray, recorded: BooleanArray, index: Int): Pair<String,String> {
    val label = if (bins.size == 24) {
        "%02d:00–%02d:00".format(Locale.ROOT,index,index+1)
    } else end.minusDays((bins.lastIndex-index).toLong()).toString()
    val value = if (recorded[index]) duration(bins[index]) else "--:--:--"
    return label to value
}

data class CalendarGrid(val month: YearMonth, val oldest: LocalDate, val today: LocalDate) {
    val firstColumn = month.atDay(1).dayOfWeek.value - 1
    val rows = (firstColumn + month.lengthOfMonth() + 6) / 7
    fun available(date: LocalDate) = date in oldest..today
    fun move(delta: Int) = month.plusMonths(delta.toLong()).coerceIn(YearMonth.from(oldest), YearMonth.from(today))
}
