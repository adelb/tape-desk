package com.tape.desk.data

import com.tape.desk.data.remote.YahooClient
import com.tape.desk.data.repo.ConfigJson
import com.tape.desk.data.repo.Prefs
import com.tape.desk.engine.DeskConfig
import com.tape.desk.engine.Sessions
import com.tape.desk.engine.SetupKind
import com.tape.desk.engine.TrailStyle
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Parsers run against responses recorded from Yahoo on 2026-08-28. */
class ParsingTest {
    private fun resource(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().readText()

    private val client = YahooClient()

    @Test
    fun chartMetaAndBarsParse() {
        val chart = client.parseChart(JSONObject(resource("aapl_1m.json")), fetchedAt = 1L)
        assertNotNull(chart)
        assertEquals("AAPL", chart.meta.symbol)
        assertEquals(314.58, chart.meta.price, 1e-9)
        assertEquals(313.45, chart.meta.previousClose, 1e-9)
        assertEquals("America/New_York", chart.meta.timezone)
        val p = chart.meta.periods
        assertNotNull(p)
        assertEquals(1787923800L, p.regularStart)
        assertEquals(1787947200L, p.regularEnd)
        // The recorded session boundaries agree with the app's own clock.
        assertEquals(Sessions.regularStart(LocalDate.of(2026, 8, 28)), p.regularStart)
        assertEquals(231, chart.bars.size)
        assertTrue(chart.bars.zipWithNext().all { (a, b) -> b.ts > a.ts })
        assertTrue(chart.bars.all { it.isValid })
        assertTrue(chart.bars.all { Sessions.isPre(it.ts) }) // recorded at 7:52 ET: pre-market only
    }

    @Test
    fun screenerRowsParseWithDelayAndPreMarketFields() {
        val rows = client.parseScreener(JSONObject(resource("screener.json")))
        assertTrue(rows.isNotEmpty())
        rows.forEach { r ->
            assertTrue(r.price > 0.0)
            assertTrue(r.previousClose > 0.0)
            assertTrue(r.delayedByMinutes >= 0)
        }
    }

    @Test
    fun newsParsesNewestFirst() {
        val news = client.parseNews(JSONObject(resource("search.json")))
        assertEquals(5, news.size)
        assertTrue(news.zipWithNext().all { (a, b) -> a.publishedTs >= b.publishedTs })
        assertTrue(news.all { it.title.isNotBlank() })
    }

    @Test
    fun configRoundTripsThroughJson() {
        val c = DeskConfig(
            accountSize = 18_000.0, riskPerTradePct = 0.5, maxTradesPerDay = 3, targetR = 2.5,
            openingRangeMinutes = 30, trailStyle = TrailStyle.EMA9, partialAtR = 1.0,
            noEntriesAfter = LocalTime.of(15, 0), flatBy = LocalTime.of(15, 50),
            enabledSetups = setOf(SetupKind.ORB, SetupKind.HOD_BREAK), avoidLunch = true
        )
        val back = ConfigJson.configFromJson(ConfigJson.configToJson(c).toString())
        assertEquals(c, back)
        val p = Prefs(liveDesk = true, notifyArmed = false, pollSeconds = 45, keepScreenOn = false)
        assertEquals(p, ConfigJson.prefsFromJson(ConfigJson.prefsToJson(p).toString()))
    }

    @Test
    fun configFromEmptyJsonIsDefault() {
        assertEquals(DeskConfig(), ConfigJson.configFromJson("{}"))
    }

    @Test
    fun validationClampsWildValues() {
        val v = DeskConfig(riskPerTradePct = 50.0, maxTradesPerDay = 0, openingRangeMinutes = 7).validated()
        assertEquals(5.0, v.riskPerTradePct, 1e-9)
        assertEquals(1, v.maxTradesPerDay)
        assertEquals(15, v.openingRangeMinutes)
    }
}
