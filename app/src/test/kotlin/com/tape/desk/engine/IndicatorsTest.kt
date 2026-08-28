package com.tape.desk.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IndicatorsTest {
    private val eps = 1e-6

    @Test
    fun vwapIsVolumeWeightedWithSigma() {
        val bars = listOf(
            Bar(0, 10.0, 10.0, 10.0, 10.0, 100),   // typical 10
            Bar(300, 12.0, 12.0, 12.0, 12.0, 300)  // typical 12
        )
        val v = Indicators.vwap(bars)
        assertEquals(10.0, v.vwap[0], eps)
        assertEquals(11.5, v.vwap[1], eps)          // (1000 + 3600) / 400
        assertEquals(0.0, v.sigma[0], eps)
        assertEquals(Math.sqrt(0.75), v.sigma[1], eps) // 53200/400 − 11.5²
    }

    @Test
    fun vwapIsNaNWithoutVolume() {
        val v = Indicators.vwap(listOf(Bar(0, 1.0, 1.0, 1.0, 1.0, 0)))
        assertTrue(v.vwap[0].isNaN())
    }

    @Test
    fun emaSeedsWithSmaThenSmooths() {
        val e = Indicators.ema(doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0), 3)
        assertTrue(e[0].isNaN()); assertTrue(e[1].isNaN())
        assertEquals(2.0, e[2], eps)
        assertEquals(3.0, e[3], eps) // 0.5·4 + 0.5·2
        assertEquals(4.0, e[4], eps) // 0.5·5 + 0.5·3
    }

    @Test
    fun smaWindows() {
        val s = Indicators.sma(doubleArrayOf(1.0, 2.0, 3.0, 4.0), 2)
        assertTrue(s[0].isNaN())
        assertEquals(1.5, s[1], eps); assertEquals(2.5, s[2], eps); assertEquals(3.5, s[3], eps)
    }

    @Test
    fun atrUsesGapsAndWilderSmoothing() {
        val bars = listOf(
            Bar(0, 10.0, 11.0, 9.0, 10.0, 1),    // TR 2 (first bar: high − low)
            Bar(1, 10.0, 10.5, 9.5, 10.0, 1),    // TR 1
            Bar(2, 13.0, 14.0, 13.0, 13.5, 1)    // TR max(1, |14−10|=4, |13−10|=3) = 4
        )
        val a = Indicators.atr(bars, 2)
        assertTrue(a[0].isNaN())
        assertEquals(1.5, a[1], eps)             // (2 + 1) / 2
        assertEquals(2.75, a[2], eps)            // (1.5·1 + 4) / 2
    }

    @Test
    fun rsiKnownValues() {
        val r = Indicators.rsi(doubleArrayOf(1.0, 2.0, 3.0, 2.0), 2)
        assertTrue(r[1].isNaN())
        assertEquals(100.0, r[2], eps)
        assertEquals(50.0, r[3], eps)            // avgGain 0.5, avgLoss 0.5
    }

    @Test
    fun runningExtremesAndWindows() {
        val bars = listOf(
            Bar(0, 1.0, 5.0, 1.0, 2.0, 1), Bar(1, 1.0, 3.0, 0.5, 2.0, 1), Bar(2, 1.0, 6.0, 2.0, 2.0, 1)
        )
        assertEquals(listOf(5.0, 5.0, 6.0), Indicators.runningHigh(bars).toList())
        assertEquals(listOf(1.0, 0.5, 0.5), Indicators.runningLow(bars).toList())
        assertEquals(0.5, Indicators.lowestLow(bars, 2, 2), eps)
        assertEquals(6.0, Indicators.highestHigh(bars, 2, 1), eps)
        assertEquals(listOf(1L, 2L, 3L), Indicators.cumulativeVolume(bars).toList())
    }

    @Test
    fun aggregateOneMinuteIntoFive() {
        val base = Fixtures.ts(Fixtures.DAY, 0)
        val ones = listOf(
            Bar(base, 10.0, 10.2, 9.9, 10.1, 100),
            Bar(base + 60, 10.1, 10.3, 10.0, 10.2, 100),
            Bar(base + 120, 10.2, 10.25, 9.8, 10.0, 100),
            Bar(base + 180, 10.0, 10.1, 9.95, 10.05, 100),
            Bar(base + 240, 10.05, 10.15, 10.0, 10.1, 100),
            Bar(base + 300, 10.1, 10.5, 10.1, 10.4, 50)
        )
        val five = Bars.aggregate(ones)
        assertEquals(2, five.size)
        assertEquals(Bar(base, 10.0, 10.3, 9.8, 10.1, 500), five[0])
        assertEquals(Bar(base + 300, 10.1, 10.5, 10.1, 10.4, 50), five[1])

        val (done, forming) = Bars.splitForming(five, 300, base + 420)
        assertEquals(1, done.size)
        assertEquals(five[1], forming)
        val (all, none) = Bars.splitForming(five, 300, base + 600)
        assertEquals(2, all.size); assertNull(none)
    }

    @Test
    fun aggregateDropsInvalidBars() {
        val base = Fixtures.ts(Fixtures.DAY, 0)
        val five = Bars.aggregate(listOf(Bar(base, 0.0, 0.0, 0.0, 0.0, 0), Bar(base + 60, 1.0, 1.0, 1.0, 1.0, 5)))
        assertEquals(1, five.size)
        assertEquals(5L, five[0].volume)
    }

    @Test
    fun volumeCurveNeedsFiveSessionsAndMeasuresRelativeVolume() {
        val prior = Fixtures.priorSessions(Fixtures.DAY, 5)
        assertNull(VolumeCurve.build(prior.take(4)))
        val curve = VolumeCurve.build(prior)!!
        assertEquals(5, curve.sessions)
        // Each session accumulates 10,000 per bar: by minute 15 (three bars) 30,000.
        assertEquals(30_000.0, curve.avgCumulativeAt(15)!!, eps)
        assertEquals(1.5, curve.relativeVolume(45_000, 15)!!, eps)
        assertNull(curve.relativeVolume(1, 7)) // off-grid minute has no baseline
    }
}
