package com.tape.desk.engine

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Where in the trading day a moment falls, in New York time. */
enum class Phase(val label: String, val note: String) {
    CLOSED("Closed", "No session"),
    PRE("Pre-market", "4:00–9:30 · thin prints, levels forming"),
    OPENING_DRIVE("Opening drive", "9:30–10:30 · highest volume, cleanest moves"),
    MORNING("Morning", "10:30–11:30 · trends extend or fail"),
    LUNCH("Lunch", "11:30–13:30 · low volume, chop"),
    AFTERNOON("Afternoon", "13:30–15:00 · second trend window"),
    POWER_HOUR("Power hour", "15:00–16:00 · closing flows, no new risk late"),
    POST("After hours", "16:00–20:00 · thin prints")
}

/**
 * The US session clock. Every boundary is derived from the America/New_York
 * zone rules, so DST switches stay correct. Holidays and early closes are not
 * modeled: a holiday simply has no bars, an early close ends the session at
 * the last bar that printed.
 */
object Sessions {
    val NY: ZoneId = ZoneId.of("America/New_York")

    val PRE_OPEN: LocalTime = LocalTime.of(4, 0)
    val OPEN: LocalTime = LocalTime.of(9, 30)
    val CLOSE: LocalTime = LocalTime.of(16, 0)
    val POST_CLOSE: LocalTime = LocalTime.of(20, 0)

    fun dateOf(ts: Long): LocalDate = Instant.ofEpochSecond(ts).atZone(NY).toLocalDate()
    fun timeOf(ts: Long): LocalTime = Instant.ofEpochSecond(ts).atZone(NY).toLocalTime()
    fun at(date: LocalDate, time: LocalTime): Long = date.atTime(time).atZone(NY).toEpochSecond()

    fun preStart(date: LocalDate): Long = at(date, PRE_OPEN)
    fun regularStart(date: LocalDate): Long = at(date, OPEN)
    fun regularEnd(date: LocalDate): Long = at(date, CLOSE)
    fun postEnd(date: LocalDate): Long = at(date, POST_CLOSE)

    fun isWeekend(date: LocalDate): Boolean =
        date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY

    fun isRegular(ts: Long): Boolean {
        val d = dateOf(ts)
        return !isWeekend(d) && ts >= regularStart(d) && ts < regularEnd(d)
    }

    fun isPre(ts: Long): Boolean {
        val d = dateOf(ts)
        return !isWeekend(d) && ts >= preStart(d) && ts < regularStart(d)
    }

    /** Whole minutes from 9:30 to [ts] on [ts]'s own date; negative before the open. */
    fun minutesSinceOpen(ts: Long): Int = Math.floorDiv(ts - regularStart(dateOf(ts)), 60L).toInt()

    fun phase(ts: Long): Phase {
        val d = dateOf(ts)
        if (isWeekend(d)) return Phase.CLOSED
        val t = timeOf(ts)
        return when {
            t.isBefore(PRE_OPEN) -> Phase.CLOSED
            t.isBefore(OPEN) -> Phase.PRE
            t.isBefore(LocalTime.of(10, 30)) -> Phase.OPENING_DRIVE
            t.isBefore(LocalTime.of(11, 30)) -> Phase.MORNING
            t.isBefore(LocalTime.of(13, 30)) -> Phase.LUNCH
            t.isBefore(LocalTime.of(15, 0)) -> Phase.AFTERNOON
            t.isBefore(CLOSE) -> Phase.POWER_HOUR
            t.isBefore(POST_CLOSE) -> Phase.POST
            else -> Phase.CLOSED
        }
    }

    /** Groups bars by their New York calendar date, in date order. */
    fun splitByDate(bars: List<Bar>): List<Pair<LocalDate, List<Bar>>> {
        if (bars.isEmpty()) return emptyList()
        val out = ArrayList<Pair<LocalDate, MutableList<Bar>>>()
        var current: LocalDate? = null
        var bucket: MutableList<Bar> = ArrayList()
        for (b in bars) {
            val d = dateOf(b.ts)
            if (d != current) {
                current = d
                bucket = ArrayList()
                out.add(d to bucket)
            }
            bucket.add(b)
        }
        return out.map { (d, list) -> d to list.toList() }
    }

    /** One day's bars cut into pre-market, regular and after-hours prints. */
    data class DayBars(val date: LocalDate, val pre: List<Bar>, val regular: List<Bar>, val post: List<Bar>)

    fun cutDay(date: LocalDate, bars: List<Bar>): DayBars {
        val rs = regularStart(date)
        val re = regularEnd(date)
        val pre = ArrayList<Bar>(); val reg = ArrayList<Bar>(); val post = ArrayList<Bar>()
        for (b in bars) {
            if (dateOf(b.ts) != date) continue
            when {
                b.ts < rs -> pre.add(b)
                b.ts < re -> reg.add(b)
                else -> post.add(b)
            }
        }
        return DayBars(date, pre, reg, post)
    }

    fun nowTs(): Long = System.currentTimeMillis() / 1000L
    fun nowNy(): ZonedDateTime = ZonedDateTime.now(NY)
    fun todayNy(): LocalDate = nowNy().toLocalDate()

    /** The most recent weekday on or before [date]. */
    fun lastWeekday(date: LocalDate): LocalDate {
        var d = date
        while (isWeekend(d)) d = d.minusDays(1)
        return d
    }
}
