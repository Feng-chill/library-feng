// Copyright (c) 2026 Feng-chill
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.feng.atime

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class TimelineTest {
    private fun process(vararg events: Event, from: Long=0, until: Long=1000) =
        reduce(events.asSequence(),from,until)
    private fun Timeline.time(pkg: String) = visible[pkg].orEmpty().sumOf { it.ms }

    @Test fun stoppedWithoutPause() {
        val result=process(Event(0,ON),Event(10,RESUME,"A"),Event(89,STOP,"A"),Event(990,OFF))
        assertEquals(79L,result.time("A"))
        assertEquals(990L,result.device.single().ms)
    }
    @Test fun splitScreenAndHiddenWindow() {
        val result=process(Event(0,ON),Event(10,RESUME,"A"),Event(20,RESUME,"B"),
            Event(30,PAUSE,"A"),Event(80,STOP,"A"),Event(100,OFF))
        assertEquals(70L,result.time("A"))
        assertEquals(80L,result.time("B"))
        assertEquals(20L,result.foreground.getValue("A").single().ms)
        assertEquals(100L,result.device.single().ms)
    }
    @Test fun overlappingActivitiesCountOnce() {
        val r=process(Event(1,ON),Event(10,RESUME,"A","x"),Event(20,RESUME,"A","y"),
            Event(25,STOP,"A","x"),Event(35,STOP,"A","y"))
        assertEquals(listOf(Span(10,35)),r.visible["A"])
    }
    @Test fun excludesKeyguardAndOffScreen() {
        val r=process(Event(1,ON),Event(2,LOCK),Event(3,RESUME,"A"),Event(11,UNLOCK),
            Event(20,LOCK),Event(22,OFF),Event(52,ON),Event(59,UNLOCK),Event(90,OFF))
        assertEquals(9L,r.time("A"))
        assertEquals(59L,r.device.sumOf { it.ms })
    }
    @Test fun missingStopFallsBackToPause() {
        val r=process(Event(0,ON),Event(1,RESUME,"A"),Event(8,PAUSE,"A"),Event(9,RESUME,"B"))
        assertEquals(7L,r.time("A"))
        assertEquals(991L,r.time("B"))
    }
    @Test fun shutdownClosesWindowsAndBootPreservesFreshDisplay() {
        val r=process(Event(0,ON),Event(10,RESUME,"A"),Event(20,DOWN),Event(25,ON),
            Event(26,BOOT),Event(30,RESUME,"B"),Event(90,OFF))
        assertEquals(10L,r.time("A"))
        assertEquals(60L,r.time("B"))
        assertEquals(85L,r.device.sumOf { it.ms })
    }
    @Test fun clipsMidnightAndDeduplicates() {
        val r=process(Event(0,ON),Event(10,RESUME,"A"),Event(10,RESUME,"A"),
            Event(60,STOP,"A"),Event(90,OFF),from=50,until=80)
        assertEquals(10L,r.time("A"))
        assertEquals(30L,r.device.single().ms)
    }
    @Test fun daylightSavingBoundaries() {
        val z=ZoneId.of("America/New_York")
        for ((date,hours) in listOf("2026-03-08" to 23L,"2026-11-01" to 25L)) {
            val d=LocalDate.parse(date)
            assertEquals(hours*3600000,d.plusDays(1).start(z)-d.start(z))
        }
    }
}
