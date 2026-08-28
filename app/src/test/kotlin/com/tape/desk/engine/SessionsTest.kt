package com.tape.desk.engine

import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionsTest {
    @Test
    fun regularStartMatchesYahooTradingPeriodInSummer() {
        // Yahoo's currentTradingPeriod.regular.start for 2026-08-28 was 1787923800.
        assertEquals(1787923800L, Sessions.regularStart(LocalDate.of(2026, 8, 28)))
        assertEquals(1787923800L + 6 * 3600 + 1800, Sessions.regularEnd(LocalDate.of(2026, 8, 28)))
    }

    @Test
    fun winterBoundariesFollowStandardTime() {
        // 9:30 EST = 14:30 UTC on 2026-01-15.
        val d = LocalDate.of(2026, 1, 15)
        assertEquals(java.time.ZonedDateTime.of(d, LocalTime.of(14, 30), java.time.ZoneOffset.UTC).toEpochSecond(), Sessions.regularStart(d))
    }

    @Test
    fun phasesAndMinutes() {
        val d = Fixtures.DAY
        assertEquals(Phase.PRE, Sessions.phase(Sessions.at(d, LocalTime.of(8, 0))))
        assertEquals(Phase.OPENING_DRIVE, Sessions.phase(Sessions.at(d, LocalTime.of(9, 30))))
        assertEquals(Phase.MORNING, Sessions.phase(Sessions.at(d, LocalTime.of(10, 30))))
        assertEquals(Phase.LUNCH, Sessions.phase(Sessions.at(d, LocalTime.of(12, 0))))
        assertEquals(Phase.AFTERNOON, Sessions.phase(Sessions.at(d, LocalTime.of(14, 0))))
        assertEquals(Phase.POWER_HOUR, Sessions.phase(Sessions.at(d, LocalTime.of(15, 59))))
        assertEquals(Phase.POST, Sessions.phase(Sessions.at(d, LocalTime.of(16, 0))))
        assertEquals(Phase.CLOSED, Sessions.phase(Sessions.at(d, LocalTime.of(21, 0))))
        assertEquals(Phase.CLOSED, Sessions.phase(Sessions.at(LocalDate.of(2026, 8, 29), LocalTime.of(12, 0))))
        assertEquals(15, Sessions.minutesSinceOpen(Sessions.at(d, LocalTime.of(9, 45))))
        assertEquals(-30, Sessions.minutesSinceOpen(Sessions.at(d, LocalTime.of(9, 0))))
        assertTrue(Sessions.isRegular(Sessions.at(d, LocalTime.of(15, 59))))
        assertFalse(Sessions.isRegular(Sessions.at(d, LocalTime.of(16, 0))))
        assertTrue(Sessions.isPre(Sessions.at(d, LocalTime.of(4, 0))))
    }

    @Test
    fun cutDaySeparatesPreRegularPost() {
        val d = Fixtures.DAY
        val bars = listOf(
            Bar(Sessions.at(d, LocalTime.of(8, 0)), 1.0, 1.0, 1.0, 1.0, 1),
            Bar(Sessions.at(d, LocalTime.of(9, 30)), 1.0, 1.0, 1.0, 1.0, 1),
            Bar(Sessions.at(d, LocalTime.of(15, 55)), 1.0, 1.0, 1.0, 1.0, 1),
            Bar(Sessions.at(d, LocalTime.of(16, 0)), 1.0, 1.0, 1.0, 1.0, 1),
            Bar(Sessions.at(d.plusDays(1), LocalTime.of(9, 30)), 1.0, 1.0, 1.0, 1.0, 1)
        )
        val cut = Sessions.cutDay(d, bars)
        assertEquals(1, cut.pre.size); assertEquals(2, cut.regular.size); assertEquals(1, cut.post.size)
        val split = Sessions.splitByDate(bars)
        assertEquals(2, split.size)
        assertEquals(d, split[0].first); assertEquals(4, split[0].second.size)
    }

    @Test
    fun lastWeekdaySkipsWeekends() {
        assertEquals(LocalDate.of(2026, 8, 28), Sessions.lastWeekday(LocalDate.of(2026, 8, 30)))
        assertEquals(LocalDate.of(2026, 8, 27), Sessions.lastWeekday(LocalDate.of(2026, 8, 27)))
    }
}
