package com.tape.desk.data

import com.tape.desk.data.remote.ScreenerRow
import com.tape.desk.data.repo.GapMath
import com.tape.desk.engine.Sessions
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Locks in the Yahoo previous-close quirk seen live on 2026-08-28: OKTA had
 * moved +28.6% on Thursday; at 8:35 ET Friday its screener row read
 * regularMarketPrice 172.91 (Thursday's close), regularMarketPreviousClose
 * 134.42 (Wednesday's), preMarketPrice 172.04, preMarketChangePercent −0.50.
 */
class GapMathTest {
    private val friday = LocalDate.of(2026, 8, 28)
    private val preNow = Sessions.at(friday, LocalTime.of(8, 35))
    private val openNow = Sessions.at(friday, LocalTime.of(9, 45))

    private val okta = ScreenerRow(
        symbol = "OKTA", name = "Okta", price = 172.91, changePct = 28.63, previousClose = 134.42,
        open = null, preMarketPrice = 172.04, preMarketChangePct = -0.5031579,
        preMarketTs = Sessions.at(friday, LocalTime.of(7, 40)), regularMarketTs = Sessions.at(friday.minusDays(1), LocalTime.of(16, 0)),
        volume = 10_000_000L, avgVolume10d = 3_000_000L, avgVolume3m = 3_800_000L, marketCap = 30e9,
        sharesOutstanding = null, marketState = "PRE", exchange = "NasdaqGS", delayedByMinutes = 0
    )

    @Test
    fun preMarketGapUsesYahooPreMarketChangeAgainstTheLastClose() {
        val g = GapMath.candidate(okta, preNow)
        assertNotNull(g)
        assertEquals(-0.5031579, g.gapPct, 1e-9)       // not +28%
        assertEquals(172.91, g.previousClose, 1e-9)    // Thursday's close, not Wednesday's
        assertEquals(172.04, g.reference, 1e-9)
        assertNull(g.lastPrice)
        assertEquals(emptyList(), GapMath.candidates(listOf(okta), preNow, 3.0))
    }

    @Test
    fun stalePreMarketPrintIsNotAGap() {
        val stale = okta.copy(preMarketTs = Sessions.at(friday.minusDays(1), LocalTime.of(9, 0)))
        assertNull(GapMath.candidate(stale, preNow))
    }

    @Test
    fun afterTheOpenGapIsOpenAgainstYesterdaysClose() {
        val live = okta.copy(
            price = 175.0, open = 174.0, previousClose = 172.91,
            regularMarketTs = Sessions.at(friday, LocalTime.of(9, 44))
        )
        val g = GapMath.candidate(live, openNow)
        assertNotNull(g)
        assertEquals((174.0 / 172.91 - 1.0) * 100.0, g.gapPct, 1e-9)
        assertEquals(175.0, g.lastPrice)
        // A row whose regular print is still yesterday's is not readable yet.
        assertNull(GapMath.candidate(okta.copy(open = 174.0), openNow))
    }

    @Test
    fun thinAndPennyNamesAreDropped() {
        assertNull(GapMath.candidate(okta.copy(avgVolume3m = 100_000L), preNow))
        assertNull(GapMath.candidate(okta.copy(price = 1.5), preNow))
    }

    @Test
    fun beforeOpenFollowsTheClock() {
        assert(GapMath.beforeOpen(preNow))
        assert(!GapMath.beforeOpen(openNow))
        assert(!GapMath.beforeOpen(Sessions.at(LocalDate.of(2026, 8, 29), LocalTime.of(8, 0)))) // Saturday
    }
}
