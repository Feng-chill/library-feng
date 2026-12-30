// Copyright (c) 2026 Feng-chill
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.feng.atime

import java.time.*

/** Relevant public UsageEvents.Event constants. No platform dependency in the reducer. */
const val RESUME = 1
const val PAUSE = 2
const val ON = 15
const val OFF = 16
const val LOCK = 17
const val UNLOCK = 18
const val STOP = 23
const val DOWN = 26
const val BOOT = 27
val types = setOf(RESUME, PAUSE, STOP, ON, OFF, LOCK, UNLOCK, DOWN, BOOT)
data class Event(val t: Long, val kind: Int, val pkg: String = "", val cls: String = "")
data class Span(val begin: Long, val end: Long) {
    val ms get() = end - begin
}
fun LocalDate.start(zone: ZoneId) = atStartOfDay(zone).toInstant().toEpochMilli()
fun Long.day(zone: ZoneId) = Instant.ofEpochMilli(this).atZone(zone).toLocalDate()
data class Timeline(val device: List<Span>, val visible: Map<String,List<Span>>,
                    val foreground: Map<String,List<Span>>)

private fun List<Span>.merged(): List<Span> {
    val out = ArrayList<Span>()
    for (s in sortedBy { it.begin }) {
        val prev = out.lastOrNull()
        if (prev == null || s.begin > prev.end) out.add(s)
        else if (s.end > prev.end) out[out.lastIndex] = Span(prev.begin, s.end)
    }
    return out
}

// Process the previous day too. Clip to [from, until) only after reconstructing state.
fun reduce(events: Sequence<Event>, from: Long, until: Long): Timeline {
    data class Window(val pkg: String, val begin: Long, var paused: Long? = null)
    val open = mutableMapOf<Pair<String,String>,Window>()
    val front = mutableMapOf<String,MutableList<Span>>()
    val visible = mutableMapOf<String,MutableList<Span>>()
    val screen = mutableListOf<Span>()
    var lit: Long? = null
    var locked = false
    var shutdown: Long? = null
    fun close(w: Window, end: Long, stopped: Boolean = false) {
        val start = maxOf(from, w.begin)
        val foregroundEnd = w.paused ?: end
        if (foregroundEnd > start) front.getOrPut(w.pkg) { arrayListOf() }.add(Span(start, foregroundEnd))
        // A paused split-screen activity can still be visible until STOP. Without
        // confirmation, fall back to PAUSE instead of extending it to midnight.
        val visibleEnd = if (stopped) end else foregroundEnd
        val since = maxOf(start, lit ?: return)
        if (!locked && visibleEnd > since)
            visible.getOrPut(w.pkg) { arrayListOf() }.add(Span(since, visibleEnd))
    }
    fun clear(t: Long) {
        open.values.forEach { close(it, t) }
        open.clear()
    }
    fun screenOff(t: Long) {
        clear(t)
        lit?.let { if (t > maxOf(from,it)) screen.add(Span(maxOf(from,it),t)) }
        lit = null
    }
    for (ev in events) {
        if (ev.t >= until) break
        val t = ev.t
        when (ev.kind) {
            ON -> if (lit == null) lit = t
            OFF -> screenOff(t)
            DOWN -> { screenOff(t); locked = false; shutdown = t }
            BOOT -> {
                // Some ROMs report the first screen-on just before DEVICE_STARTUP.
                // Discard pre-restart windows, but retain a fresh boot display signal.
                val newDisplay = lit?.let { t-it <= 60_000 && it >= (shutdown ?: t-60_000) } == true
                if (!newDisplay) lit = null
                open.clear()
                locked = false
                shutdown = null
            }
            LOCK -> { clear(t); locked = true }
            UNLOCK -> {
                if (lit == null) lit = t
                if (locked) {
                    open.entries.removeAll { it.value.paused != null }
                    open.replaceAll { _, w -> Window(w.pkg,t) }
                }
                locked = false
            }
            RESUME, PAUSE, STOP -> {
                val key = ev.pkg to ev.cls
                val w = open[key]
                when (ev.kind) {
                    RESUME -> {
                        if (w != null) close(w,t)
                        open[key] = Window(ev.pkg,t)
                    }
                    PAUSE -> if (w != null && w.paused == null) w.paused = t
                    STOP -> {
                        if (w != null) close(w,t,true)
                        open.remove(key)
                    }
                }
            }
        }
    }
    screenOff(until)
    return Timeline(screen,visible.mapValues { it.value.merged() },front.mapValues { it.value.merged() })
}
