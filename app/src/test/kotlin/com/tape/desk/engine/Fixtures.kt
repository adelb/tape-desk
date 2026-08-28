package com.tape.desk.engine

import java.time.LocalDate

/** Synthetic sessions with hand-set numbers so every expectation is checkable by hand. */
object Fixtures {
    val DAY: LocalDate = LocalDate.of(2026, 8, 27) // a Thursday, EDT

    fun ts(date: LocalDate, minuteFromOpen: Int): Long = Sessions.regularStart(date) + minuteFromOpen * 60L

    /** A flat regular session: 78 five-minute bars around [price], each with a 0.10 range. */
    fun flatSession(date: LocalDate, price: Double = 10.0, volume: Long = 10_000L): List<Bar> =
        (0 until 78).map { i ->
            Bar(ts(date, i * 5), price, price + 0.05, price - 0.05, price, volume)
        }

    /** Five flat prior weekdays before [date], oldest first. */
    fun priorSessions(date: LocalDate, count: Int = 5, price: Double = 10.0, volume: Long = 10_000L): List<List<Bar>> {
        val out = ArrayList<List<Bar>>()
        var d = date
        while (out.size < count) {
            d = d.minusDays(1)
            if (Sessions.isWeekend(d)) continue
            out.add(0, flatSession(d, price, volume))
        }
        return out
    }

    fun bar(date: LocalDate, minute: Int, o: Double, h: Double, l: Double, c: Double, v: Long = 15_000L): Bar =
        Bar(ts(date, minute), o, h, l, c, v)

    fun frame(
        bars: List<Bar>,
        config: DeskConfig = DeskConfig(),
        date: LocalDate = DAY,
        pre: List<Bar> = emptyList(),
        daily: DailyContext = DailyContext(prevClose = 10.0, prevHigh = 10.3, prevLow = 9.7, avgDailyVolume = 780_000.0, dailyAtr = 0.5)
    ): SessionFrame {
        val prior = priorSessions(date)
        return SessionFrame(date, bars, pre, daily, config, prior.flatten(), VolumeCurve.build(prior))
    }

    /** The opening-range scenario: range 10.00–10.25 over 9:30–9:45, closing above VWAP on 1.5× volume. */
    fun orbOpening(date: LocalDate = DAY): List<Bar> = listOf(
        bar(date, 0, 10.00, 10.20, 10.00, 10.10),
        bar(date, 5, 10.10, 10.25, 10.05, 10.20),
        bar(date, 10, 10.20, 10.22, 10.10, 10.18)
    )
}
