package com.tape.desk.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Causal indicator series: every value at index i is computed from bars
 * 0..i only, so a series can be walked forward without look-ahead. Undefined
 * values are NaN — never zero, never a fabricated floor.
 */
object Indicators {

    class VwapSeries(val vwap: DoubleArray, val sigma: DoubleArray)

    /**
     * Session VWAP with a volume-weighted standard deviation, both cumulative
     * from the first bar given (callers pass regular-session bars only, so the
     * anchor is the 9:30 open).
     */
    fun vwap(bars: List<Bar>): VwapSeries {
        val n = bars.size
        val vwap = DoubleArray(n) { Double.NaN }
        val sigma = DoubleArray(n) { Double.NaN }
        var pv = 0.0
        var pv2 = 0.0
        var vol = 0.0
        for (i in 0 until n) {
            val b = bars[i]
            val tp = b.typicalPrice
            val v = b.volume.toDouble()
            pv += tp * v
            pv2 += tp * tp * v
            vol += v
            if (vol > 0.0) {
                val m = pv / vol
                vwap[i] = m
                val variance = max(0.0, pv2 / vol - m * m)
                sigma[i] = sqrt(variance)
            }
        }
        return VwapSeries(vwap, sigma)
    }

    /** EMA seeded with the SMA of the first [period] values (the charting convention). */
    fun ema(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out
        var sum = 0.0
        for (i in 0 until period) sum += values[i]
        var prev = sum / period
        out[period - 1] = prev
        val alpha = 2.0 / (period + 1)
        for (i in period until n) {
            prev = alpha * values[i] + (1.0 - alpha) * prev
            out[i] = prev
        }
        return out
    }

    fun sma(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out
        var sum = 0.0
        for (i in 0 until n) {
            sum += values[i]
            if (i >= period) sum -= values[i - period]
            if (i >= period - 1) out[i] = sum / period
        }
        return out
    }

    fun trueRange(bars: List<Bar>): DoubleArray {
        val n = bars.size
        val tr = DoubleArray(n)
        for (i in 0 until n) {
            val b = bars[i]
            tr[i] = if (i == 0) b.high - b.low else {
                val pc = bars[i - 1].close
                max(b.high - b.low, max(abs(b.high - pc), abs(b.low - pc)))
            }
        }
        return tr
    }

    /** Wilder ATR: SMA seed over the first [period] true ranges, then smoothed. */
    fun atr(bars: List<Bar>, period: Int = 14): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out
        val tr = trueRange(bars)
        var sum = 0.0
        for (i in 0 until period) sum += tr[i]
        var prev = sum / period
        out[period - 1] = prev
        for (i in period until n) {
            prev = (prev * (period - 1) + tr[i]) / period
            out[i] = prev
        }
        return out
    }

    /** Wilder RSI on closes. */
    fun rsi(closes: DoubleArray, period: Int = 14): DoubleArray {
        val n = closes.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n <= period) return out
        var gain = 0.0
        var loss = 0.0
        for (i in 1..period) {
            val d = closes[i] - closes[i - 1]
            if (d > 0) gain += d else loss -= d
        }
        var avgGain = gain / period
        var avgLoss = loss / period
        out[period] = rsiValue(avgGain, avgLoss)
        for (i in period + 1 until n) {
            val d = closes[i] - closes[i - 1]
            val g = if (d > 0) d else 0.0
            val l = if (d < 0) -d else 0.0
            avgGain = (avgGain * (period - 1) + g) / period
            avgLoss = (avgLoss * (period - 1) + l) / period
            out[i] = rsiValue(avgGain, avgLoss)
        }
        return out
    }

    private fun rsiValue(avgGain: Double, avgLoss: Double): Double =
        if (avgLoss == 0.0) 100.0 else 100.0 - 100.0 / (1.0 + avgGain / avgLoss)

    /** Running maximum of highs / minimum of lows including index i. */
    fun runningHigh(bars: List<Bar>): DoubleArray {
        val out = DoubleArray(bars.size)
        var m = Double.NEGATIVE_INFINITY
        for (i in bars.indices) { if (bars[i].high > m) m = bars[i].high; out[i] = m }
        return out
    }

    fun runningLow(bars: List<Bar>): DoubleArray {
        val out = DoubleArray(bars.size)
        var m = Double.POSITIVE_INFINITY
        for (i in bars.indices) { if (bars[i].low < m) m = bars[i].low; out[i] = m }
        return out
    }

    /** Lowest low over bars (i - window + 1)..i, or as many as exist. */
    fun lowestLow(bars: List<Bar>, i: Int, window: Int): Double {
        var m = Double.POSITIVE_INFINITY
        for (k in max(0, i - window + 1)..i) if (bars[k].low < m) m = bars[k].low
        return m
    }

    fun highestHigh(bars: List<Bar>, i: Int, window: Int): Double {
        var m = Double.NEGATIVE_INFINITY
        for (k in max(0, i - window + 1)..i) if (bars[k].high > m) m = bars[k].high
        return m
    }

    fun cumulativeVolume(bars: List<Bar>): LongArray {
        val out = LongArray(bars.size)
        var s = 0L
        for (i in bars.indices) { s += bars[i].volume; out[i] = s }
        return out
    }
}

/**
 * Average cumulative regular-session volume by minute-of-session, built from
 * PRIOR sessions only. Relative volume = today's cumulative volume at minute m
 * divided by the average cumulative volume other sessions had reached by m.
 */
class VolumeCurve private constructor(
    private val avgCumByMinute: Map<Int, Double>,
    val sessions: Int
) {
    fun avgCumulativeAt(minute: Int): Double? = avgCumByMinute[minute]

    /** Today's cumulative volume [cum] at [minute] against the curve; null when unknown. */
    fun relativeVolume(cum: Long, minute: Int): Double? {
        val base = avgCumByMinute[minute] ?: return null
        if (base <= 0.0) return null
        return cum.toDouble() / base
    }

    companion object {
        const val MIN_SESSIONS = 5

        /** [sessions] are regular-session bars per prior day, oldest first. */
        fun build(sessions: List<List<Bar>>, bucketSeconds: Long = Bars.FIVE_MIN): VolumeCurve? {
            val usable = sessions.filter { it.isNotEmpty() }
            if (usable.size < MIN_SESSIONS) return null
            val sums = HashMap<Int, Double>()
            val counts = HashMap<Int, Int>()
            for (s in usable) {
                var cum = 0L
                for (b in s) {
                    cum += b.volume
                    val minute = Sessions.minutesSinceOpen(b.ts + bucketSeconds)
                    sums[minute] = (sums[minute] ?: 0.0) + cum
                    counts[minute] = (counts[minute] ?: 0) + 1
                }
            }
            val avg = HashMap<Int, Double>()
            for ((m, s) in sums) avg[m] = s / counts.getValue(m)
            return VolumeCurve(avg, usable.size)
        }
    }
}
